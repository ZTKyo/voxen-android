package com.voxen.app.engine

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.voxen.app.audio.WavCodec
import com.voxen.app.core.model.LocalModelTier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed interface LocalModelState {
    data object NotDownloaded : LocalModelState
    data class Downloading(
        val progress: Float,
        val downloadedMb: Float,
        val totalMb: Float,
        val currentFile: String,
    ) : LocalModelState

    data class Ready(val totalMb: Float, val warmedUp: Boolean = false) : LocalModelState
    data class Error(val message: String) : LocalModelState
}

/**
 * 小米 14 双档位端侧离线语音识别引擎（sherpa-onnx 2.0.4）：
 * - 推荐档位 [LocalModelTier.X_ASR_STREAMING_480MS]：新一代 480ms 真流式 Zipformer 中英+标点（~128MB），
 *   原生帧级增量解码，字一个一个平滑输出不乱跳，中英混说、自然大小写与中文术语远强于 SenseVoice，停说秒出稿。
 * - 兼容档位 [LocalModelTier.SENSEVOICE_INT8]：多语种（中/英/粤/日/韩 ~228MB），无缝保留用户旧版已下载权重。
 */
class OnDeviceSenseVoiceEngine(context: Context) {

    private val appContext = context.applicationContext
    private val xAsrDir = File(appContext.filesDir, "models/x-asr-streaming-480ms-2026")
    private val senseVoiceDir = File(appContext.filesDir, "models/sensevoice-int8-2025")

    private val svModelFile = File(senseVoiceDir, "model.int8.onnx")
    private val svTokensFile = File(senseVoiceDir, "tokens.txt")

    private val xEncoderFile = File(xAsrDir, "encoder.int8.onnx")
    private val xDecoderFile = File(xAsrDir, "decoder.onnx")
    private val xJoinerFile = File(xAsrDir, "joiner.int8.onnx")
    private val xTokensFile = File(xAsrDir, "tokens.txt")

    private val lock = Any()
    private val decodeLock = Any()
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val downloadJobs = ConcurrentHashMap<LocalModelTier, Job>()

    @Volatile
    private var senseVoiceRecognizer: OfflineRecognizer? = null
    private var loadedSvLanguage: String? = null

    @Volatile
    private var xAsrRecognizer: OnlineRecognizer? = null

    private val _tierStates = MutableStateFlow(inspectAllStates())
    val tierStates: StateFlow<Map<LocalModelTier, LocalModelState>> = _tierStates.asStateFlow()

    fun stateFor(tier: LocalModelTier): LocalModelState =
        _tierStates.value[tier] ?: LocalModelState.NotDownloaded

    fun isModelReady(tier: LocalModelTier): Boolean = when (tier) {
        LocalModelTier.X_ASR_STREAMING_480MS ->
            xEncoderFile.exists() && xEncoderFile.length() > MIN_X_ENCODER_BYTES &&
                xDecoderFile.exists() && xDecoderFile.length() > 100_000L &&
                xJoinerFile.exists() && xJoinerFile.length() > 100_000L &&
                xTokensFile.exists() && xTokensFile.length() > 1_024L

        LocalModelTier.SENSEVOICE_INT8 ->
            svModelFile.exists() && svModelFile.length() > MIN_SV_MODEL_BYTES &&
                svTokensFile.exists() && svTokensFile.length() > 1_024L
    }

    fun isAnyModelReady(): Boolean = LocalModelTier.entries.any { isModelReady(it) }

    /**
     * 解析当前生效的本地模型档位：优先用用户所选；若用户从旧版升级尚未下 X-ASR 但已装 SenseVoice，
     * 自动无缝回退到已就绪档位保证开箱即用。
     */
    fun resolveEffectiveTier(preferred: LocalModelTier): LocalModelTier? = when {
        isModelReady(preferred) -> preferred
        isModelReady(LocalModelTier.X_ASR_STREAMING_480MS) -> LocalModelTier.X_ASR_STREAMING_480MS
        isModelReady(LocalModelTier.SENSEVOICE_INT8) -> LocalModelTier.SENSEVOICE_INT8
        else -> null
    }

    fun refreshState() {
        _tierStates.update { cur ->
            LocalModelTier.entries.associateWith { tier ->
                if (cur[tier] is LocalModelState.Downloading) cur.getValue(tier)
                else inspectTierState(tier)
            }
        }
    }

    suspend fun warmUp(tier: LocalModelTier, language: String = "auto") = withContext(Dispatchers.IO) {
        if (!isModelReady(tier)) return@withContext
        runCatching {
            when (tier) {
                LocalModelTier.X_ASR_STREAMING_480MS -> ensureXAsrRecognizer()
                LocalModelTier.SENSEVOICE_INT8 -> ensureSenseVoiceRecognizer(language)
            }
            updateTierState(tier, LocalModelState.Ready(currentTierMb(tier), warmedUp = true))
        }
    }

    /**
     * 为 X-ASR 480ms 真流式模型创建原生增量流式会话：
     * 音频 50ms 一帧实时送入 OnlineRecognizer，逐字丝滑输出，停说瞬间补齐尾部极速定稿。
     */
    fun createLocalStreamingSession(
        onPartialText: ((String) -> Unit)? = null,
    ): StreamingAsrSession? {
        if (!isModelReady(LocalModelTier.X_ASR_STREAMING_480MS)) return null
        return runCatching {
            val rec = ensureXAsrRecognizer()
            XAsrStreamingSession(rec, decodeLock, onPartialText)
        }.getOrNull()
    }

    suspend fun transcribePcm16(
        pcm16Le: ByteArray,
        tier: LocalModelTier,
        language: String = "auto",
    ): String = withContext(Dispatchers.Default) {
        val effective = resolveEffectiveTier(tier)
            ?: throw IOException("尚未下载离线语音模型，请先在「配置 → 语音识别」一键下载")
        val samples = pcm16ToFloats(pcm16Le, 0, pcm16Le.size)
        when (effective) {
            LocalModelTier.X_ASR_STREAMING_480MS -> decodeXAsrOffline(samples)
            LocalModelTier.SENSEVOICE_INT8 -> decodeSenseVoice(samples, language)
        }
    }

    suspend fun transcribeWavFile(
        wavFile: File,
        tier: LocalModelTier,
        language: String = "auto",
    ): String = withContext(Dispatchers.Default) {
        val bytes = withContext(Dispatchers.IO) {
            FileInputStream(wavFile).use { fis ->
                var skipped = 0L
                while (skipped < WavCodec.HEADER_BYTES) {
                    val s = fis.skip(WavCodec.HEADER_BYTES - skipped)
                    if (s <= 0) break
                    skipped += s
                }
                fis.readBytes()
            }
        }
        transcribePcm16(bytes, tier, language)
    }

    /** 在应用级后台协程下载指定档位离线模型（两档互不阻塞），切换页面或锁屏不会中断 */
    fun startDownloadInBackground(tier: LocalModelTier) {
        if (downloadJobs[tier]?.isActive == true || stateFor(tier) is LocalModelState.Downloading) return
        downloadJobs[tier] = backgroundScope.launch {
            downloadModel(tier)
        }
    }

    suspend fun downloadModel(tier: LocalModelTier) = withContext(Dispatchers.IO) {
        if (stateFor(tier) is LocalModelState.Downloading) return@withContext
        try {
            when (tier) {
                LocalModelTier.X_ASR_STREAMING_480MS -> downloadXAsrTarBz2()
                LocalModelTier.SENSEVOICE_INT8 -> downloadSenseVoiceFiles()
            }
            if (!isModelReady(tier)) {
                throw IOException("模型文件校验不完整，请重试下载")
            }
            updateTierState(tier, LocalModelState.Ready(currentTierMb(tier), warmedUp = false))
            warmUp(tier, "auto")
        } catch (ce: CancellationException) {
            refreshState()
            throw ce
        } catch (e: Throwable) {
            updateTierState(tier, LocalModelState.Error("模型下载失败：${HttpClients.friendlyError(e)}"))
        }
    }

    suspend fun deleteModel(tier: LocalModelTier) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            when (tier) {
                LocalModelTier.X_ASR_STREAMING_480MS -> {
                    runCatching { xAsrRecognizer?.release() }
                    xAsrRecognizer = null
                }
                LocalModelTier.SENSEVOICE_INT8 -> {
                    runCatching { senseVoiceRecognizer?.release() }
                    senseVoiceRecognizer = null
                    loadedSvLanguage = null
                }
            }
        }
        val dir = if (tier == LocalModelTier.X_ASR_STREAMING_480MS) xAsrDir else senseVoiceDir
        dir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        updateTierState(tier, LocalModelState.NotDownloaded)
    }

    // ───────────────────────── X-ASR 480ms 真流式 ─────────────────────────

    private fun ensureXAsrRecognizer(): OnlineRecognizer {
        synchronized(lock) {
            xAsrRecognizer?.let { return it }
            val transducerCfg = OnlineTransducerModelConfig().apply {
                encoder = xEncoderFile.absolutePath
                decoder = xDecoderFile.absolutePath
                joiner = xJoinerFile.absolutePath
            }
            val modelCfg = OnlineModelConfig().apply {
                transducer = transducerCfg
                tokens = xTokensFile.absolutePath
                numThreads = 2
                provider = "cpu"
                debug = false
            }
            val recCfg = OnlineRecognizerConfig().apply {
                featConfig = FeatureConfig(sampleRate = WavCodec.SAMPLE_RATE_16K, featureDim = 80)
                modelConfig = modelCfg
                decodingMethod = "greedy_search"
                enableEndpoint = false
            }
            val created = OnlineRecognizer(assetManager = null, config = recCfg)
            xAsrRecognizer = created
            return created
        }
    }

    private fun decodeXAsrOffline(samples: FloatArray): String {
        if (samples.isEmpty()) return ""
        return synchronized(decodeLock) {
            val rec = ensureXAsrRecognizer()
            val stream = rec.createStream()
            try {
                val chunkSize = 3_200
                var offset = 0
                while (offset < samples.size) {
                    val end = minOf(offset + chunkSize, samples.size)
                    stream.acceptWaveform(samples.copyOfRange(offset, end), WavCodec.SAMPLE_RATE_16K)
                    while (rec.isReady(stream)) rec.decode(stream)
                    offset = end
                }
                stream.acceptWaveform(FloatArray(TAIL_SILENCE_SAMPLES), WavCodec.SAMPLE_RATE_16K)
                stream.inputFinished()
                while (rec.isReady(stream)) rec.decode(stream)
                rec.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
        }
    }

    private fun downloadXAsrTarBz2() {
        if (!xAsrDir.exists()) xAsrDir.mkdirs()
        val archiveFile = File(xAsrDir, "x_asr_480ms.tar.bz2")
        updateTierState(
            LocalModelTier.X_ASR_STREAMING_480MS,
            LocalModelState.Downloading(0.01f, 0f, 128f, "X-ASR 真流式压缩包"),
        )
        try {
            downloadWithMirrors(
                tier = LocalModelTier.X_ASR_STREAMING_480MS,
                urls = X_ASR_ARCHIVE_URLS,
                target = archiveFile,
                fileLabel = "X-ASR 真流式模型包",
                progressOffset = 0f,
                progressSpan = 0.84f,
            )
            updateTierState(
                LocalModelTier.X_ASR_STREAMING_480MS,
                LocalModelState.Downloading(0.86f, 128f, 128f, "正在解压模型权重…"),
            )
            extractXAsrArchive(archiveFile, xAsrDir)
        } finally {
            runCatching { archiveFile.delete() }
        }
    }

    private fun extractXAsrArchive(archiveFile: File, destDir: File) {
        val wantedNames = setOf("encoder.int8.onnx", "decoder.onnx", "joiner.int8.onnx", "tokens.txt")
        var extractedCount = 0
        FileInputStream(archiveFile).use { fis ->
            BufferedInputStream(fis, 64 * 1024).use { bis ->
                BZip2CompressorInputStream(bis).use { bzis ->
                    TarArchiveInputStream(bzis).use { tis ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val entry = tis.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val baseName = File(entry.name).name
                            if (baseName !in wantedNames) continue
                            val outFile = File(destDir, baseName)
                            val tmp = File(destDir, "$baseName.part")
                            FileOutputStream(tmp).use { fos ->
                                while (true) {
                                    val n = tis.read(buf)
                                    if (n <= 0) break
                                    fos.write(buf, 0, n)
                                }
                            }
                            if (outFile.exists()) outFile.delete()
                            if (!tmp.renameTo(outFile)) {
                                tmp.copyTo(outFile, overwrite = true)
                                tmp.delete()
                            }
                            extractedCount++
                            val pct = 0.86f + (extractedCount / wantedNames.size.toFloat()) * 0.13f
                            updateTierState(
                                LocalModelTier.X_ASR_STREAMING_480MS,
                                LocalModelState.Downloading(pct.coerceAtMost(0.99f), 128f, 128f, "解压 $baseName"),
                            )
                        }
                    }
                }
            }
        }
    }

    // ───────────────────────── SenseVoiceSmall INT8 ─────────────────────────

    private fun decodeSenseVoice(samples: FloatArray, language: String): String {
        if (samples.isEmpty()) return ""
        return synchronized(decodeLock) {
            val rec = ensureSenseVoiceRecognizer(language)
            val stream = rec.createStream()
            try {
                stream.acceptWaveform(samples, WavCodec.SAMPLE_RATE_16K)
                rec.decode(stream)
                val raw = rec.getResult(stream).text
                cleanSenseVoiceTags(raw)
            } finally {
                stream.release()
            }
        }
    }

    private fun ensureSenseVoiceRecognizer(language: String): OfflineRecognizer {
        val normLang = normalizeSenseVoiceLanguage(language)
        synchronized(lock) {
            val existing = senseVoiceRecognizer
            if (existing != null && loadedSvLanguage == normLang) return existing
            runCatching { existing?.release() }
            val senseVoiceCfg = OfflineSenseVoiceModelConfig().apply {
                model = svModelFile.absolutePath
                this.language = normLang
                useInverseTextNormalization = true
            }
            val modelCfg = OfflineModelConfig().apply {
                senseVoice = senseVoiceCfg
                tokens = svTokensFile.absolutePath
                numThreads = 2
                provider = "cpu"
                debug = false
            }
            val recCfg = OfflineRecognizerConfig().apply {
                featConfig = FeatureConfig(sampleRate = WavCodec.SAMPLE_RATE_16K, featureDim = 80)
                modelConfig = modelCfg
            }
            val created = OfflineRecognizer(assetManager = null, config = recCfg)
            senseVoiceRecognizer = created
            loadedSvLanguage = normLang
            return created
        }
    }

    private fun downloadSenseVoiceFiles() {
        if (!senseVoiceDir.exists()) senseVoiceDir.mkdirs()
        updateTierState(
            LocalModelTier.SENSEVOICE_INT8,
            LocalModelState.Downloading(0.01f, 0f, 228f, "词表 tokens.txt"),
        )
        downloadWithMirrors(
            tier = LocalModelTier.SENSEVOICE_INT8,
            urls = SV_TOKENS_URLS,
            target = svTokensFile,
            fileLabel = "词表 tokens.txt",
            progressOffset = 0f,
            progressSpan = 0.03f,
        )
        downloadWithMirrors(
            tier = LocalModelTier.SENSEVOICE_INT8,
            urls = SV_MODEL_URLS,
            target = svModelFile,
            fileLabel = "SenseVoice INT8 模型",
            progressOffset = 0.03f,
            progressSpan = 0.97f,
        )
    }

    // ───────────────────────── 通用多镜像下载器 ─────────────────────────

    private fun downloadWithMirrors(
        tier: LocalModelTier,
        urls: List<String>,
        target: File,
        fileLabel: String,
        progressOffset: Float,
        progressSpan: Float,
    ) {
        var lastErr: Throwable? = null
        for (url in urls) {
            val tmp = File(target.parentFile, "${target.name}.part")
            try {
                val req = Request.Builder().url(url).get().build()
                HttpClients.modelDownload.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw ApiHttpException(resp.code, resp.message)
                    }
                    val body = resp.body ?: throw IOException("下载响应体为空")
                    val totalBytes = body.contentLength().coerceAtLeast(1L)
                    var readBytes = 0L
                    var lastReportMs = 0L
                    body.byteStream().use { input ->
                        FileOutputStream(tmp).use { output ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                readBytes += n
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 120L) {
                                    lastReportMs = now
                                    val ratio = (readBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    updateTierState(
                                        tier,
                                        LocalModelState.Downloading(
                                            progress = (progressOffset + ratio * progressSpan).coerceIn(0f, 0.99f),
                                            downloadedMb = readBytes / (1024f * 1024f),
                                            totalMb = totalBytes / (1024f * 1024f),
                                            currentFile = fileLabel,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                return
            } catch (e: Throwable) {
                runCatching { tmp.delete() }
                if (e is CancellationException) throw e
                lastErr = e
            }
        }
        throw lastErr ?: IOException("全部镜像节点下载失败")
    }

    private fun updateTierState(tier: LocalModelTier, state: LocalModelState) {
        _tierStates.update { cur -> cur + (tier to state) }
    }

    private fun inspectAllStates(): Map<LocalModelTier, LocalModelState> =
        LocalModelTier.entries.associateWith(::inspectTierState)

    private fun inspectTierState(tier: LocalModelTier): LocalModelState {
        if (!isModelReady(tier)) return LocalModelState.NotDownloaded
        val warmed = when (tier) {
            LocalModelTier.X_ASR_STREAMING_480MS -> xAsrRecognizer != null
            LocalModelTier.SENSEVOICE_INT8 -> senseVoiceRecognizer != null
        }
        return LocalModelState.Ready(currentTierMb(tier), warmedUp = warmed)
    }

    private fun currentTierMb(tier: LocalModelTier): Float {
        val bytes = when (tier) {
            LocalModelTier.X_ASR_STREAMING_480MS ->
                xEncoderFile.length() + xDecoderFile.length() + xJoinerFile.length() + xTokensFile.length()
            LocalModelTier.SENSEVOICE_INT8 ->
                svModelFile.length() + svTokensFile.length()
        }
        return bytes / (1024f * 1024f)
    }

    /**
     * X-ASR 480ms 原生真流式会话实现：
     * 独立单线程串行喂音频与 decode，绝不阻塞 AudioRecord 录音线程，实时逐字触发 onPartialText，
     * 停说时仅补齐 0.45s 尾静默即完成定稿（典型耗时 30–80ms）。
     */
    private class XAsrStreamingSession(
        private val recognizer: OnlineRecognizer,
        private val decodeLock: Any,
        private val onPartialText: ((String) -> Unit)?,
    ) : StreamingAsrSession {
        private val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "voxen-local-stream").apply { isDaemon = true }
        }
        private val closed = AtomicBoolean(false)
        private val failed = AtomicBoolean(false)
        private val stream = synchronized(decodeLock) { recognizer.createStream() }
        private var lastEmitted = ""

        override val hasFailed: Boolean get() = failed.get()

        override fun offerPcm16k(pcm: ByteArray, length: Int) {
            if (closed.get() || failed.get() || length <= 0) return
            val copy = pcm.copyOf(length)
            runCatching {
                executor.execute {
                    if (closed.get() || failed.get()) return@execute
                    try {
                        val floats = pcm16ToFloats(copy, 0, copy.size)
                        val curText = synchronized(decodeLock) {
                            if (closed.get()) return@execute
                            stream.acceptWaveform(floats, WavCodec.SAMPLE_RATE_16K)
                            while (recognizer.isReady(stream)) {
                                recognizer.decode(stream)
                            }
                            recognizer.getResult(stream).text.trim()
                        }
                        if (curText.isNotEmpty() && curText != lastEmitted) {
                            lastEmitted = curText
                            runCatching { onPartialText?.invoke(curText) }
                        }
                    } catch (_: Throwable) {
                        failed.set(true)
                    }
                }
            }
        }

        override suspend fun finishAndAwaitTranscript(): String = withContext(Dispatchers.Default) {
            if (closed.get()) return@withContext lastEmitted
            val future = executor.submit<String> {
                if (closed.get()) return@submit lastEmitted
                synchronized(decodeLock) {
                    if (closed.compareAndSet(false, true)) {
                        try {
                            stream.acceptWaveform(FloatArray(TAIL_SILENCE_SAMPLES), WavCodec.SAMPLE_RATE_16K)
                            stream.inputFinished()
                            while (recognizer.isReady(stream)) {
                                recognizer.decode(stream)
                            }
                            val finalText = recognizer.getResult(stream).text.trim()
                            lastEmitted = finalText
                            finalText
                        } finally {
                            runCatching { stream.release() }
                        }
                    } else {
                        lastEmitted
                    }
                }
            }
            try {
                future.get(12L, TimeUnit.SECONDS)
            } catch (_: Throwable) {
                lastEmitted
            } finally {
                executor.shutdownNow()
            }
        }

        override fun abort() {
            if (closed.compareAndSet(false, true)) {
                runCatching {
                    executor.execute {
                        synchronized(decodeLock) {
                            runCatching { stream.release() }
                        }
                    }
                }
                executor.shutdown()
            }
        }
    }

    companion object {
        private const val MIN_SV_MODEL_BYTES = 50L * 1024L * 1024L
        private const val MIN_X_ENCODER_BYTES = 50L * 1024L * 1024L
        private const val TAIL_SILENCE_SAMPLES = 7_200 // 0.45 秒尾部静默冲刷最后一个音节
        private val TAG_REGEX = Regex("""<\|[^|>]+\|>""")

        private const val X_ASR_GH_RELEASE =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/" +
                "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05.tar.bz2"

        private val X_ASR_ARCHIVE_URLS = listOf(
            "https://gh-proxy.com/$X_ASR_GH_RELEASE",
            "https://hk.gh-proxy.com/$X_ASR_GH_RELEASE",
            X_ASR_GH_RELEASE,
        )

        private val SV_MODEL_URLS = listOf(
            "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/resolve/main/model.int8.onnx",
            "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/resolve/main/model.int8.onnx",
        )

        private val SV_TOKENS_URLS = listOf(
            "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/resolve/main/tokens.txt",
            "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/resolve/main/tokens.txt",
        )

        internal fun normalizeSenseVoiceLanguage(lang: String): String {
            val lower = lang.trim().lowercase()
            return when {
                lower.isEmpty() || lower == "auto" -> "auto"
                lower.startsWith("zh") -> "zh"
                lower.startsWith("en") -> "en"
                lower.startsWith("ja") -> "ja"
                lower.startsWith("ko") -> "ko"
                lower == "yue" -> "yue"
                else -> "auto"
            }
        }

        internal fun cleanSenseVoiceTags(raw: String): String =
            TAG_REGEX.replace(raw, "").trim()

        internal fun pcm16ToFloats(pcm16Le: ByteArray, offset: Int, length: Int): FloatArray {
            val count = length / 2
            val out = FloatArray(count)
            var idx = offset
            for (i in 0 until count) {
                val lo = pcm16Le[idx].toInt() and 0xFF
                val hi = pcm16Le[idx + 1].toInt()
                val sample = (hi shl 8) or lo
                out[i] = sample / 32768f
                idx += 2
            }
            return out
        }
    }
}

package com.voxen.app.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.voxen.app.audio.AudioCaptureEngine
import com.voxen.app.core.model.AppSettings
import com.voxen.app.core.model.AsrProtocol
import com.voxen.app.core.model.BuiltInModes
import com.voxen.app.core.model.DictationRecord
import com.voxen.app.core.model.ProcessingMode
import com.voxen.app.core.model.RecordStatus
import com.voxen.app.core.storage.HistoryRepository
import com.voxen.app.core.storage.RetainedAudioStore
import com.voxen.app.core.storage.SettingsRepository
import com.voxen.app.service.InputAccessibilityService
import com.voxen.app.service.SurroundingContext
import com.voxen.app.service.TextInsertionEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

enum class OrbPhase {
    IDLE,
    RECORDING,
    TRANSCRIBING,
    THINKING,
    INSERTED_FLASH,
}

sealed interface RecoveryBanner {
    data class CopyAvailable(
        val message: String,
        val textToCopy: String,
    ) : RecoveryBanner

    data class RetryAvailable(
        val message: String,
        val recordId: Long,
    ) : RecoveryBanner

    data class Notice(
        val message: String,
        val isError: Boolean = false,
    ) : RecoveryBanner
}

data class PipelineUiState(
    val phase: OrbPhase = OrbPhase.IDLE,
    val activeModeName: String = "轻度纠错",
    val activeModeId: String = BuiltInModes.LIGHT_EDIT_ID,
    val audioLevel: Float = 0f,
    val liveWaveform: List<Float> = listOf(0.18f, 0.28f, 0.42f, 0.28f, 0.18f),
    val elapsedMs: Long = 0L,
    val banner: RecoveryBanner? = null,
) {
    val isBusy: Boolean
        get() = phase == OrbPhase.RECORDING || phase == OrbPhase.TRANSCRIBING || phase == OrbPhase.THINKING
}

/**
 * 语音输入全链路核心状态机：
 * 录音采集 + 真流式 WebSocket 同步推流 + 本地 WAV 保底落盘 + AI 文本处理 + 四级光标直填 + 失败零丢音重试。
 */
class DictationPipeline(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val historyRepository: HistoryRepository,
    private val audioStore: RetainedAudioStore,
    private val insertionEngine: TextInsertionEngine,
    private val onPromoteMicForeground: () -> Boolean,
    private val onDemoteMicForeground: () -> Unit,
    private val onHapticEvent: (HapticKind) -> Unit,
) {
    enum class HapticKind { START, STOP, SUCCESS, ERROR, TICK }

    private val captureEngine = AudioCaptureEngine(context)
    private val batchAsrEngine = OpenAiBatchAsrEngine()
    private val llmProcessor = LlmPostProcessor()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PipelineUiState())
    val uiState: StateFlow<PipelineUiState> = _uiState.asStateFlow()

    @Volatile
    private var streamingSession: StreamingAsrSession? = null
    private var activeSettings: AppSettings = AppSettings()
    private var activeMode: ProcessingMode = BuiltInModes.defaults()[1]
    private var capturedContext: SurroundingContext = SurroundingContext()
    private var recordingStartMs: Long = 0L
    private var timerJob: Job? = null
    private var processingJob: Job? = null
    private var bannerDismissJob: Job? = null
    private var flashJob: Job? = null

    init {
        scope.launch {
            settingsRepository.settings.collect { s ->
                val mode = s.activeMode()
                _uiState.update { it.copy(activeModeName = mode.name, activeModeId = mode.id) }
            }
        }
    }

    fun onOrbTap() {
        when (_uiState.value.phase) {
            OrbPhase.IDLE, OrbPhase.INSERTED_FLASH -> startRecording()
            OrbPhase.RECORDING -> stopAndProcess()
            OrbPhase.TRANSCRIBING, OrbPhase.THINKING -> cancelProcessing()
        }
    }

    fun startRecording() {
        if (_uiState.value.phase == OrbPhase.RECORDING ||
            _uiState.value.phase == OrbPhase.TRANSCRIBING ||
            _uiState.value.phase == OrbPhase.THINKING
        ) return

        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!micGranted) {
            showBanner(RecoveryBanner.Notice("请先在 Voxen 中授予麦克风权限", isError = true))
            onHapticEvent(HapticKind.ERROR)
            return
        }

        if (InputAccessibilityService.isCurrentFieldSensitive()) {
            showBanner(RecoveryBanner.Notice("已自动保护密码/敏感输入框", isError = false))
            onHapticEvent(HapticKind.ERROR)
            return
        }

        processingJob?.cancel()
        flashJob?.cancel()
        dismissBanner()

        scope.launch {
            val settings = settingsRepository.snapshot()
            if (!settings.asr.isConfigured) {
                showBanner(RecoveryBanner.Notice("请先在 Voxen 配置语音识别 API", isError = true))
                onHapticEvent(HapticKind.ERROR)
                return@launch
            }
            if (!onPromoteMicForeground()) {
                showBanner(RecoveryBanner.Notice("无法启动麦克风前台服务，请检查系统权限", isError = true))
                onHapticEvent(HapticKind.ERROR)
                return@launch
            }

            activeSettings = settings
            activeMode = settings.activeMode()
            capturedContext = withContext(Dispatchers.Default) {
                InputAccessibilityService.captureSurroundingContext()
            }

            // 如果启用了真流式 WebSocket 协议，在开麦瞬间同步握手建连
            streamingSession = if (settings.asr.protocol != AsrProtocol.OPENAI_COMPAT_HTTP) {
                runCatching {
                    OpenAiRealtimeAsrSession(
                        config = settings.asr,
                        vocabulary = settings.vocabulary,
                    )
                }.getOrNull()
            } else {
                null
            }

            try {
                withContext(Dispatchers.IO) {
                    @Suppress("MissingPermission")
                    captureEngine.start(
                        onLevel = ::handleAudioLevel,
                        onPcmChunk = { chunk, len ->
                            streamingSession?.offerPcm16k(chunk, len)
                        },
                        onLive = {
                            scope.launch { onHapticEvent(HapticKind.START) }
                        },
                        onError = { err ->
                            scope.launch { handleCaptureFailure(err) }
                        },
                    )
                }
            } catch (e: Exception) {
                streamingSession?.abort()
                streamingSession = null
                onDemoteMicForeground()
                showBanner(RecoveryBanner.Notice(HttpClients.friendlyError(e), isError = true))
                onHapticEvent(HapticKind.ERROR)
                return@launch
            }

            recordingStartMs = System.currentTimeMillis()
            _uiState.update {
                it.copy(
                    phase = OrbPhase.RECORDING,
                    elapsedMs = 0L,
                    audioLevel = 0f,
                )
            }
            startElapsedTimer()
        }
    }

    fun stopAndProcess() {
        if (_uiState.value.phase != OrbPhase.RECORDING) return
        timerJob?.cancel()
        onHapticEvent(HapticKind.STOP)
        _uiState.update { it.copy(phase = OrbPhase.TRANSCRIBING, audioLevel = 0f) }

        val wsSession = streamingSession
        streamingSession = null
        val settings = activeSettings
        val mode = activeMode
        val ctx = capturedContext

        processingJob = scope.launch {
            var tempWav: File? = null
            try {
                val outcome = withContext(NonCancellable + Dispatchers.IO) {
                    captureEngine.stop()
                }
                onDemoteMicForeground()

                when (outcome) {
                    null -> {
                        wsSession?.abort()
                        resetToIdle()
                        return@launch
                    }
                    AudioCaptureEngine.StopOutcome.TimedOut -> {
                        wsSession?.abort()
                        resetToIdle()
                        showBanner(RecoveryBanner.Notice("麦克风释放超时，请稍后再试", isError = true))
                        return@launch
                    }
                    is AudioCaptureEngine.StopOutcome.Failed -> {
                        wsSession?.abort()
                        resetToIdle()
                        showBanner(RecoveryBanner.Notice("录音中断：${HttpClients.friendlyError(outcome.error)}", isError = true))
                        return@launch
                    }
                    is AudioCaptureEngine.StopOutcome.Completed -> {
                        tempWav = outcome.result.wavFile
                        if (outcome.result.pcmBytes < MIN_AUDIO_BYTES || !outcome.result.hasSpeech) {
                            wsSession?.abort()
                            resetToIdle()
                            showBanner(RecoveryBanner.Notice("未检测到清晰语音", isError = false), autoHideMs = 2200L)
                            return@launch
                        }
                        runTranscribeAndDeliver(
                            wavFile = outcome.result.wavFile,
                            durationMs = outcome.result.durationMs,
                            wsSession = wsSession,
                            settings = settings,
                            mode = mode,
                            surrounding = ctx,
                            retryRecordId = null,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                wsSession?.abort()
                onDemoteMicForeground()
                resetToIdle()
                throw ce
            } finally {
                tempWav?.let { file ->
                    withContext(NonCancellable + Dispatchers.IO) {
                        if (file.exists()) file.delete()
                    }
                }
            }
        }
    }

    fun cancelRecording() {
        if (_uiState.value.phase != OrbPhase.RECORDING) return
        timerJob?.cancel()
        streamingSession?.abort()
        streamingSession = null
        onHapticEvent(HapticKind.STOP)
        _uiState.update { it.copy(phase = OrbPhase.IDLE, audioLevel = 0f, elapsedMs = 0L) }
        scope.launch {
            val outcome = withContext(NonCancellable + Dispatchers.IO) { captureEngine.stop() }
            onDemoteMicForeground()
            if (outcome is AudioCaptureEngine.StopOutcome.Completed) {
                withContext(Dispatchers.IO) { outcome.result.wavFile.delete() }
            }
            showBanner(RecoveryBanner.Notice("已取消本次录音", isError = false), autoHideMs = 1600L)
        }
    }

    fun cancelProcessing() {
        if (_uiState.value.phase != OrbPhase.TRANSCRIBING && _uiState.value.phase != OrbPhase.THINKING) return
        processingJob?.cancel()
        processingJob = null
        streamingSession?.abort()
        streamingSession = null
        onHapticEvent(HapticKind.STOP)
        resetToIdle()
        showBanner(RecoveryBanner.Notice("已中止处理", isError = false), autoHideMs = 1600L)
    }

    /**
     * 对失败记录一键重试：直接复用本地已留存的 WAV 音频，重新执行语音识别、AI 整理并填入当前光标。
     */
    fun retryRecord(recordId: Long, overrideModeId: String? = null) {
        if (_uiState.value.isBusy) return
        dismissBanner()
        processingJob = scope.launch {
            val existing = historyRepository.getById(recordId)
            val audioFile = existing?.audioPath?.let(::File)?.takeIf { it.exists() }
            if (existing == null || audioFile == null) {
                showBanner(RecoveryBanner.Notice("原始录音文件已清理，无法重试", isError = true))
                return@launch
            }
            val settings = settingsRepository.snapshot()
            val mode = overrideModeId?.let { id -> settings.modes.firstOrNull { it.id == id } }
                ?: settings.modes.firstOrNull { it.id == existing.modeId }
                ?: settings.activeMode()
            val ctx = withContext(Dispatchers.Default) {
                InputAccessibilityService.captureSurroundingContext()
            }
            _uiState.update { it.copy(phase = OrbPhase.TRANSCRIBING) }
            runTranscribeAndDeliver(
                wavFile = audioFile,
                durationMs = existing.durationMs,
                wsSession = null,
                settings = settings,
                mode = mode,
                surrounding = ctx,
                retryRecordId = existing.id,
            )
        }
    }

    /**
     * 对历史页中的既有转写文本切换模式重新整理（无需重录音频）。
     */
    suspend fun reprocessExistingText(recordId: Long, targetModeId: String): Result<String> {
        val existing = historyRepository.getById(recordId)
            ?: return Result.failure(IOException("记录不存在"))
        val raw = existing.rawText.ifBlank { existing.finalText }
        if (raw.isBlank()) return Result.failure(IOException("该记录没有可用原文"))
        val settings = settingsRepository.snapshot()
        val mode = settings.modes.firstOrNull { it.id == targetModeId }
            ?: return Result.failure(IOException("未找到对应模式"))

        return runCatching {
            val started = System.currentTimeMillis()
            val cleaned = llmProcessor.process(
                rawTranscript = raw,
                mode = mode,
                config = settings.llm,
                vocabulary = settings.vocabulary,
                replacements = settings.replacements,
                sourceAppLabel = existing.sourceAppLabel,
            )
            val llmMs = System.currentTimeMillis() - started
            historyRepository.updateRecord(
                existing.copy(
                    modeId = mode.id,
                    modeName = mode.name,
                    finalText = cleaned,
                    llmLatencyMs = llmMs,
                    status = RecordStatus.SUCCESS,
                    errorMessage = "",
                )
            )
            cleaned
        }
    }

    fun copyLastTranscript() {
        val last = historyRepository.lastSuccessText.value
        if (last.isBlank()) {
            showBanner(RecoveryBanner.Notice("暂无可复制的历史转录", isError = false), autoHideMs = 1800L)
            return
        }
        insertionEngine.copyToClipboard(last)
        onHapticEvent(HapticKind.TICK)
        showBanner(RecoveryBanner.Notice("已复制上一段转录内容", isError = false), autoHideMs = 1800L)
    }

    fun copySpecificText(text: String) {
        insertionEngine.copyToClipboard(text)
        onHapticEvent(HapticKind.TICK)
        dismissBanner()
    }

    fun dismissBanner() {
        bannerDismissJob?.cancel()
        bannerDismissJob = null
        _uiState.update { it.copy(banner = null) }
    }

    fun shutdown() {
        timerJob?.cancel()
        processingJob?.cancel()
        bannerDismissJob?.cancel()
        flashJob?.cancel()
        streamingSession?.abort()
        streamingSession = null
    }

    private suspend fun runTranscribeAndDeliver(
        wavFile: File,
        durationMs: Long,
        wsSession: StreamingAsrSession?,
        settings: AppSettings,
        mode: ProcessingMode,
        surrounding: SurroundingContext,
        retryRecordId: Long?,
    ) {
        val asrStarted = System.currentTimeMillis()
        var asrError: Throwable? = null

        val rawTranscript: String = try {
            if (wsSession != null && !wsSession.hasFailed) {
                try {
                    wsSession.finishAndAwaitTranscript()
                } catch (wsErr: Throwable) {
                    if (wsErr is CancellationException) throw wsErr
                    // 流式连接若在末尾或中途出错且开启了 HTTP 兜底，则无缝用本地 WAV 走批处理（仅当同地址兼容时）
                    if (settings.asr.autoFallbackToHttp && settings.asr.protocol == AsrProtocol.OPENAI_REALTIME_WS) {
                        batchAsrEngine.transcribeFile(wavFile, settings.asr, settings.vocabulary)
                    } else {
                        throw wsErr
                    }
                }
            } else if (settings.asr.protocol == AsrProtocol.OPENAI_COMPAT_HTTP) {
                batchAsrEngine.transcribeFile(wavFile, settings.asr, settings.vocabulary)
            } else {
                // 对失败重试的音频执行流式回放上传（保持所选协议一致）
                replayWavThroughRealtime(wavFile, settings)
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            asrError = e
            ""
        }

        val asrMs = System.currentTimeMillis() - asrStarted

        if (asrError != null) {
            val retainedPath = audioStore.retain(wavFile)
            val errMsg = HttpClients.friendlyError(asrError)
            val savedId = persistFailure(
                retryRecordId = retryRecordId,
                mode = mode,
                surrounding = surrounding,
                durationMs = durationMs,
                errorMsg = errMsg,
                audioPath = retainedPath,
                maxItems = settings.maxHistoryItems,
            )
            resetToIdle()
            onHapticEvent(HapticKind.ERROR)
            if (retainedPath != null && savedId > 0L) {
                showBanner(RecoveryBanner.RetryAvailable(errMsg, savedId), autoHideMs = 12_000L)
            } else {
                showBanner(RecoveryBanner.Notice(errMsg, isError = true), autoHideMs = 5_000L)
            }
            return
        }

        if (rawTranscript.isBlank()) {
            resetToIdle()
            showBanner(RecoveryBanner.Notice("未识别到有效内容", isError = false), autoHideMs = 2200L)
            return
        }

        // 进入 AI 文本处理阶段（思考胶囊）
        val willRunLlm = settings.llm.enabled && !mode.bypassLlm && settings.llm.isConfigured
        if (willRunLlm) {
            _uiState.update { it.copy(phase = OrbPhase.THINKING) }
        }

        val llmStarted = System.currentTimeMillis()
        var llmFailedNotice: String? = null
        val finalText = try {
            llmProcessor.process(
                rawTranscript = rawTranscript,
                mode = mode,
                config = settings.llm,
                vocabulary = settings.vocabulary,
                replacements = settings.replacements,
                sourceAppLabel = surrounding.appLabel,
            )
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            if (settings.llm.fallbackToRawOnFailure) {
                llmFailedNotice = "AI 整理超时，已填入原始转写"
                OutputGuard.applyReplacements(rawTranscript, settings.replacements)
            } else {
                val retainedPath = audioStore.retain(wavFile)
                val errMsg = "AI 整理失败：${HttpClients.friendlyError(e)}"
                val savedId = persistFailure(
                    retryRecordId = retryRecordId,
                    mode = mode,
                    surrounding = surrounding,
                    durationMs = durationMs,
                    errorMsg = errMsg,
                    audioPath = retainedPath,
                    maxItems = settings.maxHistoryItems,
                    rawText = rawTranscript,
                )
                resetToIdle()
                onHapticEvent(HapticKind.ERROR)
                if (retainedPath != null && savedId > 0L) {
                    showBanner(RecoveryBanner.RetryAvailable(errMsg, savedId), autoHideMs = 12_000L)
                } else {
                    showBanner(RecoveryBanner.CopyAvailable("AI 整理失败 · 可复制语音原文", rawTranscript), autoHideMs = 10_000L)
                }
                return
            }
        }
        val llmMs = if (willRunLlm) System.currentTimeMillis() - llmStarted else 0L

        // 持久化成功历史记录（若是重试成功则原地更新并清理临时失败音频）
        if (settings.saveHistory) {
            val record = DictationRecord(
                id = retryRecordId ?: 0L,
                createdAtMs = System.currentTimeMillis(),
                modeId = mode.id,
                modeName = mode.name,
                rawText = rawTranscript,
                finalText = finalText,
                sourcePackage = surrounding.packageName,
                sourceAppLabel = surrounding.appLabel,
                durationMs = durationMs,
                asrLatencyMs = asrMs,
                llmLatencyMs = llmMs,
                status = RecordStatus.SUCCESS,
                errorMessage = "",
                audioPath = null,
            )
            if (retryRecordId != null) {
                val old = historyRepository.getById(retryRecordId)
                historyRepository.updateRecord(record)
                audioStore.delete(old?.audioPath)
            } else {
                historyRepository.insert(record, settings.maxHistoryItems)
            }
        }

        // 光标自动填入
        val liveSurrounding = withContext(Dispatchers.Default) {
            InputAccessibilityService.captureSurroundingContext()
        }
        val insertResult = withContext(Dispatchers.Default) {
            insertionEngine.insert(
                text = finalText,
                surrounding = liveSurrounding,
                neverUseClipboard = settings.neverUseClipboard,
            )
        }

        when (insertResult) {
            TextInsertionEngine.Result.INSERTED -> {
                onHapticEvent(HapticKind.SUCCESS)
                flashInserted()
                if (llmFailedNotice != null) {
                    showBanner(RecoveryBanner.Notice(llmFailedNotice, isError = false), autoHideMs = 3_000L)
                }
            }
            TextInsertionEngine.Result.BLOCKED_SENSITIVE -> {
                resetToIdle()
                onHapticEvent(HapticKind.ERROR)
                showBanner(RecoveryBanner.Notice("检测到敏感输入框，已拦截填入", isError = true))
            }
            TextInsertionEngine.Result.NO_TARGET_FIELD,
            TextInsertionEngine.Result.FAILED -> {
                resetToIdle()
                onHapticEvent(HapticKind.ERROR)
                showBanner(
                    RecoveryBanner.CopyAvailable("复制上一段转录内容", finalText),
                    autoHideMs = 10_000L,
                )
            }
        }
    }

    private suspend fun replayWavThroughRealtime(wavFile: File, settings: AppSettings): String =
        withContext(Dispatchers.IO) {
            val session = OpenAiRealtimeAsrSession(settings.asr, settings.vocabulary)
            try {
                wavFile.inputStream().use { input ->
                    // 跳过 44 字节 WAV 文件头
                    var skipped = 0L
                    while (skipped < 44L) {
                        val s = input.skip(44L - skipped)
                        if (s <= 0) break
                        skipped += s
                    }
                    val buf = ByteArray(3_200)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        session.offerPcm16k(buf, read)
                        delay(15L)
                    }
                }
                session.finishAndAwaitTranscript()
            } catch (e: Throwable) {
                session.abort()
                throw e
            }
        }

    private suspend fun persistFailure(
        retryRecordId: Long?,
        mode: ProcessingMode,
        surrounding: SurroundingContext,
        durationMs: Long,
        errorMsg: String,
        audioPath: String?,
        maxItems: Int,
        rawText: String = "",
    ): Long {
        val record = DictationRecord(
            id = retryRecordId ?: 0L,
            createdAtMs = System.currentTimeMillis(),
            modeId = mode.id,
            modeName = mode.name,
            rawText = rawText,
            finalText = "",
            sourcePackage = surrounding.packageName,
            sourceAppLabel = surrounding.appLabel,
            durationMs = durationMs,
            status = RecordStatus.FAILED,
            errorMessage = errorMsg,
            audioPath = audioPath,
        )
        return if (retryRecordId != null) {
            historyRepository.updateRecord(record)
            retryRecordId
        } else {
            historyRepository.insert(record, maxItems)
        }
    }

    private fun handleCaptureFailure(err: Throwable) {
        if (_uiState.value.phase != OrbPhase.RECORDING) return
        timerJob?.cancel()
        streamingSession?.abort()
        streamingSession = null
        scope.launch {
            withContext(NonCancellable + Dispatchers.IO) { captureEngine.stop() }
            onDemoteMicForeground()
            resetToIdle()
            onHapticEvent(HapticKind.ERROR)
            showBanner(RecoveryBanner.Notice("麦克风异常：${HttpClients.friendlyError(err)}", isError = true))
        }
    }

    private fun handleAudioLevel(level: Float) {
        _uiState.update { state ->
            if (state.phase != OrbPhase.RECORDING) return@update state
            // 生成对称有机 5 柱声波（中心最高、两侧自然衰减）
            val base = level.coerceIn(0f, 1f)
            val prev = state.liveWaveform
            val b0 = (prev.getOrElse(0) { 0.2f } * 0.45f + (0.18f + base * 0.55f) * 0.55f)
            val b1 = (prev.getOrElse(1) { 0.3f } * 0.35f + (0.26f + base * 0.72f) * 0.65f)
            val b2 = (prev.getOrElse(2) { 0.4f } * 0.28f + (0.34f + base * 0.66f) * 0.72f)
            val b3 = (prev.getOrElse(3) { 0.3f } * 0.38f + (0.24f + base * 0.74f) * 0.62f)
            val b4 = (prev.getOrElse(4) { 0.2f } * 0.48f + (0.16f + base * 0.50f) * 0.52f)
            state.copy(
                audioLevel = base,
                liveWaveform = listOf(b0, b1, b2, b3, b4).map { it.coerceIn(0.14f, 1f) },
            )
        }
    }

    private fun startElapsedTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (_uiState.value.phase == OrbPhase.RECORDING) {
                _uiState.update { it.copy(elapsedMs = System.currentTimeMillis() - recordingStartMs) }
                delay(200L)
            }
        }
    }

    private fun flashInserted() {
        flashJob?.cancel()
        _uiState.update { it.copy(phase = OrbPhase.INSERTED_FLASH) }
        flashJob = scope.launch {
            delay(750L)
            if (_uiState.value.phase == OrbPhase.INSERTED_FLASH) {
                _uiState.update { it.copy(phase = OrbPhase.IDLE) }
            }
        }
    }

    private fun resetToIdle() {
        _uiState.update { it.copy(phase = OrbPhase.IDLE, audioLevel = 0f, elapsedMs = 0L) }
    }

    private fun showBanner(banner: RecoveryBanner, autoHideMs: Long = 5_000L) {
        bannerDismissJob?.cancel()
        _uiState.update { it.copy(banner = banner) }
        bannerDismissJob = scope.launch {
            delay(autoHideMs)
            _uiState.update { if (it.banner == banner) it.copy(banner = null) else it }
        }
    }

    companion object {
        private const val MIN_AUDIO_BYTES = 4_800L // ~150ms 最短有效语音
    }
}

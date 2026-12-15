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
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    /** 经低通阻尼滤波的平缓语音能量（驱动极淡柔和光晕呼吸，绝不抖动） */
    val smoothAudioGlow: Float = 0f,
    val elapsedMs: Long = 0L,
    val banner: RecoveryBanner? = null,
) {
    val isBusy: Boolean
        get() = phase == OrbPhase.RECORDING || phase == OrbPhase.TRANSCRIBING || phase == OrbPhase.THINKING
}

/**
 * 极速优化后的语音输入核心状态机：
 * 1. 录音零阻塞启动：直接读取内存设置快照，并后台异步预热 TLS 连接池或本地 SenseVoice 模型。
 * 2. 流式模式（豆包 2.0 / 阿里百炼 / OpenAI Realtime）：停说瞬间**并行**发送 WebSocket commit 与释放麦克风，0 等待驱动收尾！
 * 3. 本地离线模式（SenseVoice INT8）：直接消费内存 PCM，零磁盘读写，小米 14 约 100–250ms 出字！
 * 4. 关键路径上屏绝对优先：先立刻光标填入，历史写库与音频清理完全异步后置（0ms 体感阻塞）！
 * 5. 记录完整 6 阶段计时（停麦 / 压缩 / 识别 / 整理 / 上屏 / 总等待）。
 */
class DictationPipeline(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val historyRepository: HistoryRepository,
    private val audioStore: RetainedAudioStore,
    private val localSenseVoiceEngine: OnDeviceSenseVoiceEngine,
    private val insertionEngine: TextInsertionEngine,
    private val onPromoteMicForeground: () -> Boolean,
    private val onDemoteMicForeground: () -> Unit,
    private val onHapticEvent: (HapticKind) -> Unit,
) {
    enum class HapticKind { START, STOP, SUCCESS, ERROR, TICK }

    private val captureEngine = AudioCaptureEngine(context)
    private val batchAsrEngine = OpenAiBatchAsrEngine(context.cacheDir)
    private val llmProcessor = LlmPostProcessor()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PipelineUiState())
    val uiState: StateFlow<PipelineUiState> = _uiState.asStateFlow()

    @Volatile
    private var streamingSession: StreamingAsrSession? = null
    @Volatile
    private var startingRecording: Boolean = false
    private var activeSettings: AppSettings = AppSettings()
    private var activeMode: ProcessingMode = BuiltInModes.defaults()[1]
    @Volatile
    private var capturedContext: SurroundingContext = SurroundingContext()
    private var recordingStartMs: Long = 0L
    private var timerJob: Job? = null
    private var localLivePreviewJob: Job? = null
    private var processingJob: Job? = null
    private var bannerDismissJob: Job? = null
    private var flashJob: Job? = null

    // 方案 A：输入框原地实时流式上字状态（全程由 liveEditMutex 串行保护，Leading+Trailing 节流绝不吞尾词）
    private val liveEditMutex = Mutex()
    @Volatile
    private var liveCommittedText: String = ""
    @Volatile
    private var liveSyncHealthy: Boolean = false
    @Volatile
    private var lastLiveUpdateMs: Long = 0L
    @Volatile
    private var pendingLiveText: String = ""
    private var liveTrailingFlushJob: Job? = null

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
        if (_uiState.value.isBusy || startingRecording) return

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

        // 零阻塞内存快照，瞬间开麦
        val settings = settingsRepository.current()
        val effectiveLocalTier = if (settings.asr.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX) {
            localSenseVoiceEngine.resolveEffectiveTier(settings.asr.localModelTier)
        } else {
            null
        }
        if (settings.asr.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX && effectiveLocalTier == null) {
            showBanner(RecoveryBanner.Notice("请先在 Voxen「配置 → 语音识别」一键下载本地离线模型", isError = true))
            onHapticEvent(HapticKind.ERROR)
            return
        }
        if (!settings.asr.isConfigured) {
            showBanner(RecoveryBanner.Notice("请先在 Voxen 配置语音识别引擎", isError = true))
            onHapticEvent(HapticKind.ERROR)
            return
        }
        if (!onPromoteMicForeground()) {
            showBanner(RecoveryBanner.Notice("无法启动麦克风前台服务，请检查系统权限", isError = true))
            onHapticEvent(HapticKind.ERROR)
            return
        }

        activeSettings = settings
        activeMode = settings.activeMode()
        capturedContext = SurroundingContext()
        localLivePreviewJob?.cancel()
        localLivePreviewJob = null
        liveTrailingFlushJob?.cancel()
        liveTrailingFlushJob = null
        liveCommittedText = ""
        pendingLiveText = ""
        liveSyncHealthy = settings.liveStreamingInput
        lastLiveUpdateMs = 0L

        // 后台异步预热：连接池预建 TLS + 本地模型预热 + 捕获当前上下文（全部不阻塞开麦！）
        scope.launch(Dispatchers.IO) {
            if (effectiveLocalTier != null) {
                localSenseVoiceEngine.warmUp(effectiveLocalTier, settings.asr.language)
            } else if (settings.asr.protocol == AsrProtocol.OPENAI_COMPAT_HTTP) {
                HttpClients.preWarmOrigin(settings.asr.baseUrl)
            }
            if (settings.llm.enabled && !activeMode.bypassLlm && settings.llm.isConfigured) {
                HttpClients.preWarmOrigin(settings.llm.baseUrl)
            }
        }
        scope.launch(Dispatchers.Default) {
            capturedContext = InputAccessibilityService.captureSurroundingContext()
        }

        // 流式协议（含本机 X-ASR 真流式 + 豆包/百炼/OpenAI 云端真流式）：开麦瞬间建立流式会话
        streamingSession = createStreamingSessionIfNeeded(settings, effectiveLocalTier)

        val keepMemPcm = effectiveLocalTier == com.voxen.app.core.model.LocalModelTier.SENSEVOICE_INT8
        startingRecording = true

        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    @Suppress("MissingPermission")
                    captureEngine.start(
                        keepInMemoryPcm = keepMemPcm,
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
                startingRecording = false
                streamingSession?.abort()
                streamingSession = null
                liveSyncHealthy = false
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
                    smoothAudioGlow = 0.08f,
                )
            }
            startingRecording = false
            startElapsedTimer()
            // 仅当使用旧版 SenseVoice 整句模型时才启用滑窗预览；X-ASR 480ms 已通过原生 OnlineRecognizer 逐字真流式输出！
            if (settings.liveStreamingInput &&
                effectiveLocalTier == com.voxen.app.core.model.LocalModelTier.SENSEVOICE_INT8 &&
                streamingSession == null
            ) {
                startLocalLivePreviewLoop(settings)
            }
        }
    }

    fun stopAndProcess() {
        if (_uiState.value.phase != OrbPhase.RECORDING) return
        val stopTapMs = System.currentTimeMillis()
        timerJob?.cancel()
        localLivePreviewJob?.cancel()
        localLivePreviewJob = null
        liveTrailingFlushJob?.cancel()
        liveTrailingFlushJob = null
        liveSyncHealthy = false
        onHapticEvent(HapticKind.STOP)
        _uiState.update { it.copy(phase = OrbPhase.TRANSCRIBING, smoothAudioGlow = 0f) }

        val wsSession = streamingSession
        streamingSession = null
        val settings = activeSettings
        val mode = activeMode
        val ctx = capturedContext

        processingJob = scope.launch {
            var tempWav: File? = null
            try {
                // 关键优化：AudioRecord 读循环一停立刻触发流式 WebSocket commit，
                // 既确保最后一帧尾音 100% 发出不吞字，又与 AudioRecord.release()/WAV 写头并行！
                val wsCommitTriggered = java.util.concurrent.atomic.AtomicBoolean(false)
                val parallelWsDeferredRef = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Deferred<Result<String>>?>(null)
                val startWsCommit: () -> Unit = {
                    if (wsSession != null && !wsSession.hasFailed && wsCommitTriggered.compareAndSet(false, true)) {
                        parallelWsDeferredRef.set(
                            async(Dispatchers.IO) {
                                runCatching { wsSession.finishAndAwaitTranscript() }
                            }
                        )
                    }
                }

                val outcome = withContext(NonCancellable + Dispatchers.IO) {
                    captureEngine.stop(onReadLoopFinished = startWsCommit)
                }
                startWsCommit()
                val parallelWsDeferred = parallelWsDeferredRef.get()
                val stopCaptureMs = System.currentTimeMillis() - stopTapMs
                onDemoteMicForeground()

                when (outcome) {
                    null -> {
                        parallelWsDeferred?.cancel()
                        wsSession?.abort()
                        resetToIdle()
                        return@launch
                    }
                    AudioCaptureEngine.StopOutcome.TimedOut -> {
                        parallelWsDeferred?.cancel()
                        wsSession?.abort()
                        resetToIdle()
                        showBanner(RecoveryBanner.Notice("麦克风释放超时，请稍后再试", isError = true))
                        return@launch
                    }
                    is AudioCaptureEngine.StopOutcome.Failed -> {
                        parallelWsDeferred?.cancel()
                        wsSession?.abort()
                        resetToIdle()
                        showBanner(RecoveryBanner.Notice("录音中断：${HttpClients.friendlyError(outcome.error)}", isError = true))
                        return@launch
                    }
                    is AudioCaptureEngine.StopOutcome.Completed -> {
                        tempWav = outcome.result.wavFile
                        if (outcome.result.pcmBytes < MIN_AUDIO_BYTES || !outcome.result.hasSpeech) {
                            parallelWsDeferred?.cancel()
                            wsSession?.abort()
                            eraseLiveDraftIfAny(ctx)
                            resetToIdle()
                            showBanner(RecoveryBanner.Notice("未检测到清晰语音", isError = false), autoHideMs = 2000L)
                            return@launch
                        }
                        runTranscribeAndDeliver(
                            wavFile = outcome.result.wavFile,
                            inMemoryPcm = outcome.result.inMemoryPcm,
                            durationMs = outcome.result.durationMs,
                            stopTapMs = stopTapMs,
                            stopCaptureMs = stopCaptureMs,
                            parallelWsResult = parallelWsDeferred?.await(),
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
                    scope.launch(NonCancellable + Dispatchers.IO) {
                        if (file.exists()) file.delete()
                    }
                }
            }
        }
    }

    fun cancelRecording() {
        if (_uiState.value.phase != OrbPhase.RECORDING) return
        timerJob?.cancel()
        localLivePreviewJob?.cancel()
        localLivePreviewJob = null
        liveTrailingFlushJob?.cancel()
        liveTrailingFlushJob = null
        liveSyncHealthy = false
        streamingSession?.abort()
        streamingSession = null
        val ctx = capturedContext
        onHapticEvent(HapticKind.STOP)
        _uiState.update { it.copy(phase = OrbPhase.IDLE, smoothAudioGlow = 0f, elapsedMs = 0L) }
        scope.launch {
            eraseLiveDraftIfAny(ctx)
            val outcome = withContext(NonCancellable + Dispatchers.IO) { captureEngine.stop() }
            onDemoteMicForeground()
            if (outcome is AudioCaptureEngine.StopOutcome.Completed) {
                withContext(Dispatchers.IO) { outcome.result.wavFile.delete() }
            }
            showBanner(RecoveryBanner.Notice("已取消本次录音", isError = false), autoHideMs = 1500L)
        }
    }

    fun cancelProcessing() {
        if (_uiState.value.phase != OrbPhase.TRANSCRIBING && _uiState.value.phase != OrbPhase.THINKING) return
        processingJob?.cancel()
        processingJob = null
        localLivePreviewJob?.cancel()
        localLivePreviewJob = null
        liveTrailingFlushJob?.cancel()
        liveTrailingFlushJob = null
        liveSyncHealthy = false
        streamingSession?.abort()
        streamingSession = null
        val ctx = capturedContext
        onHapticEvent(HapticKind.STOP)
        resetToIdle()
        scope.launch { eraseLiveDraftIfAny(ctx) }
        showBanner(RecoveryBanner.Notice("已中止处理", isError = false), autoHideMs = 1500L)
    }

    fun retryRecord(recordId: Long, overrideModeId: String? = null) {
        if (_uiState.value.isBusy) return
        dismissBanner()
        val startedTapMs = System.currentTimeMillis()
        processingJob = scope.launch {
            val existing = historyRepository.getById(recordId)
            val audioFile = existing?.audioPath?.let(::File)?.takeIf { it.exists() }
            if (existing == null || audioFile == null) {
                showBanner(RecoveryBanner.Notice("原始录音文件已清理，无法重试", isError = true))
                return@launch
            }
            val settings = settingsRepository.current()
            val mode = overrideModeId?.let { id -> settings.modes.firstOrNull { it.id == id } }
                ?: settings.modes.firstOrNull { it.id == existing.modeId }
                ?: settings.activeMode()
            val ctx = withContext(Dispatchers.Default) {
                InputAccessibilityService.captureSurroundingContext()
            }
            _uiState.update { it.copy(phase = OrbPhase.TRANSCRIBING) }
            runTranscribeAndDeliver(
                wavFile = audioFile,
                inMemoryPcm = null,
                durationMs = existing.durationMs,
                stopTapMs = startedTapMs,
                stopCaptureMs = 0L,
                parallelWsResult = null,
                settings = settings,
                mode = mode,
                surrounding = ctx,
                retryRecordId = existing.id,
            )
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
        localLivePreviewJob?.cancel()
        liveTrailingFlushJob?.cancel()
        processingJob?.cancel()
        bannerDismissJob?.cancel()
        flashJob?.cancel()
        streamingSession?.abort()
        streamingSession = null
    }

    private fun createStreamingSessionIfNeeded(
        settings: AppSettings,
        effectiveLocalTier: com.voxen.app.core.model.LocalModelTier? = null,
    ): StreamingAsrSession? {
        val partialCallback: ((String) -> Unit)? = if (settings.liveStreamingInput) {
            { partial -> onLivePartialTranscript(partial) }
        } else {
            null
        }
        return when (settings.asr.protocol) {
            AsrProtocol.LOCAL_SENSEVOICE_ONNX -> {
                val tier = effectiveLocalTier ?: localSenseVoiceEngine.resolveEffectiveTier(settings.asr.localModelTier)
                if (tier == com.voxen.app.core.model.LocalModelTier.X_ASR_STREAMING_480MS) {
                    localSenseVoiceEngine.createLocalStreamingSession(onPartialText = partialCallback)
                } else {
                    null
                }
            }

            AsrProtocol.DOUBAO_STREAMING_WS -> runCatching {
                DoubaoStreamingAsrSession(
                    config = settings.asr,
                    vocabulary = settings.vocabulary,
                    enableSmoothDdc = settings.asr.enableDoubaoSmoothDdc,
                    onPartialText = partialCallback,
                )
            }.getOrNull()

            AsrProtocol.DASHSCOPE_REALTIME_WS,
            AsrProtocol.OPENAI_REALTIME_WS -> runCatching {
                OpenAiRealtimeAsrSession(
                    config = settings.asr,
                    vocabulary = settings.vocabulary,
                    onPartialText = partialCallback,
                )
            }.getOrNull()

            AsrProtocol.OPENAI_COMPAT_HTTP -> null
        }
    }

    /**
     * 方案 A（SenseVoice 兼容档）：每 650ms 在后台对累计内存 PCM 推理一次。
     * 若升级到 X-ASR 480ms 则走原生逐字真流式，不会进入此滑窗循环。
     */
    private fun startLocalLivePreviewLoop(settings: AppSettings) {
        localLivePreviewJob?.cancel()
        localLivePreviewJob = scope.launch(Dispatchers.Default) {
            var lastDecodedBytes = 0
            delay(550L)
            while (_uiState.value.phase == OrbPhase.RECORDING && liveSyncHealthy) {
                val pcm = captureEngine.snapshotInMemoryPcm()
                if (pcm != null &&
                    pcm.size - lastDecodedBytes >= LOCAL_PREVIEW_MIN_DELTA_BYTES &&
                    pcm.size <= LOCAL_PREVIEW_MAX_BYTES
                ) {
                    lastDecodedBytes = pcm.size
                    val partial = runCatching {
                        localSenseVoiceEngine.transcribePcm16(
                            pcm16Le = pcm,
                            tier = com.voxen.app.core.model.LocalModelTier.SENSEVOICE_INT8,
                            language = settings.asr.language,
                        )
                    }.getOrNull().orEmpty()
                    if (partial.isNotBlank() && _uiState.value.phase == OrbPhase.RECORDING) {
                        onLivePartialTranscript(partial)
                    }
                }
                delay(LOCAL_PREVIEW_INTERVAL_MS)
            }
        }
    }

    private fun onLivePartialTranscript(rawPartial: String) {
        if (!liveSyncHealthy || _uiState.value.phase != OrbPhase.RECORDING) return
        // 流式上字同步过一遍零延迟精修（去全大写、数字规整、术语同音吸附），边说边出字也干净整齐！
        val cleaned = TranscriptRefiner.refine(rawPartial.trim(), activeSettings.vocabulary)
        if (cleaned.isEmpty() || cleaned == pendingLiveText) return
        pendingLiveText = cleaned

        val now = System.currentTimeMillis()
        val elapsed = now - lastLiveUpdateMs
        if (elapsed >= LIVE_DIFF_THROTTLE_MS) {
            liveTrailingFlushJob?.cancel()
            lastLiveUpdateMs = now
            dispatchLiveDiff(cleaned)
        } else if (liveTrailingFlushJob?.isActive != true) {
            // 尾缘补刷：若用户说完半句停顿，确保节流窗口内最新的文字 100% 补刷上屏不被吞掉
            val waitMs = (LIVE_DIFF_THROTTLE_MS - elapsed).coerceAtLeast(25L)
            liveTrailingFlushJob = scope.launch {
                delay(waitMs)
                val latest = pendingLiveText
                if (liveSyncHealthy && _uiState.value.phase == OrbPhase.RECORDING && latest.isNotEmpty()) {
                    lastLiveUpdateMs = System.currentTimeMillis()
                    dispatchLiveDiff(latest)
                }
            }
        }
    }

    private fun dispatchLiveDiff(cleaned: String) {
        scope.launch(Dispatchers.Default) {
            liveEditMutex.withLock {
                if (!liveSyncHealthy || _uiState.value.phase != OrbPhase.RECORDING) return@withLock
                val updated = insertionEngine.applyLiveStreamingUpdate(
                    previousCommitted = liveCommittedText,
                    nextRawText = cleaned,
                    surrounding = capturedContext,
                )
                if (updated != null) {
                    liveCommittedText = updated
                } else {
                    // 光标被用户手动移动或当前 App 不支持实时差量，静默停更并交由最终落字处理
                    liveSyncHealthy = false
                }
            }
        }
    }

    private suspend fun eraseLiveDraftIfAny(surrounding: SurroundingContext) {
        withContext(NonCancellable + Dispatchers.Default) {
            liveEditMutex.withLock {
                if (liveCommittedText.isNotEmpty()) {
                    insertionEngine.applyLiveStreamingUpdate(
                        previousCommitted = liveCommittedText,
                        nextRawText = "",
                        surrounding = surrounding,
                    )
                    liveCommittedText = ""
                }
            }
        }
    }

    private suspend fun runTranscribeAndDeliver(
        wavFile: File,
        inMemoryPcm: ByteArray?,
        durationMs: Long,
        stopTapMs: Long,
        stopCaptureMs: Long,
        parallelWsResult: Result<String>?,
        settings: AppSettings,
        mode: ProcessingMode,
        surrounding: SurroundingContext,
        retryRecordId: Long?,
    ) {
        val asrStarted = System.currentTimeMillis()
        var encodeMs = 0L
        var asrError: Throwable? = null

        val rawTranscript: String = try {
            when {
                // ① 真流式会话已并发完成（含本机 X-ASR 480ms 真流式 + 豆包/百炼/OpenAI 云端真流式！）
                parallelWsResult != null -> {
                    parallelWsResult.getOrElse { wsErr ->
                        if (wsErr is CancellationException) throw wsErr
                        if (settings.asr.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX) {
                            localSenseVoiceEngine.transcribeWavFile(wavFile, settings.asr.localModelTier, settings.asr.language)
                        } else if (settings.asr.autoFallbackToHttp && settings.asr.protocol == AsrProtocol.OPENAI_REALTIME_WS) {
                            val r = batchAsrEngine.transcribeFileTimed(wavFile, settings.asr, settings.vocabulary)
                            encodeMs = r.encodeMs
                            r.text
                        } else {
                            throw wsErr
                        }
                    }
                }

                // ② 本地离线整句识别（SenseVoice 内存直读或 X-ASR 重试回放）
                settings.asr.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX -> {
                    if (inMemoryPcm != null) {
                        localSenseVoiceEngine.transcribePcm16(inMemoryPcm, settings.asr.localModelTier, settings.asr.language)
                    } else {
                        localSenseVoiceEngine.transcribeWavFile(wavFile, settings.asr.localModelTier, settings.asr.language)
                    }
                }

                // ③ 通用 OpenAI 兼容 HTTP（已修复硅基流动双传 + 硬件 AAC 压缩）
                settings.asr.protocol == AsrProtocol.OPENAI_COMPAT_HTTP -> {
                    val r = batchAsrEngine.transcribeFileTimed(wavFile, settings.asr, settings.vocabulary)
                    encodeMs = r.encodeMs
                    r.text
                }

                // ④ 失败重试场景：按当前流式协议回放本地保留音频
                else -> replayWavThroughStreaming(wavFile, settings)
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            asrError = e
            ""
        }

        // 所有引擎的原始识别输出先过一遍微秒级确定性精修（自然英文大小写、带单位数字规整、拼音同音术语吸附）
        val refinedTranscript = if (rawTranscript.isNotBlank()) {
            TranscriptRefiner.refine(rawTranscript, settings.vocabulary)
        } else {
            ""
        }

        // 若是并发流式，ASR 计时从按下停止点算起更准确反映真实等待
        val asrMs = if (parallelWsResult != null) {
            (System.currentTimeMillis() - stopTapMs).coerceAtLeast(1L)
        } else {
            (System.currentTimeMillis() - asrStarted).coerceAtLeast(1L)
        }

        if (asrError != null) {
            eraseLiveDraftIfAny(surrounding)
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
                asrEngineLabel = settings.asr.protocol.badge,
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

        if (refinedTranscript.isBlank()) {
            eraseLiveDraftIfAny(surrounding)
            resetToIdle()
            showBanner(RecoveryBanner.Notice("未识别到有效内容", isError = false), autoHideMs = 2000L)
            return
        }

        // 判断是否命中零等待直出（忠实模式 / 豆包原生顺滑 / 短句极速直出）
        val willRunLlm = !llmProcessor.shouldBypassLlm(refinedTranscript, mode, settings.asr, settings.llm)
        if (willRunLlm) {
            _uiState.update { it.copy(phase = OrbPhase.THINKING) }
        }

        val llmStarted = System.currentTimeMillis()
        var llmFailedNotice: String? = null
        val finalText = try {
            llmProcessor.process(
                rawTranscript = refinedTranscript,
                mode = mode,
                config = settings.llm,
                vocabulary = settings.vocabulary,
                replacements = settings.replacements,
                sourceAppLabel = surrounding.appLabel,
                asrConfig = settings.asr,
            )
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            if (settings.llm.fallbackToRawOnFailure) {
                llmFailedNotice = "AI 整理超时，已先填入原文"
                OutputGuard.applyReplacements(refinedTranscript, settings.replacements)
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
                    rawText = refinedTranscript,
                    asrEngineLabel = settings.asr.protocol.badge,
                )
                resetToIdle()
                onHapticEvent(HapticKind.ERROR)
                if (retainedPath != null && savedId > 0L) {
                    showBanner(RecoveryBanner.RetryAvailable(errMsg, savedId), autoHideMs = 12_000L)
                } else {
                    showBanner(RecoveryBanner.CopyAvailable("AI 整理失败 · 可复制语音原文", refinedTranscript), autoHideMs = 10_000L)
                }
                return
            }
        }
        val llmMs = if (willRunLlm) (System.currentTimeMillis() - llmStarted).coerceAtLeast(1L) else 0L

        // ★ 关键路径优化：立刻执行光标填入或原地差量定稿！若实时草稿已等于成稿则 0ms 零闪烁收尾！
        val insertStarted = System.currentTimeMillis()
        val insertResult = withContext(Dispatchers.Default) {
            liveEditMutex.withLock {
                val draft = if (retryRecordId == null) liveCommittedText else ""
                liveCommittedText = ""
                insertionEngine.finalizeAfterLiveStreaming(
                    previousCommitted = draft,
                    finalText = finalText,
                    surrounding = surrounding,
                    neverUseClipboard = settings.neverUseClipboard,
                )
            }
        }
        val insertMs = (System.currentTimeMillis() - insertStarted).coerceAtLeast(1L)
        val totalWaitMs = (System.currentTimeMillis() - stopTapMs).coerceAtLeast(1L)

        when (insertResult) {
            TextInsertionEngine.Result.INSERTED -> {
                onHapticEvent(HapticKind.SUCCESS)
                flashInserted()
                if (llmFailedNotice != null) {
                    showBanner(RecoveryBanner.Notice(llmFailedNotice, isError = false), autoHideMs = 2800L)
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

        // ★ 异步后置落库：文字已经上屏后再静默写入历史与 6 阶段耗时，体感延迟 0ms！
        val engineBadge = when (settings.asr.protocol) {
            AsrProtocol.LOCAL_SENSEVOICE_ONNX -> when (localSenseVoiceEngine.resolveEffectiveTier(settings.asr.localModelTier)) {
                com.voxen.app.core.model.LocalModelTier.X_ASR_STREAMING_480MS -> "X-ASR 流式"
                com.voxen.app.core.model.LocalModelTier.SENSEVOICE_INT8 -> "SenseVoice"
                null -> settings.asr.protocol.badge
            }
            else -> settings.asr.protocol.badge
        }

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
                stopCaptureMs = stopCaptureMs,
                encodeMs = encodeMs,
                asrLatencyMs = asrMs,
                llmLatencyMs = llmMs,
                insertLatencyMs = insertMs,
                totalWaitMs = totalWaitMs,
                asrEngineLabel = engineBadge,
                status = RecordStatus.SUCCESS,
                errorMessage = "",
                audioPath = null,
            )
            scope.launch(NonCancellable + Dispatchers.IO) {
                if (retryRecordId != null) {
                    val old = historyRepository.getById(retryRecordId)
                    historyRepository.updateRecord(record)
                    audioStore.delete(old?.audioPath)
                } else {
                    historyRepository.insert(record, settings.maxHistoryItems)
                }
            }
        }
    }

    private suspend fun replayWavThroughStreaming(wavFile: File, settings: AppSettings): String =
        withContext(Dispatchers.IO) {
            val session = createStreamingSessionIfNeeded(settings)
                ?: throw IOException("未找到可用的流式识别会话")
            try {
                wavFile.inputStream().use { input ->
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
                        delay(12L)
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
        asrEngineLabel: String = "",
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
            asrEngineLabel = asrEngineLabel,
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
        localLivePreviewJob?.cancel()
        localLivePreviewJob = null
        liveTrailingFlushJob?.cancel()
        liveTrailingFlushJob = null
        liveSyncHealthy = false
        streamingSession?.abort()
        streamingSession = null
        val ctx = capturedContext
        scope.launch {
            eraseLiveDraftIfAny(ctx)
            withContext(NonCancellable + Dispatchers.IO) { captureEngine.stop() }
            onDemoteMicForeground()
            resetToIdle()
            onHapticEvent(HapticKind.ERROR)
            showBanner(RecoveryBanner.Notice("麦克风异常：${HttpClients.friendlyError(err)}", isError = true))
        }
    }

    /** 快起缓落声学包络滤波：开口瞬间波形条灵敏响应，停顿回落丝滑柔和、绝不生硬抖动 */
    private fun handleAudioLevel(level: Float) {
        _uiState.update { state ->
            if (state.phase != OrbPhase.RECORDING) return@update state
            val target = level.coerceIn(0f, 1f)
            val smoothed = if (target >= state.smoothAudioGlow) {
                state.smoothAudioGlow * 0.45f + target * 0.55f
            } else {
                state.smoothAudioGlow * 0.76f + target * 0.24f
            }
            state.copy(smoothAudioGlow = smoothed.coerceIn(0.05f, 1f))
        }
    }

    private fun startElapsedTimer() {
        timerJob?.cancel()
        timerJob = scope.launch {
            while (_uiState.value.phase == OrbPhase.RECORDING) {
                _uiState.update { it.copy(elapsedMs = System.currentTimeMillis() - recordingStartMs) }
                delay(250L)
            }
        }
    }

    private fun flashInserted() {
        flashJob?.cancel()
        _uiState.update { it.copy(phase = OrbPhase.INSERTED_FLASH) }
        flashJob = scope.launch {
            delay(650L)
            if (_uiState.value.phase == OrbPhase.INSERTED_FLASH) {
                _uiState.update { it.copy(phase = OrbPhase.IDLE) }
            }
        }
    }

    private fun resetToIdle() {
        _uiState.update { it.copy(phase = OrbPhase.IDLE, smoothAudioGlow = 0f, elapsedMs = 0L) }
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
        private const val MIN_AUDIO_BYTES = 4_800L
        private const val LIVE_DIFF_THROTTLE_MS = 95L
        private const val LOCAL_PREVIEW_INTERVAL_MS = 650L
        // 至少新增 ~0.4 秒音频（12.8KB）才触发下一次本地实时预览，避免静音空跑推理
        private const val LOCAL_PREVIEW_MIN_DELTA_BYTES = 12_800
        // 单句超 25 秒（800KB）后暂停本地滑窗预览，把算力留给停说后的最终整句识别
        private const val LOCAL_PREVIEW_MAX_BYTES = 800_000
    }
}

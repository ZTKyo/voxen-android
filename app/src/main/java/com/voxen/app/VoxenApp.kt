package com.voxen.app

import android.app.Application
import android.util.Log
import com.voxen.app.core.crypto.SecretVault
import com.voxen.app.core.diag.CrashGuard
import com.voxen.app.core.model.AsrProtocol
import com.voxen.app.core.storage.HistoryRepository
import com.voxen.app.core.storage.RetainedAudioStore
import com.voxen.app.core.storage.SettingsRepository
import com.voxen.app.engine.LlmPostProcessor
import com.voxen.app.engine.OnDeviceSenseVoiceEngine
import com.voxen.app.service.InputAccessibilityService
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(context: android.content.Context) {
    val secretVault = SecretVault(context)
    val settingsRepository = SettingsRepository(context, secretVault)
    val audioStore = RetainedAudioStore(context)
    val historyRepository = HistoryRepository(context, audioStore)
    val localSenseVoiceEngine = OnDeviceSenseVoiceEngine(context)
    val llmPostProcessor = LlmPostProcessor()
}

class VoxenApp : Application() {

    lateinit var container: AppContainer
        private set

    private val bgErrorHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e("VoxenApp", "Background startup task failed", throwable)
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + bgErrorHandler)

    override fun onCreate() {
        super.onCreate()
        // 独立 :crash 诊断进程不初始化业务容器，避免递归崩溃
        if (getProcessName().endsWith(":crash")) return

        CrashGuard.install(this)
        instanceOrNull = this
        container = AppContainer(this)
        appScope.launch {
            runCatching { container.historyRepository.refresh() }
                .onFailure { Log.e("VoxenApp", "History refresh failed on startup", it) }

            runCatching {
                // 若用户选用本机离线 SenseVoice 且模型已下载，启动时静默热加载到内存，消除首句冷启动
                val snap = container.settingsRepository.snapshot()
                if (snap.asr.protocol == AsrProtocol.LOCAL_SENSEVOICE_ONNX &&
                    container.localSenseVoiceEngine.isModelReady()
                ) {
                    container.localSenseVoiceEngine.warmUp(snap.asr.language)
                }
            }.onFailure { Log.e("VoxenApp", "SenseVoice warmUp failed on startup", it) }
        }
    }

    companion object {
        @Volatile
        var instanceOrNull: VoxenApp? = null
            private set

        @Volatile
        var inAppTestBoxFocused: Boolean = false
            private set

        fun setInAppTestBoxFocused(focused: Boolean) {
            if (inAppTestBoxFocused == focused) return
            inAppTestBoxFocused = focused
            InputAccessibilityService.notifyInAppTestFocusChanged()
        }
    }
}

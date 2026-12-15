package com.voxen.app

import android.app.Application
import android.content.Context
import com.voxen.app.core.crypto.SecretVault
import com.voxen.app.core.storage.HistoryRepository
import com.voxen.app.core.storage.RetainedAudioStore
import com.voxen.app.core.storage.SettingsRepository
import com.voxen.app.engine.LlmPostProcessor
import com.voxen.app.service.InputAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    val secretVault = SecretVault(context)
    val settingsRepository = SettingsRepository(context, secretVault)
    val audioStore = RetainedAudioStore(context)
    val historyRepository = HistoryRepository(context, audioStore)
    val llmPostProcessor = LlmPostProcessor()
}

class VoxenApp : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instanceOrNull = this
        container = AppContainer(this)
        appScope.launch {
            container.historyRepository.refresh()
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

package com.voxen.app.core.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.voxen.app.core.crypto.SecretVault
import com.voxen.app.core.model.AppSettings
import com.voxen.app.core.model.BuiltInModes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.voxenDataStore: DataStore<Preferences> by preferencesDataStore(name = "voxen_settings")

class SettingsRepository(
    context: Context,
    private val secretVault: SecretVault,
) {
    private val dataStore = context.applicationContext.voxenDataStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val secretsFlow = MutableStateFlow(
        SecretsSnapshot(
            asrKey = secretVault.getSecret(SecretVault.KEY_ASR_API_KEY),
            asrAppId = secretVault.getSecret(SecretVault.KEY_ASR_APP_ID),
            llmKey = secretVault.getSecret(SecretVault.KEY_LLM_API_KEY),
        )
    )

    val settings: StateFlow<AppSettings> = combine(
        dataStore.data.map { prefs ->
            val raw = prefs[KEY_SETTINGS_JSON]
            val parsed = if (raw.isNullOrBlank()) {
                AppSettings()
            } else {
                runCatching { json.decodeFromString<AppSettings>(raw) }.getOrDefault(AppSettings())
            }
            ensureBuiltInModesPresent(parsed)
        },
        secretsFlow,
    ) { base, secrets ->
        base.copy(
            asr = base.asr.copy(apiKey = secrets.asrKey, appId = secrets.asrAppId),
            llm = base.llm.copy(apiKey = secrets.llmKey),
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = AppSettings().let { base ->
            val secrets = secretsFlow.value
            base.copy(
                asr = base.asr.copy(apiKey = secrets.asrKey, appId = secrets.asrAppId),
                llm = base.llm.copy(apiKey = secrets.llmKey),
            )
        },
    )

    /** 零磁盘反序列化开销的快速内存快照（录音热路径直接调用） */
    fun current(): AppSettings = settings.value

    suspend fun snapshot(): AppSettings = withContext(Dispatchers.IO) {
        val raw = dataStore.data.first()[KEY_SETTINGS_JSON]
        val parsed = if (raw.isNullOrBlank()) {
            AppSettings()
        } else {
            runCatching { json.decodeFromString<AppSettings>(raw) }.getOrDefault(AppSettings())
        }
        val merged = ensureBuiltInModesPresent(parsed)
        val secrets = secretsFlow.value
        merged.copy(
            asr = merged.asr.copy(apiKey = secrets.asrKey, appId = secrets.asrAppId),
            llm = merged.llm.copy(apiKey = secrets.llmKey),
        )
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) = withContext(Dispatchers.IO) {
        val current = snapshot()
        val updated = ensureBuiltInModesPresent(transform(current))
        if (updated.asr.apiKey != secretsFlow.value.asrKey) {
            secretVault.putSecret(SecretVault.KEY_ASR_API_KEY, updated.asr.apiKey.trim())
        }
        if (updated.asr.appId != secretsFlow.value.asrAppId) {
            secretVault.putSecret(SecretVault.KEY_ASR_APP_ID, updated.asr.appId.trim())
        }
        if (updated.llm.apiKey != secretsFlow.value.llmKey) {
            secretVault.putSecret(SecretVault.KEY_LLM_API_KEY, updated.llm.apiKey.trim())
        }
        secretsFlow.value = SecretsSnapshot(
            asrKey = updated.asr.apiKey.trim(),
            asrAppId = updated.asr.appId.trim(),
            llmKey = updated.llm.apiKey.trim(),
        )
        val serialized = json.encodeToString(updated)
        dataStore.edit { prefs ->
            prefs[KEY_SETTINGS_JSON] = serialized
        }
    }

    suspend fun updateAsrApiKey(apiKey: String) = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        secretVault.putSecret(SecretVault.KEY_ASR_API_KEY, trimmed)
        secretsFlow.value = secretsFlow.value.copy(asrKey = trimmed)
    }

    suspend fun updateAsrAppId(appId: String) = withContext(Dispatchers.IO) {
        val trimmed = appId.trim()
        secretVault.putSecret(SecretVault.KEY_ASR_APP_ID, trimmed)
        secretsFlow.value = secretsFlow.value.copy(asrAppId = trimmed)
    }

    suspend fun updateLlmApiKey(apiKey: String) = withContext(Dispatchers.IO) {
        val trimmed = apiKey.trim()
        secretVault.putSecret(SecretVault.KEY_LLM_API_KEY, trimmed)
        secretsFlow.value = secretsFlow.value.copy(llmKey = trimmed)
    }

    suspend fun selectMode(modeId: String) {
        update { it.copy(activeModeId = modeId) }
    }

    suspend fun setAssistantEnabled(enabled: Boolean) {
        update { it.copy(assistantEnabled = enabled) }
    }

    private fun ensureBuiltInModesPresent(input: AppSettings): AppSettings {
        val existingIds = input.modes.map { it.id }.toSet()
        val missingBuiltIns = BuiltInModes.defaults().filter { it.id !in existingIds }
        if (missingBuiltIns.isEmpty()) return input
        return input.copy(modes = missingBuiltIns + input.modes)
    }

    private data class SecretsSnapshot(
        val asrKey: String,
        val asrAppId: String,
        val llmKey: String,
    )

    companion object {
        private val KEY_SETTINGS_JSON = stringPreferencesKey("settings_json_v1")
    }
}

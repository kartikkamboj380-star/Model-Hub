package com.modelhub.app.data.storage

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "modelhub_settings")

enum class ContextChoice(val label: String, val tokens: Int?) {
    AUTO("Auto (recommended for this device)", null),
    T512("512 tokens", 512),
    T1024("1024 tokens", 1024),
    T2048("2048 tokens", 2048),
    T4096("4096 tokens", 4096),
}

data class AppSettingsData(
    val systemPrompt: String = "",
    val temperature: Float = 0.7f,
    val topP: Float = 0.95f,
    val topK: Int = 40,
    val maxNewTokens: Int = 256,
    val contextChoice: ContextChoice = ContextChoice.AUTO,
)

/** DataStore-backed user settings (generation parameters, system prompt). */
class AppSettings(private val context: Context) {

    val settings: Flow<AppSettingsData> = context.dataStore.data.map { prefs ->
        AppSettingsData(
            systemPrompt = prefs[KEY_SYSTEM_PROMPT] ?: "",
            temperature = prefs[KEY_TEMPERATURE] ?: 0.7f,
            topP = prefs[KEY_TOP_P] ?: 0.95f,
            topK = prefs[KEY_TOP_K] ?: 40,
            maxNewTokens = prefs[KEY_MAX_NEW_TOKENS] ?: 256,
            contextChoice = runCatching {
                ContextChoice.valueOf(prefs[KEY_CONTEXT_CHOICE] ?: "AUTO")
            }.getOrDefault(ContextChoice.AUTO),
        )
    }

    suspend fun setSystemPrompt(value: String) {
        context.dataStore.edit { it[KEY_SYSTEM_PROMPT] = value }
    }

    suspend fun setTemperature(value: Float) {
        context.dataStore.edit { it[KEY_TEMPERATURE] = value }
    }

    suspend fun setTopP(value: Float) {
        context.dataStore.edit { it[KEY_TOP_P] = value }
    }

    suspend fun setTopK(value: Int) {
        context.dataStore.edit { it[KEY_TOP_K] = value }
    }

    suspend fun setMaxNewTokens(value: Int) {
        context.dataStore.edit { it[KEY_MAX_NEW_TOKENS] = value }
    }

    suspend fun setContextChoice(value: ContextChoice) {
        context.dataStore.edit { it[KEY_CONTEXT_CHOICE] = value.name }
    }

    companion object {
        private val KEY_SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        private val KEY_TEMPERATURE = floatPreferencesKey("temperature")
        private val KEY_TOP_P = floatPreferencesKey("top_p")
        private val KEY_TOP_K = intPreferencesKey("top_k")
        private val KEY_MAX_NEW_TOKENS = intPreferencesKey("max_new_tokens")
        private val KEY_CONTEXT_CHOICE = stringPreferencesKey("context_choice")
    }
}

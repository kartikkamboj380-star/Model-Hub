package com.modelhub.app.data.storage

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "modelhub_settings")

/** Brief section 7.16: theme follows System by default; Material You is opt-in. */
enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark"),
}

/** Answer style presets (brief section 7.16 starting values). */
enum class AnswerStyle(val label: String, val temperature: Float, val topP: Float, val topK: Int) {
    PRECISE("Precise", 0.3f, 0.90f, 40),
    BALANCED("Balanced", 0.7f, 0.95f, 40),
    CREATIVE("Creative", 1.0f, 0.97f, 60),
}

enum class ContextChoice(val label: String, val tokens: Int?) {
    AUTO("Auto (recommended for this device)", null),
    T512("512 tokens", 512),
    T1024("1024 tokens", 1024),
    T2048("2048 tokens", 2048),
    T4096("4096 tokens", 4096),
}

data class AppSettingsData(
    val systemPrompt: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val matchWallpaper: Boolean = false,
    val onboardingDone: Boolean = false,
    val wifiOnlyDownloads: Boolean = true,
    val answerStyle: AnswerStyle = AnswerStyle.BALANCED,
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
            themeMode = runCatching { ThemeMode.valueOf(prefs[KEY_THEME_MODE] ?: "SYSTEM") }.getOrDefault(ThemeMode.SYSTEM),
            matchWallpaper = prefs[KEY_MATCH_WALLPAPER] ?: false,
            onboardingDone = prefs[KEY_ONBOARDING_DONE] ?: false,
            wifiOnlyDownloads = prefs[KEY_WIFI_ONLY] ?: true,
            answerStyle = runCatching { AnswerStyle.valueOf(prefs[KEY_ANSWER_STYLE] ?: "BALANCED") }.getOrDefault(AnswerStyle.BALANCED),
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

    suspend fun setThemeMode(value: ThemeMode) {
        context.dataStore.edit { it[KEY_THEME_MODE] = value.name }
    }

    suspend fun setMatchWallpaper(value: Boolean) {
        context.dataStore.edit { it[KEY_MATCH_WALLPAPER] = value }
    }

    suspend fun setOnboardingDone() {
        context.dataStore.edit { it[KEY_ONBOARDING_DONE] = true }
    }

    suspend fun setWifiOnlyDownloads(value: Boolean) {
        context.dataStore.edit { it[KEY_WIFI_ONLY] = value }
    }

    /** Applies a style preset: temperature/top-p/top-k in one shot. */
    suspend fun setAnswerStyle(value: AnswerStyle) {
        context.dataStore.edit {
            it[KEY_ANSWER_STYLE] = value.name
            it[KEY_TEMPERATURE] = value.temperature
            it[KEY_TOP_P] = value.topP
            it[KEY_TOP_K] = value.topK
        }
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
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_MATCH_WALLPAPER = booleanPreferencesKey("match_wallpaper")
        private val KEY_ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        private val KEY_WIFI_ONLY = booleanPreferencesKey("wifi_only_downloads")
        private val KEY_ANSWER_STYLE = stringPreferencesKey("answer_style")
    }
}

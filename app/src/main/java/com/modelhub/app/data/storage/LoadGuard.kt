package com.modelhub.app.data.storage

import android.content.Context

/**
 * Crash-loop guard (brief §13): records that a model is being loaded. If the
 * process died during the last load attempt (the flag is still set), the app
 * does not auto-load the same file again — it explains and lets the user
 * choose "Try anyway" (brief §18: "The app closed while loading this model").
 */
class LoadGuard(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** True when the previous load attempt for this exact file never completed. */
    fun isSuspect(absolutePath: String): Boolean =
        prefs.getString(KEY_LOADING, null) == absolutePath

    fun markLoading(absolutePath: String) {
        prefs.edit().putString(KEY_LOADING, absolutePath).apply()
    }

    fun markSuccess(absolutePath: String) {
        if (prefs.getString(KEY_LOADING, null) == absolutePath) {
            prefs.edit().remove(KEY_LOADING).apply()
        }
    }

    fun clear() {
        prefs.edit().remove(KEY_LOADING).apply()
    }

    companion object {
        private const val PREFS_NAME = "modelhub_load_guard"
        private const val KEY_LOADING = "loading_path"
    }
}

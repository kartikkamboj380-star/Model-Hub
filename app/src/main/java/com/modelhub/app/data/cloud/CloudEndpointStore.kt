package com.modelhub.app.data.cloud

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the user's optional cloud endpoint (an OpenAI-compatible server the
 * user runs or subscribes to themselves). Both the base URL and the API key
 * are encrypted with an Android Keystore AES-GCM key; nothing is baked into
 * the app, logged, or sent anywhere except to that user-chosen endpoint.
 */
class CloudEndpointStore(context: Context) {

    data class Endpoint(
        val baseUrl: String,
        val apiKey: String?,
        val model: String?,
    )

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun get(): Endpoint? {
        return try {
            val cipherB64 = prefs.getString(KEY_CIPHERTEXT, null) ?: return null
            val ivB64 = prefs.getString(KEY_IV, null) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(GCM_TAG_BITS, Base64.decode(ivB64, Base64.NO_WRAP)),
            )
            val plain = String(cipher.doFinal(Base64.decode(cipherB64, Base64.NO_WRAP)), Charsets.UTF_8)
            val json = JSONObject(plain)
            val baseUrl = json.optString("baseUrl").ifBlank { null } ?: return null
            Endpoint(
                baseUrl = baseUrl,
                apiKey = json.optString("apiKey").ifBlank { null },
                model = json.optString("model").ifBlank { null },
            )
        } catch (e: Exception) {
            // Keystore unavailable/corrupt: treat as not configured.
            null
        }
    }

    fun hasEndpoint(): Boolean = get() != null

    fun save(baseUrl: String, apiKey: String?, model: String?) {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            clear()
            return
        }
        val json = JSONObject()
            .put("baseUrl", trimmed)
            .put("apiKey", apiKey?.trim()?.ifBlank { null } ?: JSONObject.NULL)
            .put("model", model?.trim()?.ifBlank { null } ?: JSONObject.NULL)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(json.toString().toByteArray(Charsets.UTF_8))
        prefs.edit()
            .putString(KEY_CIPHERTEXT, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_CIPHERTEXT).remove(KEY_IV).apply()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(false)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "secure_cloud_endpoint"
        private const val KEY_ALIAS = "modelhub_cloud_endpoint_key"
        private const val KEY_CIPHERTEXT = "ciphertext_b64"
        private const val KEY_IV = "iv_b64"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

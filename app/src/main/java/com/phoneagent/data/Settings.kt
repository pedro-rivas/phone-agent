package com.phoneagent.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.phoneagent.agent.ClaudeAgentModel
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** App settings. The API key is encrypted with an AES-GCM key held in the Android Keystore. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString(KEY_API, null)?.let { runCatching { decrypt(it) }.getOrNull() } ?: ""
        set(value) { prefs.edit().putString(KEY_API, if (value.isBlank()) null else encrypt(value.trim())).apply() }

    var model: String
        get() = prefs.getString("model", null) ?: ClaudeAgentModel.DEFAULT_MODEL
        set(value) { prefs.edit().putString("model", value.trim().ifBlank { ClaudeAgentModel.DEFAULT_MODEL }).apply() }

    var effort: String
        get() = prefs.getString("effort", null) ?: ClaudeAgentModel.DEFAULT_EFFORT
        set(value) { prefs.edit().putString("effort", value).apply() }

    /** On by default: the agent answers Android permission prompts itself (screenshot + tap). */
    var answerSystemPrompts: Boolean
        get() = prefs.getBoolean("answer_system_prompts", true)
        set(value) { prefs.edit().putBoolean("answer_system_prompts", value).apply() }

    /** Off by default: likes, subscribes, comments and replies happen without asking. */
    var askBeforeSocial: Boolean
        get() = prefs.getBoolean("ask_before_social", false)
        set(value) { prefs.edit().putBoolean("ask_before_social", value).apply() }

    /** Language for the mic: "auto" (English or Spanish, detected), or a fixed tag like "es-MX". */
    var voiceLanguage: String
        get() = prefs.getString("voice_language", null) ?: "auto"
        set(value) { prefs.edit().putString("voice_language", value).apply() }

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = c.iv + c.doFinal(plain.toByteArray())
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val raw = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, IV_LEN))
        return String(c.doFinal(raw, IV_LEN, raw.size - IV_LEN))
    }

    companion object {
        private const val KEY_API = "api_key_enc"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "phone_agent_settings"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_LEN = 12
        val EFFORTS = listOf("low", "medium", "high")
    }
}

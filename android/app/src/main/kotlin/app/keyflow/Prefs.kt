package app.keyflow

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import app.keyflow.core.ClaudeClient
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** User settings (plain SharedPreferences) plus the API key, encrypted with a hardware-backed Keystore key. */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.applicationContext.getSharedPreferences("keyflow", Context.MODE_PRIVATE)

    var model: String
        get() = sp.getString("model", ClaudeClient.DEFAULT_MODEL)!!
        set(v) = sp.edit().putString("model", v).apply()
    /** "auto", "professional", "casual", "academic" */
    var defaultStyle: String
        get() = sp.getString("default_style", "auto")!!
        set(v) = sp.edit().putString("default_style", v).apply()
    /** Action that runs when ✦ is tapped: "fix" or "improve". */
    var sparkMode: String
        get() = sp.getString("spark_mode", "fix")!!
        set(v) = sp.edit().putString("spark_mode", v).apply()
    var translateTarget: String
        get() = sp.getString("translate_target", "English")!!
        set(v) = sp.edit().putString("translate_target", v).apply()
    var preferredLanguage: String
        get() = sp.getString("preferred_language", "English")!!
        set(v) = sp.edit().putString("preferred_language", v).apply()
    var dictionary: List<String>
        get() = sp.getStringSet("dictionary", emptySet())!!.sorted()
        set(v) = sp.edit().putStringSet("dictionary", v.toSet()).apply()
    var excludedApps: List<String>
        get() = sp.getStringSet("excluded_apps", DEFAULT_EXCLUDED)!!.sorted()
        set(v) = sp.edit().putStringSet("excluded_apps", v.toSet()).apply()
    var shareAppContext: Boolean
        get() = sp.getBoolean("share_app_context", true)
        set(v) = sp.edit().putBoolean("share_app_context", v).apply()
    var collectStats: Boolean
        get() = sp.getBoolean("collect_stats", true)
        set(v) = sp.edit().putBoolean("collect_stats", v).apply()
    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit().putBoolean("haptics", v).apply()
    var keySound: Boolean
        get() = sp.getBoolean("key_sound", false)
        set(v) = sp.edit().putBoolean("key_sound", v).apply()

    // ---- content-free stats ----
    val replacements get() = sp.getLong("stat_replacements", 0)
    val wordsImproved get() = sp.getLong("stat_words", 0)
    fun runs(mode: String) = sp.getLong("stat_run_$mode", 0)
    fun recordRun(mode: String) { if (collectStats) sp.edit().putLong("stat_run_$mode", runs(mode) + 1).apply() }
    fun recordReplacement(words: Int) {
        if (collectStats) sp.edit().putLong("stat_replacements", replacements + 1).putLong("stat_words", wordsImproved + words).apply()
    }
    fun resetStats() = sp.edit().apply { sp.all.keys.filter { it.startsWith("stat_") }.forEach { remove(it) } }.apply()

    // ---- API key ----
    var apiKey: String?
        get() = sp.getString("api_key_enc", null)?.let { runCatching { crypto.decrypt(it) }.getOrNull() }
        set(v) {
            if (v.isNullOrBlank()) sp.edit().remove("api_key_enc").apply()
            else sp.edit().putString("api_key_enc", crypto.encrypt(v.trim())).apply()
        }

    /** Encrypts the API key. Tests swap in a passthrough because the JVM has no Android Keystore. */
    interface Crypto { fun encrypt(plain: String): String; fun decrypt(stored: String): String }

    private val keystoreCrypto = object : Crypto {
        override fun encrypt(plain: String) = this@Prefs.encrypt(plain)
        override fun decrypt(stored: String) = this@Prefs.decrypt(stored)
    }
    private val crypto: Crypto get() = cryptoOverride ?: keystoreCrypto

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keystoreKey()) }
        val enc = c.doFinal(plain.toByteArray())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val (iv, data) = stored.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, iv)) }
        return String(c.doFinal(data))
    }

    companion object {
        @JvmStatic internal var cryptoOverride: Crypto? = null
        private const val KEY_ALIAS = "keyflow_api_key"
        /** Password managers and banking-style apps are off by default. */
        val DEFAULT_EXCLUDED = setOf(
            "com.x8bit.bitwarden", "com.onepassword.android", "com.agilebits.onepassword",
            "com.lastpass.lpandroid", "com.kunzisoft.keepass.free", "com.google.android.apps.authenticator2",
        )
        val LANGUAGES = listOf(
            "English", "Polish", "Turkish", "German", "French", "Spanish", "Italian", "Portuguese",
            "Dutch", "Swedish", "Ukrainian", "Russian", "Czech", "Greek", "Arabic", "Hebrew",
            "Hindi", "Japanese", "Korean", "Chinese (Simplified)", "Chinese (Traditional)",
        )
    }
}

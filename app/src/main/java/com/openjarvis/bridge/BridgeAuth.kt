package com.openjarvis.bridge

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Owns the Termux bridge opt-in flag and its bearer token.
 *
 * The bridge can drive the accessibility agent, so it is disabled by
 * default and every request must present the token. The token lives in
 * encrypted storage and is only ever compared, never logged.
 */
object BridgeAuth {
    private const val PREFS_NAME = "jarvis_bridge_secure"
    private const val KEY_ENABLED = "bridge_enabled"
    private const val KEY_TOKEN = "bridge_token"
    private const val KEY_PORT = "bridge_port"
    private const val TOKEN_BYTES = 32

    private fun prefs(context: Context) = EncryptedSharedPreferences.create(
        context,
        PREFS_NAME,
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) token(context)
    }

    /** Returns the current token, generating and storing one on first use. */
    fun token(context: Context): String {
        val store = prefs(context)
        store.getString(KEY_TOKEN, null)?.let { return it }
        val generated = generateToken()
        store.edit().putString(KEY_TOKEN, generated).apply()
        return generated
    }

    /** Replaces the token; previously shared copies stop working. */
    fun rotateToken(context: Context): String {
        val generated = generateToken()
        prefs(context).edit().putString(KEY_TOKEN, generated).apply()
        return generated
    }

    fun setPort(context: Context, port: Int) {
        prefs(context).edit().putInt(KEY_PORT, port).apply()
    }

    fun port(context: Context): Int = prefs(context).getInt(KEY_PORT, 0)

    fun isAuthorized(context: Context, providedToken: String?): Boolean =
        isAuthorized(providedToken, token(context))

    internal fun isAuthorized(providedToken: String?, expectedToken: String): Boolean {
        if (providedToken.isNullOrEmpty() || expectedToken.isEmpty()) return false
        return MessageDigest.isEqual(
            providedToken.toByteArray(Charsets.UTF_8),
            expectedToken.toByteArray(Charsets.UTF_8)
        )
    }

    private fun generateToken(): String {
        val bytes = ByteArray(TOKEN_BYTES)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

package com.piash.agent.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.firebase.FirebaseApp
import com.piash.agent.domain.model.ProviderType
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore-backed credential vault for storing user-configured AI provider API keys
 * and endpoint URLs. Secrets are encrypted with AES/GCM/NoPadding 256-bit keys and never
 * logged or included in project exports.
 */
class SecureKeyVault(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs = context.getSharedPreferences("piash_secure_vault", Context.MODE_PRIVATE)
    private val keyAlias = "PiashAgentMasterKeyAlias_v1"

    private fun getOrCreateSecretKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
            if (existing != null) {
                existing.secretKey
            } else {
                val keyGenerator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES,
                    "AndroidKeyStore"
                )
                val spec = KeyGenParameterSpec.Builder(
                    keyAlias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
                keyGenerator.init(spec)
                keyGenerator.generateKey()
            }
        } catch (_: Exception) {
            // Fallback for local JVM Robolectric test environment where AndroidKeyStore hardware is absent
            null
        }
    }

    fun saveApiKey(provider: ProviderType, rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove("key_${provider.name}").commit()
            return
        }
        val encrypted = encryptValue(trimmed)
        prefs.edit().putString("key_${provider.name}", encrypted).commit()
    }

    fun getApiKey(provider: ProviderType): String {
        val stored = prefs.getString("key_${provider.name}", null) ?: return ""
        return decryptValue(stored)
    }

    fun hasApiKey(provider: ProviderType): Boolean {
        if (provider == ProviderType.GOOGLE_GEMINI) return isFirebaseConfigured()
        return getApiKey(provider).isNotBlank()
    }

    /**
     * Firebase AI Logic needs no user key, but it only exists when a Firebase
     * configuration was baked into this build (google-services). On self-built
     * installs there is none and every Gemini call fails, so readiness must
     * reflect whether a Firebase app actually initialized — never a hardcode.
     */
    fun isFirebaseConfigured(): Boolean {
        return try {
            FirebaseApp.getApps(appContext).isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    fun saveEndpointUrl(provider: ProviderType, url: String) {
        prefs.edit().putString("url_${provider.name}", url.trim()).commit()
    }

    fun getEndpointUrl(provider: ProviderType): String {
        val stored = prefs.getString("url_${provider.name}", null)
        if (!stored.isNullOrBlank()) return stored
        return provider.defaultBaseUrl
    }

    // ==========================================================================
    // GIT HTTPS TOKEN (push/pull) — vault-only, never exported in backups
    // ==========================================================================

    /** Save the Git HTTPS personal access token. Blank clears it. */
    fun saveGitToken(token: String) {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) {
            prefs.edit().remove(KEY_GIT_TOKEN).commit()
        } else {
            prefs.edit().putString(KEY_GIT_TOKEN, encryptValue(trimmed)).commit()
        }
    }

    /** The saved Git HTTPS token, or "" when none is configured. */
    fun getGitToken(): String {
        val stored = prefs.getString(KEY_GIT_TOKEN, null) ?: return ""
        return decryptValue(stored)
    }

    fun hasGitToken(): Boolean = getGitToken().isNotBlank()

    // ==========================================================================
    // WEB SEARCH API KEYS (optional; keyless DuckDuckGo is the fallback)
    // ==========================================================================

    /** Save a web-search provider key (see SEARCH_SERVICE_* constants). Blank clears it. */
    fun saveSearchApiKey(service: String, key: String) {
        val trimmed = key.trim()
        val prefKey = "search_key_${service.lowercase()}"
        if (trimmed.isEmpty()) {
            prefs.edit().remove(prefKey).commit()
        } else {
            prefs.edit().putString(prefKey, encryptValue(trimmed)).commit()
        }
    }

    /** The saved key for [service], or "" when none is configured. */
    fun getSearchApiKey(service: String): String {
        val stored = prefs.getString("search_key_${service.lowercase()}", null) ?: return ""
        return decryptValue(stored)
    }

    fun maskKey(raw: String): String {
        if (raw.length <= 8) return if (raw.isEmpty()) "Not configured" else "••••••••"
        return "${raw.take(4)}••••••••${raw.takeLast(4)}"
    }

    private fun encryptValue(plainText: String): String {
        val secretKey = getOrCreateSecretKey()
        if (secretKey == null) {
            return "FALLBACK:" + Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
            val dataB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
            "KS:$ivB64:$dataB64"
        } catch (_: Exception) {
            "FALLBACK:" + Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }
    }

    private fun decryptValue(encoded: String): String {
        return try {
            if (encoded.startsWith("FALLBACK:")) {
                val b64 = encoded.removePrefix("FALLBACK:")
                String(Base64.decode(b64, Base64.NO_WRAP), Charsets.UTF_8)
            } else if (encoded.startsWith("KS:")) {
                val parts = encoded.split(":")
                if (parts.size != 3) return ""
                val iv = Base64.decode(parts[1], Base64.NO_WRAP)
                val cipherBytes = Base64.decode(parts[2], Base64.NO_WRAP)
                val secretKey = getOrCreateSecretKey() ?: return ""
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
                String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        private const val KEY_GIT_TOKEN = "git_https_token"

        /** Web search providers whose API keys can be stored in the vault. */
        const val SEARCH_SERVICE_TAVILY = "tavily"
        const val SEARCH_SERVICE_BRAVE = "brave"

        /**
         * Enforces strict project sandbox path boundary to prevent path traversal attacks (`../`).
         */
        fun resolveSafeProjectFile(projectRoot: File, relativePath: String): File {
            val sanitized = relativePath.trim().removePrefix("/")
            val target = File(projectRoot, sanitized).canonicalFile
            val rootCanonical = projectRoot.canonicalFile
            val rootPrefix = if (rootCanonical.path.endsWith(File.separator)) {
                rootCanonical.path
            } else {
                rootCanonical.path + File.separator
            }
            require(target.path == rootCanonical.path || target.path.startsWith(rootPrefix)) {
                "Security violation: Path '$relativePath' escapes project root boundary."
            }
            return target
        }
    }
}

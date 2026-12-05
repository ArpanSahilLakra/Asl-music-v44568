package com.mochyy.mochymusic.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Secure on-device storage for the user's BYOK AI provider configuration and API key.
 *
 * Encrypts the API key using AES-256-GCM backed by Android Keystore before writing to
 * private SharedPreferences. Never stores plaintext keys on Android devices and never logs keys.
 */
@Singleton
class AiKeyStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cipherBridge = KeystoreAesGcmCipher()

    private val _config = MutableStateFlow(loadConfig())
    val config: StateFlow<AiUserConfig> = _config.asStateFlow()

    fun currentConfig(): AiUserConfig = _config.value

    fun hasConfiguredKey(): Boolean = _config.value.hasKey

    fun saveConfig(
        provider: AiProvider,
        apiKey: String,
        model: String,
        customBaseUrl: String = "",
        useBackendProxy: Boolean = false,
        backendProxyUrl: String = "",
    ) {
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim().ifBlank { provider.defaultModel }
        val cleanBaseUrl = customBaseUrl.trim().trimEnd('/')
        val cleanProxyUrl = backendProxyUrl.trim().trimEnd('/')

        val encryptedKey = if (cleanKey.isNotEmpty()) {
            cipherBridge.encrypt(cleanKey)
        } else {
            ""
        }

        prefs.edit()
            .putString(KEY_PROVIDER, provider.id)
            .putString(KEY_API_KEY_ENC, encryptedKey)
            .putString(KEY_MODEL, cleanModel)
            .putString(KEY_CUSTOM_BASE_URL, cleanBaseUrl)
            .putBoolean(KEY_USE_PROXY, useBackendProxy)
            .putString(KEY_PROXY_URL, cleanProxyUrl)
            .apply()

        _config.value = AiUserConfig(
            provider = provider,
            apiKey = cleanKey,
            model = cleanModel,
            customBaseUrl = cleanBaseUrl,
            useBackendProxy = useBackendProxy,
            backendProxyUrl = cleanProxyUrl,
        )
    }

    fun clearKey() {
        val current = _config.value
        prefs.edit()
            .remove(KEY_API_KEY_ENC)
            .apply()
        _config.value = current.copy(apiKey = "")
    }

    private fun loadConfig(): AiUserConfig {
        val provider = AiProvider.fromId(prefs.getString(KEY_PROVIDER, AiProvider.OPENROUTER.id))
        val encrypted = prefs.getString(KEY_API_KEY_ENC, "").orEmpty()
        val decryptedKey = if (encrypted.isNotBlank()) {
            runCatching { cipherBridge.decrypt(encrypted) }.getOrDefault("")
        } else {
            ""
        }
        val model = prefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: provider.defaultModel
        val customBaseUrl = prefs.getString(KEY_CUSTOM_BASE_URL, "").orEmpty()
        val useProxy = prefs.getBoolean(KEY_USE_PROXY, false)
        val proxyUrl = prefs.getString(KEY_PROXY_URL, "").orEmpty()
        return AiUserConfig(
            provider = provider,
            apiKey = decryptedKey,
            model = model,
            customBaseUrl = customBaseUrl,
            useBackendProxy = useProxy,
            backendProxyUrl = proxyUrl,
        )
    }

    private class KeystoreAesGcmCipher {
        @Volatile
        private var jvmTestKey: SecretKey? = null

        private fun getOrCreateKey(): SecretKey {
            val keystoreResult = runCatching {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
                if (existing != null) {
                    existing
                } else {
                    val keyGenerator = KeyGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_AES,
                        ANDROID_KEYSTORE,
                    )
                    val spec = KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                    keyGenerator.init(spec)
                    keyGenerator.generateKey()
                }
            }
            keystoreResult.getOrNull()?.let { return it }

            // Fallback used solely in local JVM/Robolectric unit tests where AndroidKeyStore is absent.
            return jvmTestKey ?: synchronized(this) {
                jvmTestKey ?: run {
                    val raw = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    SecretKeySpec(raw, "AES").also { jvmTestKey = it }
                }
            }
        }

        fun encrypt(plaintext: String): String {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(1 + iv.size + ciphertext.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(ciphertext, 0, combined, 1 + iv.size, ciphertext.size)
            return Base64.encodeToString(combined, Base64.NO_WRAP)
        }

        fun decrypt(encoded: String): String {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 2) return ""
            val ivLen = combined[0].toInt() and 0xFF
            if (combined.size <= 1 + ivLen) return ""
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ciphertext = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }
    }

    companion object {
        private const val PREFS_NAME = "asl_beats_ai_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "asl_beats_byok_ai_aes_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128

        private const val KEY_PROVIDER = "ai_provider"
        private const val KEY_API_KEY_ENC = "ai_api_key_enc"
        private const val KEY_MODEL = "ai_model"
        private const val KEY_CUSTOM_BASE_URL = "ai_custom_base_url"
        private const val KEY_USE_PROXY = "ai_use_backend_proxy"
        private const val KEY_PROXY_URL = "ai_backend_proxy_url"
    }
}

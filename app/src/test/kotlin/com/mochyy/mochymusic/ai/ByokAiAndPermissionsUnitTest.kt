package com.mochyy.mochymusic.ai

import android.Manifest
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mochyy.mochymusic.permissions.AppPermissionHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ByokAiAndPermissionsUnitTest {

    @Test
    fun aiProviders_coverAllMajorProvidersAndCustomOpenAi() {
        val ids = AiProvider.entries.map { it.id }.toSet()
        assertTrue(ids.contains("gemini"))
        assertTrue(ids.contains("openai"))
        assertTrue(ids.contains("anthropic"))
        assertTrue(ids.contains("groq"))
        assertTrue(ids.contains("openrouter"))
        assertTrue(ids.contains("deepseek"))
        assertTrue(ids.contains("mistral"))
        assertTrue(ids.contains("perplexity"))
        assertTrue(ids.contains("custom_openai"))
        assertTrue(AiProvider.CUSTOM_OPENAI.requiresCustomBaseUrl)
    }

    @Test
    fun aiUserConfig_masksKeySafely() {
        assertEquals("", AiUserConfig(apiKey = "").maskedKey())
        assertEquals("••••••••", AiUserConfig(apiKey = "12345678").maskedKey())
        assertEquals("sk-t••••••••9012", AiUserConfig(apiKey = "sk-test-secret-9012").maskedKey())
    }

    @Test
    fun aiKeyStore_encryptsSavesAndClearsKey() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = AiKeyStore(context)

        store.clearKey()
        assertFalse(store.hasConfiguredKey())

        val sampleKey = "test-byok-key-1234567890"
        store.saveConfig(
            provider = AiProvider.OPENAI,
            apiKey = sampleKey,
            model = "gpt-4o-mini",
            customBaseUrl = "",
            useBackendProxy = false,
            backendProxyUrl = "",
        )

        assertTrue(store.hasConfiguredKey())
        assertEquals(AiProvider.OPENAI, store.currentConfig().provider)
        assertEquals(sampleKey, store.currentConfig().apiKey)
        assertEquals("gpt-4o-mini", store.currentConfig().model)

        // Verify stored preference is NOT plaintext
        val rawPrefs = context.getSharedPreferences("asl_beats_ai_secure_prefs", Context.MODE_PRIVATE)
        val storedCiphertext = rawPrefs.getString("ai_api_key_enc", "").orEmpty()
        assertTrue(storedCiphertext.isNotBlank())
        assertFalse(storedCiphertext.contains(sampleKey))

        store.clearKey()
        assertFalse(store.hasConfiguredKey())
        assertEquals("", store.currentConfig().apiKey)
    }

    @Test
    fun unifiedAiClient_validatesConfigAndMapsHttpErrors() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val client = UnifiedAiClient(AiKeyStore(context))

        // Missing key -> AiKeyMissingException
        var missingKeyThrown = false
        try {
            client.validateConfig(AiUserConfig(provider = AiProvider.GEMINI, apiKey = ""))
        } catch (_: AiKeyMissingException) {
            missingKeyThrown = true
        }
        assertTrue(missingKeyThrown)

        // Custom OpenAI without Base URL -> GeminiAiException
        var customUrlError = false
        try {
            client.validateConfig(
                AiUserConfig(
                    provider = AiProvider.CUSTOM_OPENAI,
                    apiKey = "dummy-key",
                    customBaseUrl = "",
                ),
            )
        } catch (_: GeminiAiException) {
            customUrlError = true
        }
        assertTrue(customUrlError)

        // Non-HTTPS remote URL rejected
        var nonHttpsRejected = false
        try {
            client.validateHttpUrl("http://api.example.com/v1", "Base URL")
        } catch (_: GeminiAiException) {
            nonHttpsRejected = true
        }
        assertTrue(nonHttpsRejected)

        // Clean HTTP error mapping
        val cfg = AiUserConfig(provider = AiProvider.GROQ, apiKey = "dummy-key")
        assertTrue(UnifiedAiClient.mapHttpError(401, cfg).friendlyMessage.contains("Invalid API key"))
        assertTrue(UnifiedAiClient.mapHttpError(429, cfg).friendlyMessage.contains("Rate limit"))
        assertTrue(UnifiedAiClient.mapHttpError(404, cfg).friendlyMessage.contains("not found"))
        assertTrue(UnifiedAiClient.mapHttpError(503, cfg).friendlyMessage.contains("temporarily unavailable"))

        // Code fence stripping
        assertEquals("{\"ok\":true}", UnifiedAiClient.stripCodeFences("```json\n{\"ok\":true}\n```"))

        // ErrorMapper recognizes AiKeyMissingException and 401
        assertEquals(AiErrorMapper.MSG_KEY_REQUIRED, AiErrorMapper.toFriendlyMessage(AiKeyMissingException()))
        assertEquals(AiErrorMapper.MSG_INVALID_KEY, AiErrorMapper.toFriendlyMessage(RuntimeException("HTTP 401 Unauthorized")))
    }

    @Test
    fun appPermissionHelper_tracksDenialsAndFirstDownloadFlag() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val perm = Manifest.permission.RECORD_AUDIO

        AppPermissionHelper.resetDenials(context, perm)
        assertEquals(0, AppPermissionHelper.getDenialCount(context, perm))
        assertEquals(1, AppPermissionHelper.recordDenial(context, perm))
        assertEquals(2, AppPermissionHelper.recordDenial(context, perm))
        AppPermissionHelper.resetDenials(context, perm)
        assertEquals(0, AppPermissionHelper.getDenialCount(context, perm))

        assertEquals(Manifest.permission.READ_MEDIA_AUDIO, AppPermissionHelper.audioLibraryPermission())
        assertFalse(AppPermissionHelper.hasAskedFirstDownloadNotification(context))
        AppPermissionHelper.markFirstDownloadNotificationAsked(context)
        assertTrue(AppPermissionHelper.hasAskedFirstDownloadNotification(context))
    }
}

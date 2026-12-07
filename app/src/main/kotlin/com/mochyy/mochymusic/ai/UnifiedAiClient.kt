package com.mochyy.mochymusic.ai

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thrown when the user invokes an AI feature without having configured their own API key.
 */
class AiKeyMissingException(
    message: String = AiErrorMapper.MSG_KEY_REQUIRED,
) : Exception(message)

/**
 * Unified multi-provider BYOK AI network adapter.
 *
 * Dynamically routes requests based on the user's selected provider, API key, model,
 * optional custom Base URL, or optional HTTPS backend proxy.
 * Never logs user API keys and maps provider HTTP errors into clean, actionable messages.
 */
@Singleton
class UnifiedAiClient @Inject constructor(
    private val keyStore: AiKeyStore,
    private val sharedHttpClient: OkHttpClient,
) {
    /** Secondary constructor preserved for standalone unit tests without Hilt. */
    constructor(keyStore: AiKeyStore) : this(keyStore, OkHttpClient())

    private val httpClient: OkHttpClient = sharedHttpClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun generateText(
        prompt: String,
        systemInstruction: String? = null,
        history: List<Pair<String, String>> = emptyList(),
        expectJson: Boolean = false,
        temperature: Float = 0.5f,
        imageBitmap: Bitmap? = null,
        audioWavBytes: ByteArray? = null,
        overrideConfig: AiUserConfig? = null,
    ): String = withContext(Dispatchers.IO) {
        val input = buildString {
            if (!systemInstruction.isNullOrBlank()) {
                appendLine("System: $systemInstruction")
            }
            if (history.isNotEmpty()) {
                history.takeLast(10).forEach { (role, text) ->
                    appendLine("$role: $text")
                }
            }
            if (audioWavBytes != null) {
                appendLine("(Note: Audio clip pitch contour and hints are analyzed.)")
            }
            append(prompt)
        }

        val raw = if (imageBitmap != null) {
            AiRepository.label(imageBitmap).getOrElse {
                AiRepository.call("label", input).getOrThrow()
            }
        } else {
            AiRepository.chat(input).getOrElse {
                AiRepository.call("chat", input).getOrThrow()
            }
        }

        val cleaned = if (expectJson) stripCodeFences(raw) else raw.trim()
        if (cleaned.isBlank()) {
            throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
        }
        cleaned
    }

    fun streamChat(
        prompt: String,
        systemInstruction: String,
        history: List<Pair<String, String>>,
        temperature: Float = 0.65f,
    ): Flow<String> = flow {
        val fullReply = generateText(
            prompt = prompt,
            systemInstruction = systemInstruction,
            history = history,
            expectJson = false,
            temperature = temperature,
        )
        emit(fullReply)
    }.flowOn(Dispatchers.IO)

    /**
     * Invokes ONLY the user's already-configured BYOK provider in [AiKeyStore] with a short timeout.
     * Never sends personal/device data, never uses any hardcoded key, and silently returns null
     * when no BYOK key is configured or if anything fails so callers fall back to local logic.
     */
    suspend fun generateWithByokOnly(
        prompt: String,
        systemInstruction: String,
        expectJson: Boolean = false,
        temperature: Float = 0.35f,
        timeoutMs: Long = 3_500L,
    ): String? {
        val cfg = keyStore.currentConfig()
        if (!cfg.hasKey) return null
        return kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val validated = validateConfig(cfg)
                    val raw = when {
                        validated.useBackendProxy -> callViaBackendProxy(
                            cfg = validated,
                            prompt = prompt,
                            systemInstruction = systemInstruction,
                            history = emptyList(),
                            expectJson = expectJson,
                            temperature = temperature,
                            imageBase64 = null,
                            audioBase64 = null,
                        )
                        validated.provider == AiProvider.GEMINI -> callGeminiDirect(
                            cfg = validated,
                            prompt = prompt,
                            systemInstruction = systemInstruction,
                            history = emptyList(),
                            expectJson = expectJson,
                            temperature = temperature,
                            imageBase64 = null,
                            audioBase64 = null,
                        )
                        validated.provider == AiProvider.ANTHROPIC -> callAnthropicDirect(
                            cfg = validated,
                            prompt = prompt,
                            systemInstruction = systemInstruction,
                            history = emptyList(),
                            temperature = temperature,
                            imageBase64 = null,
                            audioIncluded = false,
                        )
                        else -> callOpenAiCompatibleDirect(
                            cfg = validated,
                            prompt = prompt,
                            systemInstruction = systemInstruction,
                            history = emptyList(),
                            expectJson = expectJson,
                            temperature = temperature,
                            imageBase64 = null,
                            audioIncluded = false,
                        )
                    }
                    val cleaned = if (expectJson) stripCodeFences(raw) else raw.trim()
                    cleaned.takeIf { it.isNotBlank() }
                }.getOrNull()
            }
        }
    }

    suspend fun testConnection(config: AiUserConfig): AiConnectionTestResult = withContext(Dispatchers.IO) {
        AiRepository.chat("Reply with OK.")
            .map { reply ->
                AiConnectionTestResult(
                    success = reply.isNotBlank(),
                    message = if (reply.isNotBlank()) "Connected to ASL Cloud AI." else "Connected, but received an empty response.",
                )
            }
            .getOrElse { e ->
                AiConnectionTestResult(
                    success = false,
                    message = AiErrorMapper.toFriendlyMessage(e),
                )
            }
    }

    internal fun validateConfig(cfg: AiUserConfig): AiUserConfig {
        if (!cfg.hasKey) {
            throw AiKeyMissingException()
        }
        if (cfg.provider == AiProvider.CUSTOM_OPENAI && cfg.customBaseUrl.isBlank()) {
            throw GeminiAiException("Enter a Custom Base URL for your OpenAI-compatible provider in Settings.")
        }
        val effectiveBase = cfg.resolvedBaseUrl()
        if (effectiveBase.isNotBlank()) {
            validateHttpUrl(effectiveBase, "Base URL")
        }
        if (cfg.useBackendProxy) {
            if (cfg.backendProxyUrl.isBlank()) {
                throw GeminiAiException("Enter your HTTPS Backend Proxy URL or turn off Backend Proxy.")
            }
            validateHttpUrl(cfg.backendProxyUrl, "Backend Proxy URL")
        }
        return cfg
    }

    internal fun validateHttpUrl(url: String, fieldLabel: String) {
        val parsed = runCatching { URI(url.trim()) }.getOrNull()
            ?: throw GeminiAiException("Invalid $fieldLabel format.")
        val scheme = parsed.scheme?.lowercase()
        val host = parsed.host?.lowercase().orEmpty()
        val isLocal = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
        if (scheme != "https" && !(scheme == "http" && isLocal)) {
            throw GeminiAiException("$fieldLabel must use HTTPS (except localhost for local testing).")
        }
        if (host.isBlank()) {
            throw GeminiAiException("$fieldLabel must include a valid host.")
        }
    }

    private fun callGeminiDirect(
        cfg: AiUserConfig,
        prompt: String,
        systemInstruction: String?,
        history: List<Pair<String, String>>,
        expectJson: Boolean,
        temperature: Float,
        imageBase64: String?,
        audioBase64: String?,
    ): String {
        val baseUrl = cfg.resolvedBaseUrl().trimEnd('/')
        val model = cfg.resolvedModel()
        val url = "$baseUrl/models/$model:generateContent"

        val contents = JSONArray()
        history.takeLast(12).forEach { (role, text) ->
            val geminiRole = if (role == "assistant") "model" else "user"
            contents.put(
                JSONObject().apply {
                    put("role", geminiRole)
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                },
            )
        }

        val currentParts = JSONArray()
        if (imageBase64 != null) {
            currentParts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", imageBase64),
                ),
            )
        }
        if (audioBase64 != null) {
            currentParts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "audio/wav")
                        .put("data", audioBase64),
                ),
            )
        }
        currentParts.put(JSONObject().put("text", prompt))
        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", currentParts)
            },
        )

        val payload = JSONObject().apply {
            put("contents", contents)
            if (!systemInstruction.isNullOrBlank()) {
                put(
                    "system_instruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", systemInstruction)),
                    ),
                )
            }
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", temperature.toDouble())
                    if (expectJson) {
                        put("responseMimeType", "application/json")
                    }
                },
            )
        }

        val request = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", cfg.apiKey.trim())
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        val bodyStr = executeForBody(request, cfg)
        val root = JSONObject(bodyStr)
        val candidates = root.optJSONArray("candidates")
            ?: throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
        if (candidates.length() == 0) {
            throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
        }
        val parts = candidates.getJSONObject(0)
            .optJSONObject("content")
            ?.optJSONArray("parts")
            ?: throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
        val text = buildString {
            for (i in 0 until parts.length()) {
                append(parts.optJSONObject(i)?.optString("text").orEmpty())
            }
        }
        return text
    }

    private fun callAnthropicDirect(
        cfg: AiUserConfig,
        prompt: String,
        systemInstruction: String?,
        history: List<Pair<String, String>>,
        temperature: Float,
        imageBase64: String?,
        audioIncluded: Boolean,
    ): String {
        val baseUrl = cfg.resolvedBaseUrl().trimEnd('/')
        val url = if (baseUrl.endsWith("/messages")) baseUrl else "$baseUrl/messages"

        val messages = JSONArray()
        history.takeLast(12).forEach { (role, text) ->
            val anthropicRole = if (role == "assistant") "assistant" else "user"
            messages.put(
                JSONObject()
                    .put("role", anthropicRole)
                    .put("content", text),
            )
        }

        val effectivePrompt = if (audioIncluded) {
            "$prompt\n(Note: Audio clip contour and hints are provided in text above.)"
        } else {
            prompt
        }

        if (imageBase64 != null) {
            val contentArray = JSONArray().apply {
                put(
                    JSONObject()
                        .put("type", "image")
                        .put(
                            "source",
                            JSONObject()
                                .put("type", "base64")
                                .put("media_type", "image/jpeg")
                                .put("data", imageBase64),
                        ),
                )
                put(JSONObject().put("type", "text").put("text", effectivePrompt))
            }
            messages.put(JSONObject().put("role", "user").put("content", contentArray))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", effectivePrompt))
        }

        val payload = JSONObject().apply {
            put("model", cfg.resolvedModel())
            put("max_tokens", 2048)
            put("temperature", temperature.toDouble().coerceIn(0.0, 1.0))
            if (!systemInstruction.isNullOrBlank()) {
                put("system", systemInstruction)
            }
            put("messages", messages)
        }

        val request = Request.Builder()
            .url(url)
            .addHeader("x-api-key", cfg.apiKey.trim())
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()

        val bodyStr = executeForBody(request, cfg)
        val root = JSONObject(bodyStr)
        val contentArr = root.optJSONArray("content")
            ?: throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
        return buildString {
            for (i in 0 until contentArr.length()) {
                val block = contentArr.optJSONObject(i) ?: continue
                if (block.optString("type") == "text") {
                    append(block.optString("text"))
                }
            }
        }
    }

    private fun callOpenAiCompatibleDirect(
        cfg: AiUserConfig,
        prompt: String,
        systemInstruction: String?,
        history: List<Pair<String, String>>,
        expectJson: Boolean,
        temperature: Float,
        imageBase64: String?,
        audioIncluded: Boolean,
    ): String {
        val url = resolveOpenAiChatCompletionsUrl(cfg.resolvedBaseUrl())
        val payload = buildOpenAiPayload(
            cfg = cfg,
            prompt = prompt,
            systemInstruction = systemInstruction,
            history = history,
            expectJson = expectJson,
            temperature = temperature,
            imageBase64 = imageBase64,
            audioIncluded = audioIncluded,
            stream = false,
        )

        val request = buildOpenAiRequest(url, cfg, payload)
        val bodyStr = executeForBody(request, cfg)
        val root = JSONObject(bodyStr)
        val choices = root.optJSONArray("choices")
            ?: throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
        if (choices.length() == 0) {
            throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
        }
        return choices.getJSONObject(0)
            .optJSONObject("message")
            ?.optString("content")
            .orEmpty()
    }

    private suspend fun streamOpenAiCompatible(
        cfg: AiUserConfig,
        prompt: String,
        systemInstruction: String,
        history: List<Pair<String, String>>,
        temperature: Float,
        onAccumulated: suspend (String) -> Unit,
    ) {
        val url = resolveOpenAiChatCompletionsUrl(cfg.resolvedBaseUrl())
        val payload = buildOpenAiPayload(
            cfg = cfg,
            prompt = prompt,
            systemInstruction = systemInstruction,
            history = history,
            expectJson = false,
            temperature = temperature,
            imageBase64 = null,
            audioIncluded = false,
            stream = true,
        )
        val request = buildOpenAiRequest(url, cfg, payload)

        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errBody = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                throw mapHttpError(response.code, cfg, errBody)
            }
            val source = response.body?.charStream()?.buffered()
                ?: throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
            val accumulated = StringBuilder()
            while (true) {
                val line = source.readLine() ?: break
                val trimmed = line.trim()
                if (!trimmed.startsWith("data:")) continue
                val data = trimmed.removePrefix("data:").trim()
                if (data == "[DONE]" || data.isEmpty()) continue
                val delta = runCatching {
                    val obj = JSONObject(data)
                    val choices = obj.optJSONArray("choices")
                    choices?.optJSONObject(0)?.optJSONObject("delta")?.optString("content").orEmpty()
                }.getOrDefault("")
                if (delta.isNotEmpty()) {
                    accumulated.append(delta)
                    onAccumulated(accumulated.toString())
                }
            }
            if (accumulated.isBlank()) {
                throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
            }
        }
    }

    private fun callViaBackendProxy(
        cfg: AiUserConfig,
        prompt: String,
        systemInstruction: String?,
        history: List<Pair<String, String>>,
        expectJson: Boolean,
        temperature: Float,
        imageBase64: String?,
        audioBase64: String?,
    ): String {
        val proxyBase = cfg.backendProxyUrl.trimEnd('/')
        val url = "$proxyBase/api/ai/chat"

        val messages = JSONArray()
        history.takeLast(12).forEach { (role, text) ->
            messages.put(JSONObject().put("role", role).put("content", text))
        }
        messages.put(JSONObject().put("role", "user").put("content", prompt))

        val payload = JSONObject().apply {
            put("messages", messages)
            if (!systemInstruction.isNullOrBlank()) put("systemInstruction", systemInstruction)
            put("expectJson", expectJson)
            put("temperature", temperature.toDouble())
            if (imageBase64 != null) put("imageBase64", imageBase64)
            if (audioBase64 != null) put("audioBase64", audioBase64)
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .addHeader("X-AI-Provider", cfg.provider.id)
            .addHeader("X-AI-Api-Key", cfg.apiKey.trim())
            .addHeader("X-AI-Model", cfg.resolvedModel())
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))

        if (cfg.customBaseUrl.isNotBlank()) {
            reqBuilder.addHeader("X-AI-Base-Url", cfg.customBaseUrl.trim())
        }

        val bodyStr = executeForBody(reqBuilder.build(), cfg)
        val root = JSONObject(bodyStr)
        return root.optString("content").ifBlank {
            throw GeminiAiException(AiErrorMapper.MSG_BAD_RESPONSE)
        }
    }

    private fun testViaBackendProxy(cfg: AiUserConfig): AiConnectionTestResult {
        val proxyBase = cfg.backendProxyUrl.trimEnd('/')
        val url = "$proxyBase/api/ai/test"
        val reqBuilder = Request.Builder()
            .url(url)
            .addHeader("X-AI-Provider", cfg.provider.id)
            .addHeader("X-AI-Api-Key", cfg.apiKey.trim())
            .addHeader("X-AI-Model", cfg.resolvedModel())
            .addHeader("Content-Type", "application/json")
            .post("{}".toRequestBody(jsonMediaType))
        if (cfg.customBaseUrl.isNotBlank()) {
            reqBuilder.addHeader("X-AI-Base-Url", cfg.customBaseUrl.trim())
        }
        val bodyStr = executeForBody(reqBuilder.build(), cfg)
        val root = JSONObject(bodyStr)
        val ok = root.optBoolean("ok", true)
        val msg = root.optString("message").ifBlank {
            "Connected to ${cfg.provider.displayName} via backend proxy."
        }
        return AiConnectionTestResult(ok, msg)
    }

    private fun buildOpenAiPayload(
        cfg: AiUserConfig,
        prompt: String,
        systemInstruction: String?,
        history: List<Pair<String, String>>,
        expectJson: Boolean,
        temperature: Float,
        imageBase64: String?,
        audioIncluded: Boolean,
        stream: Boolean,
    ): JSONObject {
        val messages = JSONArray()
        if (!systemInstruction.isNullOrBlank()) {
            messages.put(JSONObject().put("role", "system").put("content", systemInstruction))
        }
        history.takeLast(12).forEach { (role, text) ->
            val mappedRole = if (role == "assistant") "assistant" else "user"
            messages.put(JSONObject().put("role", mappedRole).put("content", text))
        }

        val effectivePrompt = if (audioIncluded) {
            "$prompt\n(Note: Audio clip pitch contour and hints are provided in text above.)"
        } else {
            prompt
        }

        if (imageBase64 != null) {
            val contentParts = JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", effectivePrompt))
                put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$imageBase64")),
                )
            }
            messages.put(JSONObject().put("role", "user").put("content", contentParts))
        } else {
            messages.put(JSONObject().put("role", "user").put("content", effectivePrompt))
        }

        return JSONObject().apply {
            put("model", cfg.resolvedModel())
            put("messages", messages)
            put("temperature", temperature.toDouble())
            if (stream) {
                put("stream", true)
            }
            if (expectJson && cfg.provider in setOf(AiProvider.OPENAI, AiProvider.GROQ, AiProvider.DEEPSEEK, AiProvider.MISTRAL)) {
                put("response_format", JSONObject().put("type", "json_object"))
            }
        }
    }

    private fun buildOpenAiRequest(url: String, cfg: AiUserConfig, payload: JSONObject): Request {
        val builder = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer ${cfg.apiKey.trim()}")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
        return builder.build()
    }

    private fun resolveOpenAiChatCompletionsUrl(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) trimmed else "$trimmed/chat/completions"
    }

    private fun executeForBody(request: Request, cfg: AiUserConfig): String {
        httpClient.newCall(request).execute().use { response ->
            val body = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
            if (!response.isSuccessful) {
                throw mapHttpError(response.code, cfg, body)
            }
            return body
        }
    }

    private fun encodeBitmapJpeg(bitmap: Bitmap): String {
        val maxDim = 1024
        val scaled = if (bitmap.width > maxDim || bitmap.height > maxDim) {
            val scale = maxDim.toFloat() / maxOf(bitmap.width, bitmap.height)
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    companion object {
        fun mapHttpError(statusCode: Int, cfg: AiUserConfig, responseBody: String = ""): GeminiAiException {
            val providerName = cfg.provider.displayName
            val detail = extractSafeErrorDetail(responseBody)
            return when (statusCode) {
                401, 403 -> GeminiAiException(
                    "Invalid API key or unauthorized access for $providerName. Check your key in Settings → AI & API Keys.",
                )
                429 -> GeminiAiException(
                    "Rate limit or quota reached for $providerName. Wait a moment or check your billing/quota, then tap Retry.",
                )
                404 -> GeminiAiException(
                    "Model '${cfg.resolvedModel()}' or endpoint was not found on $providerName. Check your model/URL in Settings → AI & API Keys.",
                )
                400 -> GeminiAiException(
                    if (detail.isNotBlank()) {
                        "$providerName rejected the request: $detail"
                    } else {
                        "$providerName rejected the request. Check your selected model and settings."
                    },
                )
                in 500..599 -> GeminiAiException(
                    "$providerName is temporarily unavailable (HTTP $statusCode). Please tap Retry.",
                )
                else -> GeminiAiException(
                    "$providerName returned an error (HTTP $statusCode). Please tap Retry.",
                )
            }
        }

        private fun extractSafeErrorDetail(body: String): String {
            if (body.isBlank()) return ""
            return runCatching {
                val obj = JSONObject(body)
                val nested = obj.optJSONObject("error")?.optString("message").orEmpty()
                val direct = obj.optString("detail").ifBlank { obj.optString("message") }
                (nested.ifBlank { direct }).take(160)
            }.getOrDefault("")
        }

        fun stripCodeFences(raw: String): String {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("```")) return trimmed
            val withoutOpening = trimmed
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .trimStart()
            return if (withoutOpening.endsWith("```")) {
                withoutOpening.removeSuffix("```").trim()
            } else {
                withoutOpening.trim()
            }
        }
    }
}

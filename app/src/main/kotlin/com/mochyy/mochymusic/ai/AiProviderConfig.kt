package com.mochyy.mochymusic.ai

/**
 * Supported BYOK AI providers in ASL Beats.
 * Users configure their own API key in Settings -> AI & API Keys; the app ships with zero shared AI keys.
 */
enum class AiProvider(
    val id: String,
    val displayName: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val defaultBaseUrl: String,
    val requiresCustomBaseUrl: Boolean = false,
    val keyHint: String,
) {
    GEMINI(
        id = "gemini",
        displayName = "Google Gemini",
        defaultModel = "gemini-2.5-flash",
        suggestedModels = listOf("gemini-2.5-flash", "gemini-2.5-pro", "gemini-2.0-flash"),
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta",
        keyHint = "AIza...",
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI",
        defaultModel = "gpt-4o-mini",
        suggestedModels = listOf("gpt-4o-mini", "gpt-4o", "gpt-4.1-mini"),
        defaultBaseUrl = "https://api.openai.com/v1",
        keyHint = "sk-...",
    ),
    ANTHROPIC(
        id = "anthropic",
        displayName = "Anthropic Claude",
        defaultModel = "claude-3-5-haiku-latest",
        suggestedModels = listOf("claude-3-5-haiku-latest", "claude-3-5-sonnet-latest", "claude-3-7-sonnet-latest"),
        defaultBaseUrl = "https://api.anthropic.com/v1",
        keyHint = "sk-ant-...",
    ),
    GROQ(
        id = "groq",
        displayName = "Groq",
        defaultModel = "llama-3.3-70b-versatile",
        suggestedModels = listOf("llama-3.3-70b-versatile", "llama-3.1-8b-instant", "mixtral-8x7b-32768"),
        defaultBaseUrl = "https://api.groq.com/openai/v1",
        keyHint = "gsk_...",
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        defaultModel = "google/gemini-2.0-flash-001",
        suggestedModels = listOf("google/gemini-2.0-flash-001", "openai/gpt-4o-mini", "anthropic/claude-3.5-haiku"),
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        keyHint = "sk-or-...",
    ),
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        defaultModel = "deepseek-chat",
        suggestedModels = listOf("deepseek-chat", "deepseek-reasoner"),
        defaultBaseUrl = "https://api.deepseek.com/v1",
        keyHint = "sk-...",
    ),
    MISTRAL(
        id = "mistral",
        displayName = "Mistral",
        defaultModel = "mistral-small-latest",
        suggestedModels = listOf("mistral-small-latest", "mistral-large-latest", "open-mistral-nemo"),
        defaultBaseUrl = "https://api.mistral.ai/v1",
        keyHint = "Mistral API key",
    ),
    PERPLEXITY(
        id = "perplexity",
        displayName = "Perplexity",
        defaultModel = "sonar",
        suggestedModels = listOf("sonar", "sonar-pro", "sonar-reasoning"),
        defaultBaseUrl = "https://api.perplexity.ai",
        keyHint = "pplx-...",
    ),
    CUSTOM_OPENAI(
        id = "custom_openai",
        displayName = "Custom OpenAI-Compatible",
        defaultModel = "gpt-4o-mini",
        suggestedModels = listOf("gpt-4o-mini", "llama-3.3-70b", "qwen-2.5-72b"),
        defaultBaseUrl = "",
        requiresCustomBaseUrl = true,
        keyHint = "API key for your endpoint",
    );

    companion object {
        fun fromId(id: String?): AiProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) || it.name.equals(id, ignoreCase = true) }
                ?: GEMINI
    }
}

data class AiUserConfig(
    val provider: AiProvider = AiProvider.GEMINI,
    val apiKey: String = "",
    val model: String = AiProvider.GEMINI.defaultModel,
    val customBaseUrl: String = "",
    val useBackendProxy: Boolean = false,
    val backendProxyUrl: String = "",
) {
    val hasKey: Boolean get() = apiKey.isNotBlank()

    fun resolvedModel(): String = model.trim().ifBlank { provider.defaultModel }

    fun resolvedBaseUrl(): String {
        val trimmed = customBaseUrl.trim().trimEnd('/')
        return if (trimmed.isNotBlank()) trimmed else provider.defaultBaseUrl
    }

    /** Safe masked representation for UI display (never exposes full key). */
    fun maskedKey(): String {
        val trimmed = apiKey.trim()
        return when {
            trimmed.isEmpty() -> ""
            trimmed.length <= 8 -> "••••••••"
            else -> "${trimmed.take(4)}••••••••${trimmed.takeLast(4)}"
        }
    }
}

data class AiConnectionTestResult(
    val success: Boolean,
    val message: String,
)

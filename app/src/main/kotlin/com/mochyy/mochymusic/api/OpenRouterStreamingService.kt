// OpenRouterStreamingService.kt

package com.mochyy.mochymusic.api

import com.mochyy.mochymusic.ai.AiErrorMapper
import com.mochyy.mochymusic.ai.AiRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

object OpenRouterStreamingService {

    fun streamTranslation(
        text: String,
        targetLanguage: String,
        apiKey: String = "",
        baseUrl: String = "",
        model: String = "",
        mode: String
    ): Flow<StreamChunk> = flow {
        if (text.isBlank()) {
            emit(StreamChunk.Error("Input text is empty"))
            return@flow
        }

        val lines = text.lines()
        val lineCount = lines.size

        Timber.d("Starting proxied lyrics translation for $lineCount lines")

        try {
            val systemPrompt = """You are a precise lyrics translation assistant. Your output must ALWAYS be a valid JSON array of strings.

CRITICAL RULES:
1. Output ONLY a JSON array: ["line1", "line2", "line3"]
2. NO explanations, NO questions, NO additional text
3. Each input line maps to exactly one output line
4. Preserve empty lines as empty strings ""
5. Return EXACTLY $lineCount items in the array
6. If uncertain, provide best approximation but maintain line count"""

            val userPrompt = when (mode) {
                "Transcribed" -> """Transcribe/transliterate the following $lineCount lines phonetically into $targetLanguage script.

CRITICAL REQUIREMENTS:
- Convert the SOUND/PRONUNCIATION of the original text into $targetLanguage script
- DO NOT translate the meaning - only represent how the original words SOUND
- Use the native script of $targetLanguage
- Preserve the original pronunciation as closely as possible
- Keep punctuation and formatting

Input ($lineCount lines):
$text

Output MUST be a JSON array with EXACTLY $lineCount strings."""

                else -> """Translate the following $lineCount lines to $targetLanguage.

IMPORTANT:
- Provide natural, accurate translation
- Maintain poetic flow and meaning
- Keep punctuation appropriate for target language
- Preserve line-by-line structure exactly

Input ($lineCount lines):
$text

Output MUST be a JSON array with EXACTLY $lineCount strings."""
            }

            val input = "$systemPrompt\n\n$userPrompt"
            val fullContent = com.mochyy.mochymusic.ai.AiRepository.call("translation", input).getOrThrow()
            emit(StreamChunk.Content(fullContent))

            val result = parseTranslationContent(fullContent, lineCount)
            result.onSuccess { translatedLines ->
                emit(StreamChunk.Complete(translatedLines))
            }.onFailure { error ->
                Timber.e(error, "Failed to parse translation")
                emit(StreamChunk.Error("Could not read translated lyrics. Please try again."))
            }
        } catch (e: Exception) {
            Timber.e(e, "Proxied translation error")
            emit(StreamChunk.Error(AiErrorMapper.toFriendlyMessage(e)))
        }
    }.flowOn(Dispatchers.IO)

    private fun parseTranslationContent(content: String, expectedLineCount: Int): Result<List<String>> {
        var translatedLines: List<String>? = null

        try {
            val jsonArray = JSONArray(content.trim())
            translatedLines = (0 until jsonArray.length()).map { jsonArray.optString(it) }
        } catch (e: Exception) {
            val cleanedContent = content.replace("```json", "").replace("```", "").trim()

            try {
                val jsonArray = JSONArray(cleanedContent)
                translatedLines = (0 until jsonArray.length()).map { jsonArray.optString(it) }
            } catch (e2: Exception) {
                val startIdx = cleanedContent.indexOf('[')
                val endIdx = cleanedContent.lastIndexOf(']')

                if (startIdx != -1 && endIdx != -1 && endIdx > startIdx) {
                    val jsonString = cleanedContent.substring(startIdx, endIdx + 1)
                    try {
                        val jsonArray = JSONArray(jsonString)
                        translatedLines = (0 until jsonArray.length()).map { jsonArray.optString(it) }
                    } catch (e3: Exception) {
                        translatedLines = cleanedContent.lines()
                            .filter { it.trim().isNotEmpty() }
                            .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
                    }
                }
            }
        }

        if (translatedLines == null) {
            return Result.failure(Exception("Failed to parse translation"))
        }

        return when {
            translatedLines.size == expectedLineCount -> Result.success(translatedLines)
            translatedLines.size > expectedLineCount -> Result.success(translatedLines.take(expectedLineCount))
            else -> {
                val paddedLines = translatedLines.toMutableList()
                while (paddedLines.size < expectedLineCount) {
                    paddedLines.add("")
                }
                Result.success(paddedLines)
            }
        }
    }

    sealed class StreamChunk {
        data class Content(val text: String) : StreamChunk()
        data class Complete(val translatedLines: List<String>) : StreamChunk()
        data class Error(val message: String) : StreamChunk()
    }
}

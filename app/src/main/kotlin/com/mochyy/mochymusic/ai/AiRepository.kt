package com.mochyy.mochymusic.ai

import android.graphics.Bitmap
import android.util.Base64
import com.mochyy.mochymusic.remote.SupabaseConfig
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.functions.Functions
import io.github.jan.supabase.functions.functions
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream

/**
 * Supabase-backed AI Repository using supabase-kt (Auth + Functions).
 *
 * Calls the Supabase Edge Function `openrouter-proxy` with `{ feature, input, imageBase64 }`.
 * Authenticates anonymously via `supabase.auth.signInAnonymously()`.
 */
object AiRepository {

    private val supabase by lazy {
        createSupabaseClient(
            supabaseUrl = SupabaseConfig.SUPABASE_URL,
            supabaseKey = SupabaseConfig.SUPABASE_PUBLISHABLE_KEY,
        ) {
            install(Auth)
            install(Functions)
        }
    }

    suspend fun ensureSignedIn() {
        if (supabase.auth.currentSessionOrNull() == null) {
            supabase.auth.signInAnonymously()
        }
    }

    suspend fun call(
        feature: String,
        input: String,
        imageBase64: String? = null,
    ): Result<String> = runCatching {
        ensureSignedIn()
        val response = supabase.functions.invoke(
            function = "openrouter-proxy",
            body = buildJsonObject {
                put("feature", feature)
                put("input", input)
                if (imageBase64 != null) put("imageBase64", imageBase64)
            },
        )
        val bodyText = response.bodyAsText()
        val jsonElement = Json.parseToJsonElement(bodyText)
        if (jsonElement is JsonObject) {
            jsonElement["text"]?.jsonPrimitive?.contentOrNull
                ?: jsonElement["choices"]?.jsonArray?.getOrNull(0)?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
                ?: jsonElement["content"]?.jsonPrimitive?.contentOrNull
                ?: bodyText
        } else {
            bodyText
        }
    }

    suspend fun chat(message: String): Result<String> = call("chat", message)

    suspend fun label(frame: Bitmap): Result<String> {
        val scaled = Bitmap.createScaledBitmap(
            frame, 512, (512f * frame.height / frame.width).toInt().coerceAtLeast(1), true,
        )
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return call("label", "Label this frame.", b64)
    }
}

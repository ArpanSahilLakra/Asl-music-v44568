package com.mochyy.mochymusic.remote

import android.content.Context
import android.os.Build
import com.mochyy.mochymusic.BuildConfig
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Uncaught exception handler that persists ONLY exception class names and stack frames
 * (max [MAX_CRASH_LENGTH] characters) to a private file, then delegates to the previous handler.
 *
 * NEVER writes exception messages, URLs, search queries, API keys, or user identifiers.
 */
object SanitizedCrashReporter {
    private const val CRASH_FILE_NAME = "pending_remote_crash.txt"
    const val MAX_CRASH_LENGTH = 4000
    private const val MAX_CAUSE_DEPTH = 6

    private val installed = AtomicBoolean(false)

    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sanitized = formatSanitizedStackTrace(throwable)
                if (sanitized.isNotBlank()) {
                    crashFile(appContext).writeText(sanitized, Charsets.UTF_8)
                }
            } catch (_: Throwable) {
                // Never interfere with crash propagation.
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    fun readPendingCrash(context: Context): String? {
        return runCatching {
            val file = crashFile(context)
            if (!file.exists()) return null
            val content = file.readText(Charsets.UTF_8).trim()
            if (content.isEmpty()) {
                file.delete()
                null
            } else {
                content.take(MAX_CRASH_LENGTH)
            }
        }.getOrNull()
    }

    fun deletePendingCrash(context: Context) {
        runCatching {
            val file = crashFile(context)
            if (file.exists()) file.delete()
        }
    }

    /**
     * Produces a strict stack trace containing ONLY class names and stack frames
     * (`ClassName.methodName(FileName:lineNumber)`), omitting all throwable messages
     * so no URLs, search text, or API keys can leak.
     */
    internal fun formatSanitizedStackTrace(throwable: Throwable): String {
        val sb = StringBuilder(1024)
        val header = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | App ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n"
        if (!appendWithinLimit(sb, header)) {
            return sb.toString().take(MAX_CRASH_LENGTH)
        }
        val visited = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        var current: Throwable? = throwable
        var depth = 0

        while (current != null && depth < MAX_CAUSE_DEPTH && visited.add(current)) {
            if (depth > 0) {
                if (!appendWithinLimit(sb, "\nCaused by: ")) break
            }
            val className = current.javaClass.name
            if (!appendWithinLimit(sb, className)) break

            for (frame in current.stackTrace) {
                val filePart = when {
                    frame.isNativeMethod -> "Native Method"
                    frame.fileName != null && frame.lineNumber >= 0 -> "${frame.fileName}:${frame.lineNumber}"
                    frame.fileName != null -> frame.fileName
                    else -> "Unknown Source"
                }
                val line = "\n  at ${frame.className}.${frame.methodName}($filePart)"
                if (!appendWithinLimit(sb, line)) {
                    return sb.toString().take(MAX_CRASH_LENGTH)
                }
            }

            current = current.cause
            depth++
        }

        return sb.toString().take(MAX_CRASH_LENGTH)
    }

    private fun appendWithinLimit(sb: StringBuilder, text: String): Boolean {
        if (sb.length + text.length > MAX_CRASH_LENGTH) {
            val remaining = MAX_CRASH_LENGTH - sb.length
            if (remaining > 0) {
                sb.append(text, 0, remaining)
            }
            return false
        }
        sb.append(text)
        return true
    }

    private fun crashFile(context: Context): File =
        File(context.applicationContext.filesDir, CRASH_FILE_NAME)
}

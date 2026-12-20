package com.mochyy.mochymusic.api.ytmusic

import android.content.Context
import android.os.Build
import com.mochyy.mochymusic.constants.DefaultFastApiBackendUrl
import com.mochyy.mochymusic.constants.FastApiBackendUrlKey
import com.mochyy.mochymusic.di.NetworkModule
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.get
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

sealed interface DiscoveryResult<out T> {
    data class Success<T>(val data: T) : DiscoveryResult<T>
    data class Error(
        val httpCode: Int?,
        val message: String,
        val isRateLimit: Boolean = false,
        val isNotFound: Boolean = false,
        val isNetworkError: Boolean = false,
    ) : DiscoveryResult<Nothing>
}

const val FAST_API_SEARCH_DEADLINE_MS = 1_500L

/**
 * Races an optional FastAPI backend query against the InnerTube fallback without blocking on a
 * slow/unreachable backend. When [backendAvailable] is false, skips FastAPI immediately and runs
 * only [fetchFallback]. When [backendAvailable] is true, runs both in parallel and prefers FastAPI
 * if it returns a non-null result within [deadlineMs]; otherwise cancels FastAPI and awaits the
 * already-running fallback.
 */
internal suspend fun <B, F> raceBackendWithFallback(
    backendAvailable: Boolean,
    deadlineMs: Long = FAST_API_SEARCH_DEADLINE_MS,
    fetchBackend: suspend () -> B?,
    fetchFallback: suspend () -> F,
): Pair<B?, F?> = supervisorScope {
    if (!backendAvailable) {
        return@supervisorScope null to fetchFallback()
    }

    val fallbackDeferred = async { fetchFallback() }
    val backendDeferred = async {
        try {
            fetchBackend()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    val backendResult = try {
        withTimeoutOrNull(deadlineMs) {
            backendDeferred.await()
        }
    } catch (ce: CancellationException) {
        backendDeferred.cancel()
        fallbackDeferred.cancel()
        throw ce
    }

    if (backendResult != null) {
        fallbackDeferred.cancel()
        backendResult to null
    } else {
        backendDeferred.cancel()
        null to fallbackDeferred.await()
    }
}

@Singleton
class YtMusicBackendClient @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sharedHttpClient: OkHttpClient,
) {
    init {
        instance = this
    }

    internal val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val httpClient: OkHttpClient by lazy {
        sharedHttpClient.newBuilder()
            .connectTimeout(DEFAULT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(DEFAULT_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(DEFAULT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    /** Normalized baseUrl -> epoch ms when the circuit breaker cooldown expires. */
    private val circuitOpenUntilMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var overrideBaseUrl: String? = null

    @Volatile
    internal var isEmulatorOverrideForTesting: Boolean? = null

    @Volatile
    internal var clockMsForTesting: (() -> Long)? = null

    companion object {
        @Volatile
        var instance: YtMusicBackendClient? = null

        internal const val CIRCUIT_OPEN_COOLDOWN_MS = 10L * 60L * 1000L
        internal const val DEFAULT_CONNECT_TIMEOUT_MS = 1_500L
        internal const val DEFAULT_READ_TIMEOUT_MS = 2_500L
        internal const val DEFAULT_CALL_TIMEOUT_MS = 2_500L

        internal fun isLoopbackOrEmulatorHost(host: String): Boolean {
            val normalized = host.trim().lowercase(Locale.ROOT).trim('[', ']')
            return normalized == "10.0.2.2" ||
                normalized == "localhost" ||
                normalized == "127.0.0.1" ||
                normalized == "::1" ||
                normalized == "0.0.0.0"
        }

        internal fun detectEmulator(): Boolean {
            val fingerprint = Build.FINGERPRINT.orEmpty().lowercase(Locale.ROOT)
            val model = Build.MODEL.orEmpty().lowercase(Locale.ROOT)
            val manufacturer = Build.MANUFACTURER.orEmpty().lowercase(Locale.ROOT)
            val brand = Build.BRAND.orEmpty().lowercase(Locale.ROOT)
            val device = Build.DEVICE.orEmpty().lowercase(Locale.ROOT)
            val product = Build.PRODUCT.orEmpty().lowercase(Locale.ROOT)
            val hardware = Build.HARDWARE.orEmpty().lowercase(Locale.ROOT)

            return fingerprint.startsWith("generic") ||
                fingerprint.startsWith("unknown") ||
                fingerprint.contains("emulator") ||
                model.contains("google_sdk") ||
                model.contains("emulator") ||
                model.contains("android sdk built for x86") ||
                manufacturer.contains("genymotion") ||
                (brand.startsWith("generic") && device.startsWith("generic")) ||
                product == "google_sdk" ||
                product.contains("sdk_gphone") ||
                product.contains("emulator") ||
                hardware.contains("goldfish") ||
                hardware.contains("ranchu")
        }
    }

    private fun nowMs(): Long = clockMsForTesting?.invoke() ?: System.currentTimeMillis()

    private fun isEmulator(): Boolean = isEmulatorOverrideForTesting ?: detectEmulator()

    fun setOverrideBaseUrlForTesting(url: String?) {
        overrideBaseUrl = url
    }

    fun resetCircuitBreaker() {
        circuitOpenUntilMs.clear()
    }

    fun currentBaseUrl(): String {
        overrideBaseUrl?.takeIf { it.isNotBlank() }?.let { return it.trimEnd('/') }
        val stored = runCatching {
            context.dataStore.get(FastApiBackendUrlKey, DefaultFastApiBackendUrl)
        }.getOrDefault(DefaultFastApiBackendUrl)
        return stored.trim().ifBlank { DefaultFastApiBackendUrl }.trimEnd('/')
    }

    internal fun isCircuitOpen(normalizedBaseUrl: String): Boolean {
        val openUntil = circuitOpenUntilMs[normalizedBaseUrl] ?: return false
        if (nowMs() < openUntil) {
            return true
        }
        // Cooldown expired: allow a half-open probe
        circuitOpenUntilMs.remove(normalizedBaseUrl, openUntil)
        return false
    }

    private fun recordNetworkFailure(normalizedBaseUrl: String) {
        circuitOpenUntilMs[normalizedBaseUrl] = nowMs() + CIRCUIT_OPEN_COOLDOWN_MS
    }

    private fun recordReachable(normalizedBaseUrl: String) {
        circuitOpenUntilMs.remove(normalizedBaseUrl)
    }

    /**
     * Returns true only when a valid backend URL is configured, it is not an unreachable
     * emulator/loopback address on a physical device, and its circuit breaker is not currently open.
     */
    fun isBackendAvailable(baseUrl: String = currentBaseUrl()): Boolean {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return false
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        if (isLoopbackOrEmulatorHost(parsed.host) && !isEmulator()) {
            return false
        }
        if (isCircuitOpen(trimmed.lowercase(Locale.ROOT))) {
            return false
        }
        return true
    }

    private fun skipReasonForBaseUrl(baseUrl: String): String? {
        val trimmed = baseUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            return "FastAPI backend URL is not configured."
        }
        val parsed = trimmed.toHttpUrlOrNull()
            ?: return "Invalid FastAPI backend URL: $trimmed"
        if (isLoopbackOrEmulatorHost(parsed.host) && !isEmulator()) {
            return "FastAPI backend skipped: default emulator/loopback host (${parsed.host}) is unreachable on a physical device."
        }
        if (isCircuitOpen(trimmed.lowercase(Locale.ROOT))) {
            return "FastAPI backend skipped: circuit breaker is open after recent connection failure."
        }
        return null
    }

    suspend fun checkHealth(): Boolean = withContext(Dispatchers.IO) {
        val base = currentBaseUrl()
        val parsedBase = base.toHttpUrlOrNull() ?: return@withContext false
        if (isLoopbackOrEmulatorHost(parsedBase.host) && !isEmulator()) {
            return@withContext false
        }
        val normalizedBase = base.trim().trimEnd('/').lowercase(Locale.ROOT)
        val url = "$base/api/health".toHttpUrlOrNull() ?: return@withContext false
        val request = Request.Builder()
            .url(url)
            .get()
            .tag(NetworkModule.SkipTransientRetry::class.java, NetworkModule.SkipTransientRetry)
            .build()
        try {
            httpClient.newCall(request).execute().use { response ->
                recordReachable(normalizedBase)
                response.isSuccessful
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            recordNetworkFailure(normalizedBase)
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun search(
        query: String,
        filter: String? = null,
        limit: Int = 20,
        offset: Int = 0,
    ): DiscoveryResult<YtSearchResponseDto> {
        val params = linkedMapOf(
            "q" to query.trim(),
            "limit" to limit.toString(),
            "offset" to offset.toString(),
        )
        if (!filter.isNullOrBlank()) {
            params["filter"] = filter
        }
        return get("/api/search", params, YtSearchResponseDto.serializer())
    }

    suspend fun getSuggestions(query: String): DiscoveryResult<YtSuggestionsResponseDto> {
        return get(
            path = "/api/suggestions",
            params = mapOf("q" to query.trim()),
            serializer = YtSuggestionsResponseDto.serializer(),
        )
    }

    suspend fun getSong(videoId: String): DiscoveryResult<YtSongDetailDto> {
        return get(
            path = "/api/song/${videoId.trim()}",
            params = emptyMap(),
            serializer = YtSongDetailDto.serializer(),
        )
    }

    suspend fun getLyrics(videoId: String): DiscoveryResult<YtLyricsResponseDto> {
        return get(
            path = "/api/lyrics/${videoId.trim()}",
            params = emptyMap(),
            serializer = YtLyricsResponseDto.serializer(),
        )
    }

    suspend fun getAlbum(browseId: String): DiscoveryResult<YtAlbumDetailDto> {
        return get(
            path = "/api/album/${browseId.trim()}",
            params = emptyMap(),
            serializer = YtAlbumDetailDto.serializer(),
        )
    }

    suspend fun getArtist(browseId: String): DiscoveryResult<YtArtistDetailDto> {
        return get(
            path = "/api/artist/${browseId.trim()}",
            params = emptyMap(),
            serializer = YtArtistDetailDto.serializer(),
        )
    }

    suspend fun getPlaylist(
        playlistId: String,
        limit: Int = 50,
        offset: Int = 0,
    ): DiscoveryResult<YtPlaylistDetailDto> {
        val cleanId = playlistId.trim().removePrefix("VL")
        return get(
            path = "/api/playlist/$cleanId",
            params = mapOf(
                "limit" to limit.toString(),
                "offset" to offset.toString(),
            ),
            serializer = YtPlaylistDetailDto.serializer(),
        )
    }

    suspend fun getRadio(
        videoId: String,
        limit: Int = 25,
    ): DiscoveryResult<YtRadioResponseDto> {
        return get(
            path = "/api/radio/${videoId.trim()}",
            params = mapOf("limit" to limit.toString()),
            serializer = YtRadioResponseDto.serializer(),
        )
    }

    private suspend fun <T> get(
        path: String,
        params: Map<String, String>,
        serializer: KSerializer<T>,
    ): DiscoveryResult<T> = withContext(Dispatchers.IO) {
        val base = currentBaseUrl()
        skipReasonForBaseUrl(base)?.let { reason ->
            return@withContext DiscoveryResult.Error(
                httpCode = null,
                message = reason,
                isNetworkError = true,
            )
        }

        val normalizedBase = base.trim().trimEnd('/').lowercase(Locale.ROOT)
        val parsedBase = "$base${if (path.startsWith("/")) path else "/$path"}".toHttpUrlOrNull()
            ?: return@withContext DiscoveryResult.Error(
                httpCode = null,
                message = "Invalid FastAPI backend URL: $base",
                isNetworkError = true,
            )

        val urlBuilder = parsedBase.newBuilder()
        params.forEach { (k, v) ->
            if (v.isNotEmpty()) {
                urlBuilder.addQueryParameter(k, v)
            }
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .get()
            .header("Accept", "application/json")
            .tag(NetworkModule.SkipTransientRetry::class.java, NetworkModule.SkipTransientRetry)
            .build()

        val call = httpClient.newCall(request)
        try {
            call.execute().use { response ->
                // Any HTTP response means the host is reachable.
                recordReachable(normalizedBase)
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val decoded = runCatching {
                        json.decodeFromString(serializer, body)
                    }.getOrElse { err ->
                        return@withContext DiscoveryResult.Error(
                            httpCode = response.code,
                            message = err.localizedMessage ?: "Failed to parse discovery response.",
                        )
                    }
                    return@withContext DiscoveryResult.Success(decoded)
                }

                val detail = runCatching {
                    json.decodeFromString(FastApiErrorEnvelope.serializer(), body).detail
                }.getOrNull()

                return@withContext DiscoveryResult.Error(
                    httpCode = response.code,
                    message = detail ?: "Discovery backend returned HTTP ${response.code}.",
                    isRateLimit = response.code == 429,
                    isNotFound = response.code == 404,
                )
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (e: IOException) {
            if (!call.isCanceled()) {
                recordNetworkFailure(normalizedBase)
            }
            return@withContext DiscoveryResult.Error(
                httpCode = null,
                message = e.localizedMessage ?: "Unable to reach FastAPI discovery backend at $base.",
                isNetworkError = true,
            )
        } catch (e: Exception) {
            return@withContext DiscoveryResult.Error(
                httpCode = null,
                message = e.localizedMessage ?: "Unexpected error querying discovery backend.",
                isNetworkError = true,
            )
        }
    }
}

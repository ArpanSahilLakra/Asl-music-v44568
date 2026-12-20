package com.mochyy.mochymusic.di

import android.content.Context
import com.mochyy.mochymusic.utils.NetworkConnectivityObserver
import com.mochyy.mochymusic.utils.followAppProxy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    private const val TAG = "NetworkModule"

    /** Attach this tag to an OkHttp [okhttp3.Request] to opt out of [SingleTransientRetryInterceptor]. */
    object SkipTransientRetry

    @Provides
    @Singleton
    fun provideNetworkConnectivityObserver(@ApplicationContext context: Context): NetworkConnectivityObserver {
        return NetworkConnectivityObserver(context)
    }

    /**
     * Single shared, HTTP/2-capable pooled OkHttpClient for API, audio metadata, and streaming
     * calls. Callers with custom timeouts derive lightweight clients via `.newBuilder()` so they
     * reuse the same [ConnectionPool], dispatcher, and proxy configuration.
     */
    @Provides
    @Singleton
    fun provideSharedOkHttpClient(@ApplicationContext context: Context): OkHttpClient {
        val lowEnd = com.mochyy.mochymusic.core.device.LiteMode.isEnabled ||
            com.mochyy.mochymusic.core.device.isLowEndDevice(context)
        val dispatcher = okhttp3.Dispatcher().apply {
            if (lowEnd) {
                maxRequests = 16
                maxRequestsPerHost = 3
            } else {
                maxRequests = 48
                maxRequestsPerHost = 5
            }
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(if (lowEnd) 4 else 8, if (lowEnd) 3 else 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .addInterceptor(SingleTransientRetryInterceptor())
            .followAppProxy()
            .build()
    }

    /**
     * Retries idempotent GET/HEAD requests once on transient IO or 502/503/504 gateway errors.
     * Never retries canceled calls, tagged opt-out calls, non-idempotent POST/PUT/DELETE, or 4xx client responses.
     */
    private class SingleTransientRetryInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            if (request.tag(SkipTransientRetry::class.java) != null) {
                return chain.proceed(request)
            }
            val isIdempotent = request.method.equals("GET", ignoreCase = true) ||
                request.method.equals("HEAD", ignoreCase = true)

            if (!isIdempotent) {
                return chain.proceed(request)
            }

            var firstError: IOException? = null
            var response: Response? = null
            try {
                response = chain.proceed(request)
                if (response.code !in TRANSIENT_HTTP_CODES) {
                    return response
                }
                Timber.tag(TAG).d("Transient HTTP ${response.code} for ${request.url.host}, retrying once")
                response.close()
                response = null
            } catch (e: IOException) {
                if (chain.call().isCanceled()) throw e
                firstError = e
                Timber.tag(TAG).d(e, "Transient IO failure for ${request.url.host}, retrying once")
            }

            if (chain.call().isCanceled()) {
                throw firstError ?: IOException("Request canceled before retry")
            }

            try {
                Thread.sleep(200L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw firstError ?: IOException("Interrupted during retry backoff")
            }

            return try {
                chain.proceed(request)
            } catch (retryError: IOException) {
                throw retryError
            }
        }

        companion object {
            private val TRANSIENT_HTTP_CODES = setOf(502, 503, 504)
        }
    }
}

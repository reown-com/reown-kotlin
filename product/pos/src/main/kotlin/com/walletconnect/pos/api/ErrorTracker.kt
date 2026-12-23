package com.walletconnect.pos.api

import com.squareup.moshi.Moshi
import com.walletconnect.pos.BuildConfig
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class ErrorTracker(
    private val scope: CoroutineScope,
    moshi: Moshi,
    baseHttpClient: OkHttpClient,
    baseUrl: String = BuildConfig.PULSE_BASE_URL
) {
    private val pulseApi: PulseApi by lazy {
        val httpClient = baseHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        Retrofit.Builder()
            .baseUrl(baseUrl.ensureTrailingSlash())
            .client(httpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(PulseApi::class.java)
    }

    private val silentExceptionHandler = CoroutineExceptionHandler { _, _ -> }

    companion object {
        private const val MAX_RETRIES = 3
        private val RETRY_DELAYS_MS = listOf(1000L, 3000L, 5000L)
        private const val SDK_TYPE = "pos"
    }

    /**
     * @param message fixed reason from [PulseErrorReason]; capped at [PulseErrorReason.MAX_LENGTH].
     * @param code HTTP status of the failed response, when there was one.
     */
    fun trackError(type: String, message: String, method: String, code: Int? = null) {
        try {
            val event = PulseEvent(
                eventId = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                props = PulseProps(
                    type = type,
                    properties = PulseErrorProperties(
                        message = PulseErrorReason.sanitize(message),
                        method = method,
                        code = code
                    )
                )
            )

            scope.launch(Dispatchers.IO + silentExceptionHandler) {
                sendWithRetry(event)
            }
        } catch (_: Exception) {
            // Silently ignore any synchronous errors
            // Error tracking should never affect the main flow
        }
    }

    private suspend fun sendWithRetry(event: PulseEvent) {
        repeat(MAX_RETRIES) { attempt ->
            try {
                val response = pulseApi.sendEvent(
                    sdkType = SDK_TYPE,
                    sdkVersion = BuildConfig.SDK_VERSION,
                    projectId = BuildConfig.POS_PROJECT_ID,
                    body = event
                )
                if (response.isSuccessful) {
                    return
                }
            } catch (_: Exception) {
                // Network or other error, retry silently
            }

            if (attempt < MAX_RETRIES - 1) {
                delay(RETRY_DELAYS_MS[attempt])
            }
        }
    }

    private fun String.ensureTrailingSlash(): String {
        return if (endsWith("/")) this else "$this/"
    }
}
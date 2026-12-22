package com.walletconnect.pos

import com.squareup.moshi.Moshi
import com.walletconnect.pos.api.ApiClient
import com.walletconnect.pos.api.ApiResult
import com.walletconnect.pos.api.ErrorTracker
import com.walletconnect.pos.api.EventTracker
import com.walletconnect.pos.api.PulseErrorReason
import com.walletconnect.pos.api.PulseErrorType
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

class TelemetryRedactionTest {

    private val moshi = Moshi.Builder().build()
    private val errorTracker = mockk<ErrorTracker>()
    private val eventTracker = mockk<EventTracker>(relaxed = true)
    private val trackedMessages = mutableListOf<String>()

    init {
        every { errorTracker.trackError(any(), capture(trackedMessages), any(), any()) } returns Unit
    }

    @Test
    fun `parseErrorResponse tracks only the status code, never the raw body`() = runTest {
        val apiClient = apiClient { request -> request.respond(code = 502, body = "<html>$SECRET upstream failure</html>") }

        val result = apiClient.getPaymentStatus("pay_123")

        verify(exactly = 1) {
            errorTracker.trackError(PulseErrorType.PARSE_ERROR, "server_error:502", "parseErrorResponse", 502)
        }
        assertNoSecretTracked()
        // User-facing error is unchanged: it still falls back to the HTTP status line.
        assertEquals(ApiResult.Error("HTTP_502", "HTTP 502 error", "server_error:502"), result)
    }

    @Test
    fun `network timeout is tracked as a fixed reason while the returned error keeps the message`() = runTest {
        val apiClient = apiClient { throw SocketTimeoutException("timeout talking to $SECRET") }

        val result = apiClient.getPaymentStatus("pay_123")

        verify(exactly = 1) {
            errorTracker.trackError(PulseErrorType.NETWORK_ERROR, PulseErrorReason.TIMEOUT, "getPaymentStatus")
        }
        assertNoSecretTracked()
        assertTrue((result as ApiResult.Error).message.contains(SECRET))
    }

    @Test
    fun `generic IOException in transaction history is tracked as network_error`() = runTest {
        val apiClient = apiClient { throw IOException("socket closed $SECRET") }

        apiClient.getTransactionHistory()

        verify(exactly = 1) {
            errorTracker.trackError(PulseErrorType.NETWORK_ERROR, PulseErrorReason.NETWORK_ERROR, "getTransactionHistory")
        }
        assertNoSecretTracked()
    }

    @Test
    fun `unknown host in createPayment is tracked as no_connection while the event keeps the message`() = runTest {
        val apiClient = apiClient { throw UnknownHostException(SECRET) }
        val events = mutableListOf<Pos.PaymentEvent>()

        apiClient.createPayment(referenceId = "ref", unit = "iso4217/USD", value = "100") { events += it }

        verify(exactly = 1) {
            errorTracker.trackError(PulseErrorType.NETWORK_ERROR, PulseErrorReason.NO_CONNECTION, "createPayment")
        }
        assertNoSecretTracked()
        val error = events.single() as Pos.PaymentEvent.PaymentError.CreatePaymentFailed
        assertTrue(error.message.contains(SECRET))
    }

    @Test
    fun `fromException maps exception types to the fixed vocabulary`() {
        assertEquals(PulseErrorReason.TIMEOUT, PulseErrorReason.fromException(SocketTimeoutException(SECRET)))
        assertEquals(PulseErrorReason.NO_CONNECTION, PulseErrorReason.fromException(UnknownHostException(SECRET)))
        assertEquals(PulseErrorReason.NO_CONNECTION, PulseErrorReason.fromException(java.net.ConnectException(SECRET)))
        assertEquals(PulseErrorReason.TLS_ERROR, PulseErrorReason.fromException(SSLHandshakeException(SECRET)))
        assertEquals(PulseErrorReason.NETWORK_ERROR, PulseErrorReason.fromException(IOException(SECRET)))
        // JsonEncodingException extends IOException: it must still map to parse_error.
        assertEquals(PulseErrorReason.PARSE_ERROR, PulseErrorReason.fromException(JsonEncodingException(SECRET)))
        assertEquals(PulseErrorReason.PARSE_ERROR, PulseErrorReason.fromException(JsonDataException(SECRET)))
        assertEquals(PulseErrorReason.UNKNOWN_ERROR, PulseErrorReason.fromException(IllegalStateException(SECRET)))
        assertEquals(PulseErrorReason.UNKNOWN_ERROR, PulseErrorReason.fromException(RuntimeException()))
    }

    @Test
    fun `reason values match the vocabulary shared with AppKit`() {
        assertEquals("timeout", PulseErrorReason.TIMEOUT)
        assertEquals("no_connection", PulseErrorReason.NO_CONNECTION)
        assertEquals("tls_error", PulseErrorReason.TLS_ERROR)
        assertEquals("network_error", PulseErrorReason.NETWORK_ERROR)
        assertEquals("parse_error", PulseErrorReason.PARSE_ERROR)
        assertEquals("unknown_error", PulseErrorReason.UNKNOWN_ERROR)
        assertEquals("server_error:404", PulseErrorReason.serverError(404))
        assertEquals(64, PulseErrorReason.MAX_LENGTH)
    }

    @Test
    fun `malformed success body is tracked as parse_error with the pulse type unchanged`() = runTest {
        val apiClient = apiClient { request -> request.respond(code = 200, body = "{\"status\": $SECRET") }

        val result = apiClient.getPaymentStatus("pay_123")

        verify(exactly = 1) {
            errorTracker.trackError(PulseErrorType.NETWORK_ERROR, PulseErrorReason.PARSE_ERROR, "getPaymentStatus")
        }
        assertNoSecretTracked()
        assertEquals(PulseErrorReason.PARSE_ERROR, (result as ApiResult.Error).reason)
    }

    @Test
    fun `success body that fails validation is tracked as parse_error`() = runTest {
        val apiClient = apiClient { request -> request.respond(code = 200, body = "{\"status\":\"$SECRET\"}") }

        val result = apiClient.getPaymentStatus("pay_123")

        verify(exactly = 1) {
            errorTracker.trackError(PulseErrorType.SDK_ERROR, PulseErrorReason.PARSE_ERROR, "getPaymentStatus")
        }
        assertNoSecretTracked()
        assertEquals(PulseErrorReason.PARSE_ERROR, (result as ApiResult.Error).reason)
    }

    @Test
    fun `empty success body carries the parse_error reason`() = runTest {
        val apiClient = apiClient { request -> request.respond(code = 204, body = "") }

        val result = apiClient.getTransactionHistory()

        assertEquals(ApiResult.Error("PARSE_ERROR", "Empty response body", PulseErrorReason.PARSE_ERROR), result)
    }

    @Test
    fun `ErrorTracker sends the HTTP status as a numeric code only when there is one`() {
        val withCode = sendThroughErrorTracker(code = 429)
        val withoutCode = sendThroughErrorTracker(code = null)

        assertTrue(withCode, withCode.contains("\"properties\":{\"message\":\"server_error:429\",\"method\":\"m\",\"code\":429}"))
        assertFalse(withoutCode, withoutCode.contains("\"code\""))
    }

    @Test
    fun `sanitize enforces the max length`() {
        val long = "x".repeat(PulseErrorReason.MAX_LENGTH * 3)

        assertEquals(PulseErrorReason.MAX_LENGTH, PulseErrorReason.sanitize(long).length)
        assertEquals("server_error:500", PulseErrorReason.sanitize(PulseErrorReason.serverError(500)))
    }

    @Test
    fun `ErrorTracker truncates the message it sends to the max length`() {
        val latch = CountDownLatch(1)
        var sentBody = ""
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val buffer = Buffer()
                chain.request().body?.writeTo(buffer)
                sentBody = buffer.readUtf8()
                latch.countDown()
                chain.request().respond(code = 200, body = "{}")
            }
            .build()
        val scope = CoroutineScope(SupervisorJob())
        val tracker = ErrorTracker(scope, moshi, httpClient, baseUrl = "http://localhost/")
        val longMessage = "a".repeat(PulseErrorReason.MAX_LENGTH) + SECRET

        tracker.trackError(PulseErrorType.SDK_ERROR, longMessage, "method")

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        scope.cancel()
        assertFalse(sentBody.contains(SECRET))
        assertTrue(sentBody.contains("\"message\":\"${"a".repeat(PulseErrorReason.MAX_LENGTH)}\""))
    }

    private fun sendThroughErrorTracker(code: Int?): String {
        val latch = CountDownLatch(1)
        var sentBody = ""
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val buffer = Buffer()
                chain.request().body?.writeTo(buffer)
                sentBody = buffer.readUtf8()
                latch.countDown()
                chain.request().respond(code = 200, body = "{}")
            }
            .build()
        val scope = CoroutineScope(SupervisorJob())
        val tracker = ErrorTracker(scope, moshi, httpClient, baseUrl = "http://localhost/")

        tracker.trackError(PulseErrorType.PARSE_ERROR, PulseErrorReason.serverError(429), "m", code)

        assertTrue(latch.await(5, TimeUnit.SECONDS))
        scope.cancel()
        return sentBody
    }

    private fun assertNoSecretTracked() {
        assertTrue(trackedMessages.isNotEmpty())
        trackedMessages.forEach { message ->
            assertFalse("Tracked message leaked raw text: $message", message.contains(SECRET))
            assertTrue(message.length <= PulseErrorReason.MAX_LENGTH)
        }
    }

    private fun apiClient(handler: (okhttp3.Request) -> Response): ApiClient {
        val httpClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
        return ApiClient(
            apiKey = "key",
            merchantId = "merchant",
            eventTracker = eventTracker,
            errorTracker = errorTracker,
            moshi = moshi,
            baseHttpClient = httpClient,
            baseUrl = "http://localhost/"
        )
    }

    private fun okhttp3.Request.respond(code: Int, body: String): Response =
        Response.Builder()
            .request(this)
            .protocol(Protocol.HTTP_2)
            .code(code)
            .message("")
            .body(body.toResponseBody("text/plain".toMediaType()))
            .build()

    private companion object {
        const val SECRET = "SECRET_RAW_0xdeadbeef"
    }
}

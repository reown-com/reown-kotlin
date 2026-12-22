package com.walletconnect.pos

import com.squareup.moshi.Moshi
import com.walletconnect.pos.api.ApiClient
import com.walletconnect.pos.api.ErrorTracker
import com.walletconnect.pos.api.EventTracker
import com.walletconnect.pos.api.PaymentStatus
import com.walletconnect.pos.api.PaymentStatusMessages
import com.walletconnect.pos.api.PulseErrorReason
import com.walletconnect.pos.api.mapStatusToPaymentEvent
import com.walletconnect.pos.api.statusFailureReason
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class PaymentFailedTelemetryTest {

    private val moshi = Moshi.Builder().build()
    private val ingestBodies = CopyOnWriteArrayList<String>()
    private val trackerScope = CoroutineScope(SupervisorJob())
    private val eventTracker = EventTracker(
        merchantId = "merchant",
        deviceId = "device",
        scope = trackerScope,
        moshi = moshi,
        baseHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val buffer = Buffer()
                chain.request().body?.writeTo(buffer)
                ingestBodies += buffer.readUtf8()
                chain.request().respond(code = 200, body = "")
            }
            .build(),
        baseUrl = "http://ingest.localhost/"
    )

    @After
    fun tearDown() {
        trackerScope.cancel()
    }

    @Test
    fun `createPayment API error sends server_error reason, never the server message`() = runTest {
        val apiClient = apiClient { request ->
            request.respond(code = 400, body = """{"code":"invalid_params","message":"amount $SECRET is invalid"}""")
        }
        val events = mutableListOf<Pos.PaymentEvent>()

        apiClient.createPayment(referenceId = "ref", unit = "iso4217/USD", value = "100") { events += it }

        val payload = awaitPaymentFailedPayload()
        assertEquals("server_error:400", payload["error_message"])
        assertEquals("validation", payload["error_category"])
        assertEquals("INVALID_PAYMENT_REQUEST", payload["error_code"])
        assertNoSecretSent()
        // The merchant app still receives the server's message.
        val error = events.single() as Pos.PaymentEvent.PaymentError.InvalidPaymentRequest
        assertTrue(error.message.contains(SECRET))
    }

    @Test
    fun `polling network failure sends a fixed reason, never the exception text`() = runTest {
        val apiClient = apiClient { request ->
            when (request.method) {
                "POST" -> request.respond(code = 201, body = CREATE_PAYMENT_RESPONSE)
                else -> throw IOException("connection reset by $SECRET")
            }
        }
        val events = mutableListOf<Pos.PaymentEvent>()

        apiClient.createPayment(referenceId = "ref", unit = "iso4217/USD", value = "100") { events += it }

        val payload = awaitPaymentFailedPayload()
        assertEquals(PulseErrorReason.NETWORK_ERROR, payload["error_message"])
        assertEquals("UNDEFINED_ERROR", payload["error_code"])
        assertNoSecretSent()
        val error = events.last() as Pos.PaymentEvent.PaymentError.Undefined
        assertTrue(error.message.contains(SECRET))
    }

    @Test
    fun `status failures keep their fixed texts and unknown statuses never leak the server value`() {
        fun reasonFor(status: String, failureCode: String? = null) =
            (mapStatusToPaymentEvent(status, "pay_1", failureCode = failureCode) as Pos.PaymentEvent.PaymentError).statusFailureReason()

        assertEquals("Payment has expired", reasonFor(PaymentStatus.EXPIRED))
        assertEquals("Payment failed", reasonFor(PaymentStatus.FAILED))
        assertEquals("Payment cancelled", reasonFor(PaymentStatus.CANCELLED))
        assertEquals("", reasonFor(PaymentStatus.FAILED, failureCode = "declined_user"))
        assertEquals(PulseErrorReason.UNKNOWN_ERROR, reasonFor("status_$SECRET"))
        // Public messages delivered to the merchant app are unchanged.
        assertEquals(
            Pos.PaymentEvent.PaymentError.PaymentExpired(PaymentStatusMessages.EXPIRED),
            mapStatusToPaymentEvent(PaymentStatus.EXPIRED, "pay_1")
        )
        assertEquals(
            Pos.PaymentEvent.PaymentError.Undefined("Unknown payment status: status_$SECRET"),
            mapStatusToPaymentEvent("status_$SECRET", "pay_1")
        )
    }

    private fun awaitPaymentFailedPayload(): Map<*, *> {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            ingestBodies.firstOrNull { it.contains("\"payment_failed\"") }?.let { return moshi.adapter(Map::class.java).fromJson(it)!!["payload"] as Map<*, *> }
            Thread.sleep(20)
        }
        throw AssertionError("No payment_failed event was sent. Sent: $ingestBodies")
    }

    private fun assertNoSecretSent() {
        ingestBodies.forEach { body -> assertFalse("Ingest body leaked raw text: $body", body.contains(SECRET)) }
    }

    private fun apiClient(handler: (Request) -> Response): ApiClient = ApiClient(
        apiKey = "key",
        merchantId = "merchant",
        eventTracker = eventTracker,
        errorTracker = mockk<ErrorTracker>(relaxed = true),
        moshi = moshi,
        baseHttpClient = OkHttpClient.Builder().addInterceptor { chain -> handler(chain.request()) }.build(),
        baseUrl = "http://pay.localhost/"
    )

    private fun Request.respond(code: Int, body: String): Response =
        Response.Builder()
            .request(this)
            .protocol(Protocol.HTTP_2)
            .code(code)
            .message("")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private companion object {
        const val SECRET = "SECRET_RAW_0xdeadbeef"
        const val CREATE_PAYMENT_RESPONSE =
            """{"paymentId":"pay_1","status":"requires_action","expiresAt":0,"pollInMs":1000,"isFinal":false,"gatewayUrl":"https://pay.example/pay_1"}"""
    }
}

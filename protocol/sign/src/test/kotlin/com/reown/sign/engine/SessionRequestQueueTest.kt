package com.reown.sign.engine

import com.reown.android.internal.common.model.Expiry
import com.reown.android.internal.common.model.TransportType
import com.reown.android.internal.common.model.Validation
import com.reown.sign.engine.model.EngineDO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections

class SessionRequestQueueTest {
    private val queue = SessionRequestQueue()
    private val delivered: MutableList<EngineDO.SessionRequestEvent> = Collections.synchronizedList(mutableListOf())
    private val deliveries get() = delivered.map { it.request.request.id }
    private val deliveredIds get() = deliveries.withoutRepeats()

    private fun event(id: Long, topic: String = "topic", expiry: Long? = null, validation: Validation = Validation.VALID) = EngineDO.SessionRequestEvent(
        EngineDO.SessionRequest(topic, CHAIN, null, EngineDO.SessionRequest.JSONRPCRequest(id, "personal_sign", "[]"), expiry?.let { Expiry(it) }, TransportType.RELAY),
        EngineDO.VerifyContext(id, "", validation, "", null)
    )

    private fun TestScope.collect() {
        queue.events.onEach { delivered += it }.launchIn(CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)))
    }

    private fun TestScope.start() {
        queue.restore(emptyList())
        queue.onWalletListening()
        collect()
    }

    @Test
    fun `should deliver one request at a time in arrival order`() = runTest {
        start()
        queue.add(event(3)); queue.add(event(1)); queue.add(event(2))
        assertEquals(listOf(3L), deliveredIds)

        queue.onAnswered(3)
        assertEquals(listOf(3L, 1L), deliveredIds)

        queue.onAnswered(1)
        assertEquals(listOf(3L, 1L, 2L), deliveredIds)
    }

    @Test
    fun `should ignore a request that is waiting, delivered or finished`() = runTest {
        start()
        repeat(2) { queue.add(event(1)) }
        repeat(2) { queue.add(event(2)) }
        queue.onAnswered(1)
        queue.add(event(1))
        queue.onAnswered(2)
        queue.add(event(2))

        assertEquals(listOf(1L, 2L), deliveredIds)
    }

    @Test
    fun `should wait for both the restored requests and the wallet`() = runTest {
        collect()
        queue.add(event(1))
        assertEquals(emptyList<Long>(), deliveredIds)

        queue.onWalletListening()
        assertEquals(emptyList<Long>(), deliveredIds)

        queue.restore(emptyList())
        assertEquals(listOf(1L), deliveredIds)
    }

    @Test
    fun `should not deliver again when another wallet delegate starts listening`() = runTest {
        start()
        queue.add(event(1))
        queue.onWalletListening()

        assertEquals(listOf(1L), deliveries)
    }

    @Test
    fun `should put restored requests before the ones that arrived during the restore`() = runTest {
        collect()
        queue.onWalletListening()
        queue.add(event(9)); queue.add(event(2))
        queue.restore(listOf(event(1), event(2, validation = Validation.UNKNOWN)))
        listOf(1L, 2L, 9L).forEach { queue.onAnswered(it) }

        assertEquals(listOf(1L, 2L, 9L), deliveredIds)
        assertEquals("context of the request that is both stored and arrived", Validation.VALID, delivered[1].context.validation)
    }

    @Test
    fun `should not restore requests finished during the restore`() = runTest {
        collect()
        queue.onWalletListening()
        queue.onAnswered(1)
        queue.onSessionDeleted("deleted")
        queue.restore(listOf(event(1), event(2, topic = "deleted"), event(3)))

        assertEquals(listOf(3L), deliveredIds)
    }

    @Test
    fun `should skip a waiting request while the wallet is answering it`() = runTest {
        start()
        queue.add(event(1)); queue.add(event(2)); queue.add(event(3))
        queue.onAnswering(2)
        queue.onAnswered(1)

        assertEquals(listOf(1L, 3L), deliveredIds)
    }

    @Test
    fun `should keep the current request when its answer fails`() = runTest {
        start()
        queue.add(event(1)); queue.add(event(2))
        queue.onAnswering(1)
        queue.onAnswerFailed(1)
        assertEquals(listOf(1L), deliveredIds)

        queue.onAnswering(1)
        queue.onAnswered(1)
        assertEquals(listOf(1L, 2L), deliveredIds)
    }

    @Test
    fun `should not deliver the current request again while the wallet retries its answer`() = runTest {
        start()
        queue.add(event(1))
        queue.onAnswering(1)
        queue.onAnswerFailed(1)
        queue.onAnswering(1)
        queue.add(event(2))
        assertEquals(listOf(1L), deliveries)

        queue.onAnswered(1)
        assertEquals(listOf(1L, 2L), deliveries)
    }

    @Test
    fun `should deliver the current request again only when a new one arrives`() = runTest {
        start()
        queue.add(event(1))
        repeat(2) { queue.add(event(1)) }
        assertEquals(listOf(1L), deliveries)

        repeat(2) { queue.add(event(2)) }
        assertEquals(listOf(1L, 1L), deliveries)
    }

    @Test
    fun `should not deliver an expired current request again`() = runTest {
        start()
        queue.add(event(1, expiry = nowSec() + 1))
        Thread.sleep(2_100)
        queue.add(event(2))
        assertEquals(listOf(1L), deliveries)

        queue.onExpired(1)
        assertEquals(listOf(1L, 2L), deliveries)
    }

    @Test
    fun `should not deliver a request while one of two answers is in flight`() = runTest {
        start()
        queue.add(event(1)); queue.add(event(2))
        repeat(2) { queue.onAnswering(2) }
        queue.onAnswerFailed(2)
        queue.onAnswered(1)

        assertEquals(listOf(1L), deliveredIds)
    }

    @Test
    fun `should remove expired requests that are no longer stored`() = runTest {
        start()
        queue.add(event(1)); queue.add(event(2, expiry = nowSec() - 10)); queue.add(event(3))
        queue.onAnswered(1)
        assertEquals("expired request is skipped", listOf(1L, 3L), deliveredIds)

        queue.removeExpired(stillStored = emptySet())
        queue.onAnswered(3)
        assertEquals(listOf(1L, 3L), deliveredIds)
    }

    @Test
    fun `should start the default expiry when a request without expiry is delivered`() = runTest {
        start()
        val sentExpiry = nowSec() + 1_000
        queue.add(event(1)); queue.add(event(2)); queue.add(event(3, expiry = sentExpiry))
        assertEquals(300.0, (queue.expiryOf(1)!!.seconds - nowSec()).toDouble(), 5.0)
        assertEquals("a waiting request has no expiry yet", null, queue.expiryOf(2))
        assertEquals(sentExpiry, queue.expiryOf(3)?.seconds)

        queue.onAnswered(1)
        assertEquals(300.0, (queue.expiryOf(2)!!.seconds - nowSec()).toDouble(), 5.0)
    }

    @Test
    fun `should reject a request that arrives after its session was deleted`() = runTest {
        start()
        queue.onSessionDeleted("deleted")
        queue.add(event(1, topic = "deleted")); queue.add(event(2))

        assertEquals(listOf(2L), deliveredIds)
    }

    @Test
    fun `should deliver nothing while delivery is on hold`() = runTest {
        start()
        queue.add(event(1)); queue.add(event(2))
        queue.holdDelivery {
            queue.onAnswered(1)
            assertEquals(listOf(1L), deliveredIds)
        }

        assertEquals(listOf(1L, 2L), deliveredIds)
    }

    @Test
    fun `should deliver every request when used from many threads`() = runBlocking {
        val ids = 1L..2_000L
        withTimeout(30_000) {
            val wallet = launch(Dispatchers.IO) {
                val seen = mutableSetOf<Long>()
                queue.events.takeWhile { event -> seen.add(event.request.request.id); delivered += event; seen.size < ids.count() }.collect { event ->
                    launch { queue.onAnswering(event.request.request.id); queue.onAnswered(event.request.request.id) }
                }
            }
            ids.chunked(100).forEach { chunk -> launch(Dispatchers.IO) { chunk.forEach { id -> repeat(2) { queue.add(event(id)) } } } }
            launch(Dispatchers.IO) { queue.restore(emptyList()) }
            launch(Dispatchers.IO) { queue.onWalletListening() }
            wallet.join()
        }

        assertEquals(ids.toSet(), deliveries.toSet())
    }
}

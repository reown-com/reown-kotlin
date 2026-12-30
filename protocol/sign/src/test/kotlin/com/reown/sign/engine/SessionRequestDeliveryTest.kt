package com.reown.sign.engine

import com.reown.android.internal.common.exception.Invalid
import com.reown.android.internal.common.exception.RequestExpiredException
import com.reown.android.internal.common.model.AppMetaData
import com.reown.android.internal.common.model.Redirect
import com.reown.android.internal.common.model.TransportType
import com.reown.android.internal.common.model.WCRequest
import com.reown.android.internal.common.model.type.EngineEvent
import com.reown.android.internal.common.scope
import com.reown.android.internal.common.wcKoinApp
import com.reown.foundation.common.model.Topic
import com.reown.sign.client.Sign
import com.reown.sign.client.SignInterface
import com.reown.sign.client.SignProtocol
import com.reown.sign.common.model.vo.clientsync.session.params.SignParams
import com.reown.sign.engine.domain.SignEngine
import com.reown.sign.engine.model.EngineDO
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.dsl.koinApplication

/** Which session requests reach the wallet delegate, and when. */
class SessionRequestDeliveryTest {
    private val originalScope = scope
    private val originalKoin = wcKoinApp
    private var harness = SignEngineHarness()
    private val events = mutableListOf<EngineEvent>()
    private val wallet = WalletDelegate()
    private lateinit var protocol: SignProtocol

    @After
    fun tearDown() {
        scope = originalScope
        wcKoinApp = originalKoin
    }

    private class WalletDelegate : SignInterface.WalletDelegate {
        /** Every call, including the repeated ones. */
        val deliveries = mutableListOf<Long>()
        val requestIds get() = deliveries.withoutRepeats()
        override fun onSessionRequest(sessionRequest: Sign.Model.SessionRequest, verifyContext: Sign.Model.VerifyContext) { deliveries += sessionRequest.request.id }
        override fun onSessionProposal(sessionProposal: Sign.Model.SessionProposal, verifyContext: Sign.Model.VerifyContext) = Unit
        override fun onSessionDelete(deletedSession: Sign.Model.DeletedSession) = Unit
        override fun onSessionExtend(session: Sign.Model.Session) = Unit
        override fun onSessionSettleResponse(settleSessionResponse: Sign.Model.SettledSessionResponse) = Unit
        override fun onSessionUpdateResponse(sessionUpdateResponse: Sign.Model.SessionUpdateResponse) = Unit
        override fun onConnectionStateChange(state: Sign.Model.ConnectionState) = Unit
        override fun onError(error: Sign.Model.Error) = Unit
    }

    private fun TestScope.startEngine() {
        scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        wcKoinApp = koinApplication { }
        val engine: SignEngine = harness.engine()
        engine.setup()
        engine.engineEvent.onEach { events += it }.launchIn(scope)
        protocol = SignProtocol(wcKoinApp)
        SignProtocol::class.java.getDeclaredField("signEngine").apply { isAccessible = true }.set(protocol, engine)
        runCurrent()
    }

    private fun TestScope.start() {
        startEngine()
        protocol.setWalletDelegate(wallet)
        runCurrent()
    }

    private suspend fun peerDeletes(topic: String) {
        val params = SignParams.DeleteParams(6000, "User disconnected")
        harness.onSessionDelete(WCRequest(Topic(topic), 99, "wc_sessionDelete", params, transportType = TransportType.RELAY), params)
    }

    private fun addLinkModeSession() {
        harness.peerMetaData = AppMetaData("description", "https://dapp", emptyList(), "dapp", Redirect("dapp://", "https://dapp/app", linkMode = true))
        harness.addSession("s1", transport = TransportType.LINK_MODE)
    }

    /** Request expiry is checked against the system clock, in seconds. */
    private fun waitForExpiry() = Thread.sleep(2_100)

    @Test
    fun `should deliver the next request when the current one is answered`() = runTest {
        harness.addSession("s1"); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s1"); runCurrent()
        assertEquals(listOf(1L), wallet.requestIds)

        harness.respondTo(1, "s1"); runCurrent()
        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }

    @Test
    fun `should deliver the requests stored by a previous process in arrival order`() = runTest {
        harness.addSession("s1")
        val ids = listOf(5L, 3L, 4L, 1L, 2L)
        ids.forEach { harness.store(it, "s1", expiry = if (it == 4L) null else nowSec() + 300) }
        start()
        assertEquals(listOf(5L), wallet.deliveries)

        ids.forEach { harness.respondTo(it, "s1"); runCurrent() }
        assertEquals(ids, wallet.deliveries)
    }

    @Test
    fun `should deliver a request that arrives during the restore after the stored ones`() = runTest {
        val gate = CompletableDeferred<Unit>()
        harness.historyGate = gate
        harness.addSession("s1"); harness.store(1, "s1"); start()
        harness.arrive(2, "s1"); runCurrent()
        assertEquals(emptyList<Long>(), wallet.requestIds)

        gate.complete(Unit); runCurrent()
        assertEquals(listOf(1L), wallet.requestIds)

        harness.respondTo(1, "s1"); runCurrent()
        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }

    @Test
    fun `should deliver new requests when the stored ones cannot be read`() = runTest {
        harness.historyError = IllegalStateException("Database is locked")
        harness.addSession("s1"); start()
        harness.arrive(1, "s1"); runCurrent()

        assertEquals(listOf(1L), wallet.requestIds)
    }

    @Test
    fun `should answer with an error and not deliver a request over the limits of the session`() = runTest {
        harness.idsOverLimits += 2
        harness.addSession("s1"); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s1"); harness.arrive(3, "s1"); runCurrent()
        harness.respondTo(1, "s1"); runCurrent()

        assertEquals(listOf(1L, 3L), wallet.requestIds)
        verify(exactly = 1) { harness.relay.respondWithError(match<WCRequest> { it.id == 2L }, Invalid.TooManyPendingRequests, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `should leave the requests that do not fit in memory stored for the next launch`() = runTest {
        val params = "x".repeat(5 * 1024 * 1024)
        harness.addSession("s1"); harness.addSession("hidden", acknowledged = false)
        harness.store(100, "hidden", params = params)
        (1L..5L).forEach { harness.store(it, "s1", params = params) }
        start()
        (1L..4L).forEach { harness.respondTo(it, "s1"); runCurrent() }

        assertEquals(listOf(1L, 2L, 3L, 4L), wallet.requestIds)
        assertTrue(5L in harness.pending)
    }

    @Test
    fun `should not deliver stored requests that the session does not allow`() = runTest {
        harness.addSession("s1")
        harness.store(1, "s1", chainId = "eip155:999")
        harness.store(2, "s1", method = "eth_sendTransaction")
        harness.store(3, "s1", chainId = "")
        harness.store(4, "s1")
        start()

        assertEquals(listOf(4L), wallet.requestIds)
    }

    @Test
    fun `should not deliver stored requests that this client sent as a dapp`() = runTest {
        harness.addSession("dapp", controller = "peer"); harness.addSession("wallet"); harness.addSession("legacy", controller = null)
        harness.store(1, "dapp"); harness.store(2, "wallet"); harness.store(3, "legacy")
        start()
        harness.respondTo(2, "wallet"); runCurrent()

        assertEquals(listOf(2L, 3L), wallet.requestIds)
    }

    @Test
    fun `should load the metadata once per session when restoring its requests`() = runTest {
        harness.addSession("s1")
        (1L..50L).forEach { harness.store(it, "s1") }
        start()

        assertEquals(listOf(1L), wallet.requestIds)
        verify(exactly = 1) { harness.metadata.getByTopicAndType(Topic("s1"), any()) }
    }

    @Test
    fun `should deliver a request that the wallet closed without answering again when another session sends one`() = runTest {
        harness.addSession("s1"); harness.addSession("s2"); start()
        harness.arrive(1, "s1"); runCurrent()
        advanceTimeBy(61_000)
        assertEquals(listOf(1L), wallet.deliveries)

        harness.arrive(2, "s2"); runCurrent()
        assertEquals(listOf(1L, 1L), wallet.deliveries)

        harness.respondTo(1, "s1"); runCurrent()
        assertEquals(listOf(1L, 1L, 2L), wallet.deliveries)
    }

    @Test
    fun `should deliver the current request again when another one arrived while its answer was failing`() = runTest {
        harness.addSession("s1"); harness.addSession("s2"); start()
        harness.arrive(1, "s1"); harness.requestQueue.onAnswering(1)
        harness.arrive(2, "s2"); runCurrent()
        assertEquals(listOf(1L), wallet.deliveries)

        harness.requestQueue.onAnswerFailed(1); runCurrent()
        assertEquals(listOf(1L, 1L), wallet.deliveries)
    }

    @Test
    fun `should deliver the current request again when its answer failed and another one arrives`() = runTest {
        harness.addSession("s1"); harness.addSession("s2"); start()
        harness.arrive(1, "s1"); runCurrent()
        harness.publishError = IllegalStateException("No connection")
        harness.respondTo(1, "s1"); runCurrent()
        assertEquals(listOf(1L), wallet.deliveries)

        harness.publishError = null
        harness.arrive(2, "s2"); runCurrent()
        assertEquals(listOf(1L, 1L), wallet.deliveries)

        harness.respondTo(1, "s1"); runCurrent()
        assertEquals(listOf(1L, 1L, 2L), wallet.deliveries)
    }

    @Test
    fun `should not deliver a waiting request while the wallet is answering it`() = runTest {
        harness.holdAcks = true
        harness.addSession("s1"); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s1"); runCurrent()
        harness.respondTo(2, "s1")
        harness.respondTo(1, "s1")
        harness.heldAcks[1].invoke(); runCurrent()

        assertEquals(listOf(1L), wallet.requestIds)
    }

    @Test
    fun `should wait for a wallet delegate and not count a dapp delegate`() = runTest {
        harness.addSession("s1"); harness.store(1, "s1"); startEngine()
        protocol.setDappDelegate(mockk(relaxed = true))
        harness.arrive(2, "s1")
        advanceTimeBy(61_000)
        assertEquals(emptyList<Long>(), events.requestIds())

        protocol.setWalletDelegate(wallet); runCurrent()
        assertEquals(listOf(1L), wallet.deliveries)

        val secondWallet = WalletDelegate()
        protocol.setWalletDelegate(secondWallet); runCurrent()
        assertEquals("second delegate", emptyList<Long>(), secondWallet.deliveries)
    }

    @Test
    fun `should deliver the next request after telling that the current one expired`() = runTest {
        harness.addSession("s1"); start()
        harness.arrive(1, "s1", nowSec() + 1); harness.arrive(2, "s1"); runCurrent()
        waitForExpiry()
        advanceTimeBy(31_000)

        assertEquals(listOf(1L, 2L), wallet.requestIds)
        val expired = events.indexOfFirst { it is EngineDO.ExpiredRequest && it.id == 1L }
        val next = events.indexOfFirst { it is EngineDO.SessionRequestEvent && it.request.request.id == 2L }
        assertTrue("expired event at $expired, next request at $next", expired in 0 until next)
    }

    @Test
    fun `should expire a request sent without expiry and deliver the next one`() = runTest {
        harness = SignEngineHarness(defaultRequestExpiryInSeconds = 1)
        harness.addSession("s1"); start()
        harness.arrive(1, "s1", expiry = null); harness.arrive(2, "s1"); runCurrent()
        assertEquals(listOf(1L), wallet.requestIds)
        waitForExpiry()
        advanceTimeBy(31_000)

        assertEquals(1, events.count { it is EngineDO.ExpiredRequest && it.id == 1L })
        assertEquals(setOf(2L), harness.pending.keys)
        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }

    @Test
    fun `should deliver the next request when the answer fails because the request expired`() = runTest {
        harness.addSession("s1"); start()
        harness.arrive(1, "s1", nowSec() + 1); harness.arrive(2, "s1"); runCurrent()
        waitForExpiry()
        val failures = mutableListOf<Throwable>()
        harness.respondTo(1, "s1", onFailure = { failures += it }); runCurrent()

        assertTrue("$failures", failures.single() is RequestExpiredException)
        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }

    @Test
    fun `should not deliver the current request again when a waiting one is answered`() = runTest {
        harness.addSession("s1"); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s1"); runCurrent()
        harness.respondTo(2, "s1"); runCurrent()
        assertEquals(listOf(1L), wallet.requestIds)

        harness.respondTo(1, "s1"); runCurrent()
        assertEquals(listOf(1L), wallet.requestIds)
    }

    @Test
    fun `should not deliver again a request waiting for the relay to accept its answer`() = runTest {
        harness.holdAcks = true
        harness.addSession("s1"); start()
        harness.arrive(1, "s1"); harness.respondTo(1, "s1")
        harness.arrive(2, "s1"); runCurrent()
        assertEquals(listOf(1L), wallet.deliveries)

        harness.heldAcks.single().invoke(); runCurrent()
        assertEquals(listOf(1L, 2L), wallet.deliveries)
    }

    @Test
    fun `should not deliver again an answered request while its verify context is being deleted`() = runTest {
        val gate = CompletableDeferred<Unit>()
        coEvery { harness.verifyContexts.delete(1) } coAnswers { gate.await() }
        harness.addSession("s1"); start()
        harness.arrive(1, "s1"); harness.respondTo(1, "s1")
        harness.arrive(2, "s1"); runCurrent()
        gate.complete(Unit); runCurrent()

        assertEquals(listOf(1L, 2L), wallet.deliveries)
    }

    @Test
    fun `should let the wallet retry when the answer cannot be sent`() = runTest {
        harness.addSession("s1"); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s1"); runCurrent()
        harness.publishError = IllegalStateException("No connection")
        var failures = 0
        harness.respondTo(1, "s1", onFailure = { failures++ }); runCurrent()
        assertEquals(1, failures)
        assertEquals(listOf(1L), wallet.requestIds)

        harness.publishError = null
        var successes = 0
        harness.respondTo(1, "s1") { successes++ }; runCurrent()
        assertEquals(1, successes)
        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }

    @Test
    fun `should deliver a request received twice only once`() = runTest {
        harness.addSession("s1"); start()
        repeat(2) { harness.arrive(1, "s1") }
        harness.respondTo(1, "s1"); runCurrent()

        assertEquals(listOf(1L), wallet.deliveries)
    }

    @Test
    fun `should deliver the next request after telling that the peer deleted the session`() = runTest {
        harness.addSession("s1"); harness.addSession("s2"); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s1"); harness.arrive(3, "s2"); runCurrent()
        peerDeletes("s1"); runCurrent()

        assertEquals(listOf(1L, 3L), wallet.requestIds)
        val deleted = events.indexOfFirst { it is EngineDO.SessionDelete }
        val next = events.indexOfFirst { it is EngineDO.SessionRequestEvent && it.request.request.id == 3L }
        assertTrue("delete event at $deleted, next request at $next", deleted in 0 until next)
    }

    @Test
    fun `should deliver the next request when the wallet disconnects the session`() = runTest {
        harness.addSession("s1"); harness.addSession("s2"); start()
        every { harness.relay.publishJsonRpcRequest(any(), any(), any(), any(), any(), any(), any()) } answers { arg<() -> Unit>(5)() }
        harness.arrive(1, "s1"); harness.arrive(2, "s2"); runCurrent()
        harness.disconnect.disconnect("s1", onSuccess = {}, onFailure = { throw it }); runCurrent()

        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }

    @Test
    fun `should deliver the next request when the session expires`() = runTest {
        harness.addSession("s1"); harness.addSession("s2"); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s2"); runCurrent()
        harness.sessions.extendSession(Topic("s1"), nowSec() - 1)
        harness.sessions.isSessionValid(Topic("s1")); runCurrent()

        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }

    @Test
    fun `should call onSuccess once and deliver the next request when answering over link mode`() = runTest {
        addLinkModeSession(); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s1"); runCurrent()
        var successes = 0
        var failures = 0
        harness.respondTo(1, "s1", onFailure = { failures++ }) { successes++ }; runCurrent()

        verify(exactly = 1) { harness.linkMode.triggerResponse(any(), any(), any(), any(), any()) }
        assertEquals("successes to failures", 1 to 0, successes to failures)
        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }

    @Test
    fun `should let the wallet retry when the answer cannot be sent over link mode`() = runTest {
        addLinkModeSession(); start()
        harness.arrive(1, "s1"); harness.arrive(2, "s1"); runCurrent()
        every { harness.linkMode.triggerResponse(any(), any(), any(), any(), any()) } throws IllegalStateException("Cannot open the dapp")
        var successes = 0
        var failures = 0
        harness.respondTo(1, "s1", onFailure = { failures++ }) { successes++ }; runCurrent()
        assertEquals("successes to failures", 0 to 1, successes to failures)
        assertEquals(listOf(1L), wallet.requestIds)

        every { harness.linkMode.triggerResponse(any(), any(), any(), any(), any()) } returns Unit
        harness.respondTo(1, "s1") { successes++ }; runCurrent()
        assertEquals(1, successes)
        assertEquals(listOf(1L, 2L), wallet.requestIds)
    }
}

package com.reown.sign.engine.domain

import com.reown.android.internal.common.model.AppMetaData
import com.reown.android.internal.common.model.AppMetaDataType
import com.reown.android.internal.common.model.Expiry
import com.reown.android.internal.common.model.TransportType
import com.reown.android.internal.common.storage.metadata.MetadataStorageRepositoryInterface
import com.reown.android.internal.common.storage.verify.VerifyContextStorageRepository
import com.reown.android.pairing.handler.PairingControllerInterface
import com.reown.foundation.common.model.Topic
import com.reown.sign.common.model.Request
import com.reown.sign.common.model.vo.sequence.SessionVO
import com.reown.sign.engine.sessionRequestEventsQueue
import com.reown.sign.engine.use_case.calls.GetSessionsUseCase
import com.reown.sign.json_rpc.domain.GetPendingSessionRequests
import com.reown.sign.storage.proposal.ProposalStorageRepository
import com.reown.sign.storage.sequence.SessionStorageRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class SignEnginePendingRequestsTest {
    private val now = System.currentTimeMillis() / 1000
    private val peer = AppMetaData("description", "https://dapp.com", listOf("icon"), "Dapp")
    private val getPending: GetPendingSessionRequests = mockk()
    private val metadata: MetadataStorageRepositoryInterface = mockk { every { getByTopicAndType(any(), AppMetaDataType.PEER) } returns peer }
    private val sessions: SessionStorageRepository = mockk(relaxed = true)

    @Before
    fun setUp() = sessionRequestEventsQueue.clear()

    @After
    fun tearDown() = sessionRequestEventsQueue.clear()

    private fun request(id: Long, topic: String, expiry: Long?) =
        Request(id, Topic(topic), "personal_sign", "eip155:1", "[]", expiry?.let { Expiry(it) }, TransportType.RELAY)

    private fun session(topic: String) = SessionVO(
        topic = Topic(topic), expiry = Expiry(now + 86_400), relayProtocol = "irn", relayData = null,
        selfPublicKey = mockk(relaxed = true), sessionNamespaces = emptyMap(), requiredNamespaces = emptyMap(), optionalNamespaces = emptyMap(),
        isAcknowledged = true, pairingTopic = "pairing", transportType = TransportType.RELAY
    )

    private fun startEngine() {
        val pairing: PairingControllerInterface = mockk(relaxed = true) { every { storedPairingFlow } returns MutableSharedFlow() }
        val proposals: ProposalStorageRepository = mockk(relaxed = true) { coEvery { getExpiredProposals() } returns emptyList() }
        val verifyContexts: VerifyContextStorageRepository = mockk(relaxed = true)
        coEvery { verifyContexts.get(any()) } returns null
        SignEngine(
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), getPending,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            proposals, sessions, pairing, verifyContexts,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), GetSessionsUseCase(metadata, sessions, peer),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true)
        )
    }

    @Test
    fun `startup reads metadata once per session and only restores live requests`() = runBlocking {
        val live = (1L..50L).map { request(it, "live", now + 300) }
        val noExpiry = (101L..150L).map { request(it, "live", null) }
        val expired = (201L..250L).map { request(it, "live", now - 300) }
        val orphaned = (301L..350L).map { request(it, "deleted", now + 300) }
        coEvery { getPending() } returns noExpiry + expired + orphaned + live
        every { sessions.getListOfSessionVOsWithoutMetadata() } returns listOf(session("live"))

        startEngine()
        withTimeout(10_000) { while (sessionRequestEventsQueue.size < live.size) delay(10) }

        assertEquals(live.map { it.id }.toSet(), sessionRequestEventsQueue.map { it.request.request.id }.toSet())
        assertEquals(setOf(peer), sessionRequestEventsQueue.map { it.request.peerAppMetaData }.toSet())
        verify(exactly = 1) { metadata.getByTopicAndType(Topic("live"), AppMetaDataType.PEER) }
        verify(exactly = 0) { metadata.getByTopicAndType(Topic("deleted"), any()) }
    }
}

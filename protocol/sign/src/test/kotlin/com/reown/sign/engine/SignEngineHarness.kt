package com.reown.sign.engine

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.EnumColumnAdapter
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.reown.android.internal.common.JsonRpcResponse
import com.reown.android.internal.common.json_rpc.domain.link_mode.LinkModeJsonRpcInteractorInterface
import com.reown.android.internal.common.model.AppMetaData
import com.reown.android.internal.common.model.Expiry
import com.reown.android.internal.common.model.Namespace
import com.reown.android.internal.common.model.TransportType
import com.reown.android.internal.common.model.Validation
import com.reown.android.internal.common.model.WCRequest
import com.reown.android.internal.common.model.type.EngineEvent
import com.reown.android.internal.common.model.type.RelayJsonRpcInteractorInterface
import com.reown.android.internal.common.storage.metadata.MetadataStorageRepositoryInterface
import com.reown.android.internal.common.storage.verify.VerifyContextStorageRepository
import com.reown.android.pairing.handler.PairingControllerInterface
import com.reown.android.relay.WSSConnectionState
import com.reown.android.verify.domain.ResolveAttestationIdUseCase
import com.reown.android.verify.model.VerifyContext
import com.reown.foundation.common.model.PublicKey
import com.reown.foundation.common.model.Topic
import com.reown.sign.SignDatabase
import com.reown.sign.common.model.Request
import com.reown.sign.common.model.vo.clientsync.session.params.SignParams
import com.reown.sign.common.model.vo.clientsync.session.payload.SessionRequestVO
import com.reown.sign.common.model.vo.sequence.SessionVO
import com.reown.sign.engine.domain.SignEngine
import com.reown.sign.engine.model.EngineDO
import com.reown.sign.engine.model.tvf.TNV
import com.reown.sign.engine.use_case.calls.DisconnectSessionUseCase
import com.reown.sign.engine.use_case.calls.GetSessionsUseCase
import com.reown.sign.engine.use_case.calls.RespondSessionRequestUseCase
import com.reown.sign.engine.use_case.requests.OnSessionDeleteUseCase
import com.reown.sign.engine.use_case.requests.OnSessionRequestUseCase
import com.reown.sign.json_rpc.domain.DeleteRequestByIdUseCase
import com.reown.sign.json_rpc.domain.GetPendingJsonRpcHistoryEntryByIdUseCase
import com.reown.sign.json_rpc.domain.GetPendingSessionRequests
import com.reown.sign.json_rpc.domain.PendingSessionRequestLimiter
import com.reown.sign.storage.data.dao.namespace.NamespaceDao
import com.reown.sign.storage.data.dao.optional_namespaces.OptionalNamespaceDao
import com.reown.sign.storage.data.dao.proposal.ProposalDao
import com.reown.sign.storage.data.dao.proposal_namespace.ProposalNamespaceDao
import com.reown.sign.storage.data.dao.session.SessionDao
import com.reown.sign.storage.data.dao.temp.TempNamespaceDao
import com.reown.sign.storage.proposal.ProposalStorageRepository
import com.reown.sign.storage.sequence.SessionStorageRepository
import com.squareup.moshi.Moshi
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Collections

internal const val CHAIN = "eip155:1"
internal fun nowSec() = System.currentTimeMillis() / 1000

private val listAdapter = object : ColumnAdapter<List<String>, String> {
    override fun decode(databaseValue: String) = databaseValue.split(",").filter { it.isNotEmpty() }
    override fun encode(value: List<String>) = value.joinToString(",")
}
private val mapAdapter = object : ColumnAdapter<Map<String, String>, String> {
    override fun decode(databaseValue: String) = emptyMap<String, String>()
    override fun encode(value: Map<String, String>) = ""
}

/** SignEngine with a real database, request queue and request use cases. The relay, link mode, crypto and JSON-RPC history are fakes. */
internal class SignEngineHarness(defaultRequestExpiryInSeconds: Long = 300) {
    private val db = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).let { driver ->
        SignDatabase.Schema.create(driver)
        SignDatabase(
            driver,
            NamespaceDaoAdapter = NamespaceDao.Adapter(listAdapter, listAdapter, listAdapter, listAdapter),
            OptionalNamespaceDaoAdapter = OptionalNamespaceDao.Adapter(listAdapter, listAdapter, listAdapter),
            ProposalDaoAdapter = ProposalDao.Adapter(listAdapter, mapAdapter, mapAdapter, listAdapter),
            ProposalNamespaceDaoAdapter = ProposalNamespaceDao.Adapter(listAdapter, listAdapter, listAdapter),
            SessionDaoAdapter = SessionDao.Adapter(mapAdapter, EnumColumnAdapter(), mapAdapter),
            TempNamespaceDaoAdapter = TempNamespaceDao.Adapter(listAdapter, listAdapter, listAdapter, listAdapter)
        )
    }
    val requestQueue = SessionRequestQueue(defaultRequestExpiryInSeconds)
    val sessions = SessionStorageRepository(
        db.sessionDaoQueries, db.namespaceDaoQueries, db.proposalNamespaceDaoQueries, db.optionalNamespaceDaoQueries, db.tempNamespaceDaoQueries, requestQueue
    )
    val proposals = ProposalStorageRepository(
        db.proposalDaoQueries, db.proposalNamespaceDaoQueries, db.optionalNamespaceDaoQueries, Moshi.Builder().build()
    )

    /** Fake JSON-RPC history: requests with no response yet, in arrival order. */
    val pending: MutableMap<Long, Request<SignParams.SessionRequestParams>> = Collections.synchronizedMap(LinkedHashMap())

    var peerMetaData = AppMetaData("d", "https://dapp", emptyList(), "dapp")
    val metadata = mockk<MetadataStorageRepositoryInterface>(relaxed = true) { every { getByTopicAndType(any(), any()) } answers { peerMetaData } }
    val verifyContexts = mockk<VerifyContextStorageRepository>(relaxed = true) { coEvery { this@mockk.get(any<Long>()) } returns null }
    val onResubscribe = MutableSharedFlow<Any?>()
    val relayRequests = MutableSharedFlow<WCRequest>()
    val wss = MutableStateFlow<WSSConnectionState>(WSSConnectionState.Disconnected.ConnectionClosed())
    val storedPairings = MutableSharedFlow<Pair<Topic, MutableList<String>>>()

    /** Set to keep the stored requests from being read until completed. */
    var historyGate: CompletableDeferred<Unit>? = null

    /** Set to make reading the stored requests fail. */
    var historyError: Throwable? = null

    /** The ids of the requests that arrive when the session has reached the limits. */
    val idsOverLimits = mutableSetOf<Long>()

    /** Set to make the relay refuse responses. */
    var publishError: Throwable? = null

    /** Set to hold relay acks for responses. */
    var holdAcks = false
    val heldAcks = mutableListOf<() -> Unit>()

    val relay = mockk<RelayJsonRpcInteractorInterface>(relaxed = true) {
        every { this@mockk.onResubscribe } returns this@SignEngineHarness.onResubscribe
        every { clientSyncJsonRpc } returns relayRequests
        every { peerResponse } returns MutableSharedFlow()
        every { internalErrors } returns MutableSharedFlow()
        every { wssConnectionState } returns wss
        every { publishJsonRpcResponse(any(), any(), any(), any(), any(), any(), any()) } answers {
            val id = thirdArg<JsonRpcResponse>().id
            val onSuccess = arg<() -> Unit>(3)
            val ack = { pending.remove(id); onSuccess() }
            val error = publishError
            if (error != null) arg<(Throwable) -> Unit>(4)(error) else if (holdAcks) heldAcks.add(ack) else ack()
        }
    }
    val linkMode = mockk<LinkModeJsonRpcInteractorInterface>(relaxed = true) {
        every { clientSyncJsonRpc } returns MutableSharedFlow()
        every { peerResponse } returns MutableSharedFlow()
        every { internalErrors } returns MutableSharedFlow()
    }
    private val resolveAttestation = mockk<ResolveAttestationIdUseCase> {
        every { this@mockk.invoke(any(), any(), any(), any(), any()) } answers {
            lastArg<(VerifyContext) -> Unit>().invoke(VerifyContext(firstArg<WCRequest>().id, "", Validation.UNKNOWN, "", null))
        }
    }
    val pairingController = mockk<PairingControllerInterface>(relaxed = true) {
        every { storedPairingFlow } returns storedPairings
        every { findWrongMethodsFlow } returns MutableSharedFlow()
    }
    private val getPendingById = mockk<GetPendingJsonRpcHistoryEntryByIdUseCase> { every { this@mockk.invoke(any()) } answers { pending[firstArg()] } }
    val deleteRequestById = mockk<DeleteRequestByIdUseCase> { coEvery { this@mockk.invoke(any()) } answers { pending.remove(firstArg<Long>()); Unit } }
    private val getPending = mockk<GetPendingSessionRequests> {
        every { this@mockk.invoke() } answers {
            historyError?.let { throw it }
            pending.values.toList().asSequence().map { Request(it.id, it.topic, it.method, it.chainId, it.params.request.params, it.expiry, it.transportType) }
        }
    }

    private val limiter = mockk<PendingSessionRequestLimiter> {
        coEvery { cleanUp() } coAnswers { historyGate?.await() }
        coEvery { deleteIfOverLimits(any()) } answers { (firstArg<WCRequest>().id in idsOverLimits).also { if (it) pending.remove(firstArg<WCRequest>().id) } }
    }

    val onSessionRequest = OnSessionRequestUseCase(relay, sessions, metadata, resolveAttestation, mockk(relaxed = true), "client", requestQueue, limiter, mockk(relaxed = true))
    val onSessionDelete = OnSessionDeleteUseCase(relay, sessions, mockk(relaxed = true), requestQueue, mockk(relaxed = true))
    val respond = RespondSessionRequestUseCase(
        relay, sessions, getPendingById, linkMode, mockk(relaxed = true), verifyContexts, metadata, mockk(relaxed = true), "client",
        mockk<TNV> { every { collect(any(), any(), any()) } returns Triple(emptyList(), null, CHAIN); every { collectTxHashes(any(), any(), any()) } returns null },
        requestQueue
    )
    val disconnect = DisconnectSessionUseCase(relay, sessions, mockk(relaxed = true), mockk(relaxed = true))
    val getSessions = GetSessionsUseCase(metadata, sessions, peerMetaData)

    private fun noEvents(): MutableSharedFlow<EngineEvent> = MutableSharedFlow()

    fun engine(): SignEngine = SignEngine(
        relay, mockk(relaxed = true), mockk(relaxed = true), getPending, limiter,
        mockk(relaxed = true) { coEvery { getPendingAuthenticateRequests() } returns emptyList() },
        deleteRequestById, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true) { every { getAndRemove(any()) } returns null },
        proposals, sessions, pairingController, verifyContexts,
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true) { every { errors } returns MutableSharedFlow(); every { requestEvents } returns MutableSharedFlow() },
        respond, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        getSessions, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true) { every { events } returns noEvents() },
        onSessionRequest, onSessionDelete,
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true),
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true) { every { events } returns noEvents() },
        mockk(relaxed = true), mockk(relaxed = true), linkMode, requestQueue, mockk(relaxed = true)
    )

    fun addSession(topic: String, acknowledged: Boolean = true, transport: TransportType = TransportType.RELAY, controller: String? = "self") = sessions.insertSession(
        SessionVO(
            topic = Topic(topic), expiry = Expiry(nowSec() + 86_400), relayProtocol = "irn", relayData = null,
            controllerKey = controller?.let { PublicKey(it) }, selfPublicKey = PublicKey("self"), peerPublicKey = PublicKey("peer"),
            sessionNamespaces = mapOf("eip155" to Namespace.Session(listOf(CHAIN), listOf("$CHAIN:0xabc"), listOf("personal_sign"), listOf("chainChanged"))),
            requiredNamespaces = emptyMap(), optionalNamespaces = emptyMap(), isAcknowledged = acknowledged, pairingTopic = "pairing", transportType = transport
        ), topic.hashCode().toLong()
    )

    fun store(
        id: Long, topic: String, expiry: Long? = nowSec() + 300, method: String = "personal_sign", chainId: String = CHAIN, params: String = "[]"
    ): SignParams.SessionRequestParams {
        val requestParams = SignParams.SessionRequestParams(SessionRequestVO(method, params, expiry), chainId)
        pending[id] = Request(id, Topic(topic), method, chainId, requestParams, expiry?.let { Expiry(it) }, TransportType.RELAY)
        return requestParams
    }

    /** A request arrives from the relay. */
    suspend fun arrive(id: Long, topic: String, expiry: Long? = nowSec() + 300) {
        val params = store(id, topic, expiry)
        onSessionRequest(WCRequest(Topic(topic), id, "wc_sessionRequest", params, transportType = TransportType.RELAY), params)
    }

    suspend fun respondTo(id: Long, topic: String, onFailure: (Throwable) -> Unit = {}, onSuccess: () -> Unit = {}) =
        respond.respondSessionRequest(topic, JsonRpcResponse.JsonRpcResult(id, "2.0", "0xsig"), onSuccess, onFailure)
}

/** The requests that a wallet shows when it ignores a repeated id. */
internal fun List<Long>.withoutRepeats() = filterIndexed { index, id -> index == 0 || id != this[index - 1] }

internal fun List<EngineEvent>.requestIds() = filterIsInstance<EngineDO.SessionRequestEvent>().map { it.request.request.id }

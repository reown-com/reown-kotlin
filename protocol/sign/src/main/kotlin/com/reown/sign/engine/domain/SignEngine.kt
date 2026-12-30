@file:JvmSynthetic

package com.reown.sign.engine.domain

import com.reown.android.internal.common.crypto.kmr.KeyManagementRepository
import com.reown.android.internal.common.json_rpc.domain.link_mode.LinkModeJsonRpcInteractorInterface
import com.reown.android.internal.common.model.SDKError
import com.reown.android.internal.common.model.TransportType
import com.reown.android.internal.common.model.Validation
import com.reown.android.internal.common.model.type.EngineEvent
import com.reown.android.internal.common.model.type.RelayJsonRpcInteractorInterface
import com.reown.android.internal.common.scope
import com.reown.android.internal.common.storage.verify.VerifyContextStorageRepository
import com.reown.android.internal.utils.CoreValidator.isExpired
import com.reown.android.pairing.handler.PairingControllerInterface
import com.reown.android.pulse.domain.InsertTelemetryEventUseCase
import com.reown.android.pulse.model.EventType
import com.reown.android.pulse.model.Trace
import com.reown.android.pulse.model.properties.Properties
import com.reown.android.pulse.model.properties.Props
import com.reown.android.push.notifications.DecryptMessageUseCaseInterface
import com.reown.android.relay.WSSConnectionState
import com.reown.android.verify.model.VerifyContext
import com.reown.foundation.common.model.Topic
import com.reown.foundation.util.Logger
import com.reown.sign.common.model.vo.clientsync.session.params.SignParams
import com.reown.sign.engine.SessionRequestQueue
import com.reown.sign.common.model.Request
import com.reown.sign.common.model.vo.sequence.SessionVO
import com.reown.sign.common.validator.SignValidator
import com.reown.sign.engine.model.EngineDO
import com.reown.sign.engine.model.mapper.toEngineDO
import com.reown.sign.engine.model.mapper.toExpiredProposal
import com.reown.sign.engine.model.mapper.toExpiredSessionRequest
import com.reown.sign.engine.model.mapper.toSessionRequest
import com.reown.sign.engine.use_case.calls.ApproveSessionAuthenticateUseCaseInterface
import com.reown.sign.engine.use_case.calls.ApproveSessionUseCaseInterface
import com.reown.sign.engine.use_case.calls.DisconnectSessionUseCaseInterface
import com.reown.sign.engine.use_case.calls.EmitEventUseCaseInterface
import com.reown.sign.engine.use_case.calls.ExtendSessionUseCaseInterface
import com.reown.sign.engine.use_case.calls.FormatAuthenticateMessageUseCaseInterface
import com.reown.sign.engine.use_case.calls.GetListOfVerifyContextsUseCaseInterface
import com.reown.sign.engine.use_case.calls.GetPairingsUseCaseInterface
import com.reown.sign.engine.use_case.calls.GetPendingAuthenticateRequestUseCaseInterface
import com.reown.sign.engine.use_case.calls.GetSessionProposalsUseCaseInterface
import com.reown.sign.engine.use_case.calls.GetSessionsUseCaseInterface
import com.reown.sign.engine.use_case.calls.GetVerifyContextByIdUseCaseInterface
import com.reown.sign.engine.use_case.calls.PairUseCaseInterface
import com.reown.sign.engine.use_case.calls.PingUseCaseInterface
import com.reown.sign.engine.use_case.calls.ProposeSessionUseCaseInterface
import com.reown.sign.engine.use_case.calls.ReconcileOrphanSubscriptionsUseCase
import com.reown.sign.engine.use_case.calls.RejectSessionAuthenticateUseCaseInterface
import com.reown.sign.engine.use_case.calls.RejectSessionUseCaseInterface
import com.reown.sign.engine.use_case.calls.RespondSessionRequestUseCaseInterface
import com.reown.sign.engine.use_case.calls.SessionAuthenticateUseCaseInterface
import com.reown.sign.engine.use_case.calls.SessionRequestUseCaseInterface
import com.reown.sign.engine.use_case.calls.SessionUpdateUseCaseInterface
import com.reown.sign.engine.use_case.requests.OnPingUseCase
import com.reown.sign.engine.use_case.requests.OnSessionAuthenticateUseCase
import com.reown.sign.engine.use_case.requests.OnSessionDeleteUseCase
import com.reown.sign.engine.use_case.requests.OnSessionEventUseCase
import com.reown.sign.engine.use_case.requests.OnSessionExtendUseCase
import com.reown.sign.engine.use_case.requests.OnSessionProposalUseCase
import com.reown.sign.engine.use_case.requests.OnSessionRequestUseCase
import com.reown.sign.engine.use_case.requests.OnSessionSettleUseCase
import com.reown.sign.engine.use_case.requests.OnSessionUpdateUseCase
import com.reown.sign.engine.use_case.responses.OnSessionAuthenticateResponseUseCase
import com.reown.sign.engine.use_case.responses.OnSessionProposalResponseUseCase
import com.reown.sign.engine.use_case.responses.OnSessionRequestResponseUseCase
import com.reown.sign.engine.use_case.responses.OnSessionSettleResponseUseCase
import com.reown.sign.engine.use_case.responses.OnSessionUpdateResponseUseCase
import com.reown.sign.json_rpc.domain.DeleteRequestByIdUseCase
import com.reown.sign.json_rpc.domain.GetPendingRequestsUseCaseByTopicInterface
import com.reown.sign.json_rpc.domain.GetPendingSessionRequestByTopicUseCaseInterface
import com.reown.sign.json_rpc.domain.GetPendingSessionRequests
import com.reown.sign.json_rpc.domain.PendingSessionRequestLimiter
import com.reown.sign.json_rpc.model.JsonRpcMethod
import com.reown.sign.storage.authenticate.AuthenticateResponseTopicRepository
import com.reown.sign.storage.pending_session.PendingSessionTopicRepository
import com.reown.sign.storage.proposal.ProposalStorageRepository
import com.reown.sign.storage.sequence.SessionStorageRepository
import com.reown.utils.Empty
import com.reown.utils.isSequenceValid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

internal class SignEngine(
    private val jsonRpcInteractor: RelayJsonRpcInteractorInterface,
    private val getPendingRequestsByTopicUseCase: GetPendingRequestsUseCaseByTopicInterface,
    private val getPendingSessionRequestByTopicUseCase: GetPendingSessionRequestByTopicUseCaseInterface,
    private val getPendingSessionRequests: GetPendingSessionRequests,
    private val pendingSessionRequestLimiter: PendingSessionRequestLimiter,
    private val getPendingAuthenticateRequestUseCase: GetPendingAuthenticateRequestUseCaseInterface,
    private val deleteRequestByIdUseCase: DeleteRequestByIdUseCase,
    private val crypto: KeyManagementRepository,
    private val authenticateResponseTopicRepository: AuthenticateResponseTopicRepository,
    private val pendingSessionTopicRepository: PendingSessionTopicRepository,
    private val proposalStorageRepository: ProposalStorageRepository,
    private val sessionStorageRepository: SessionStorageRepository,
    private val pairingController: PairingControllerInterface,
    private val verifyContextStorageRepository: VerifyContextStorageRepository,
    private val proposeSessionUseCase: ProposeSessionUseCaseInterface,
    private val authenticateSessionUseCase: SessionAuthenticateUseCaseInterface,
    private val pairUseCase: PairUseCaseInterface,
    private val rejectSessionUseCase: RejectSessionUseCaseInterface,
    private val approveSessionUseCase: ApproveSessionUseCaseInterface,
    private val approveSessionAuthenticateUseCase: ApproveSessionAuthenticateUseCaseInterface,
    private val rejectSessionAuthenticateUseCase: RejectSessionAuthenticateUseCaseInterface,
    private val sessionUpdateUseCase: SessionUpdateUseCaseInterface,
    private val sessionRequestUseCase: SessionRequestUseCaseInterface,
    private val respondSessionRequestUseCase: RespondSessionRequestUseCaseInterface,
    private val pingUseCase: PingUseCaseInterface,
    private val formatAuthenticateMessageUseCase: FormatAuthenticateMessageUseCaseInterface,
    private val emitEventUseCase: EmitEventUseCaseInterface,
    private val extendSessionUseCase: ExtendSessionUseCaseInterface,
    private val disconnectSessionUseCase: DisconnectSessionUseCaseInterface,
    private val decryptMessageUseCase: DecryptMessageUseCaseInterface,
    private val getSessionsUseCase: GetSessionsUseCaseInterface,
    private val getPairingsUseCase: GetPairingsUseCaseInterface,
    private val getSessionProposalsUseCase: GetSessionProposalsUseCaseInterface,
    private val getVerifyContextByIdUseCase: GetVerifyContextByIdUseCaseInterface,
    private val getListOfVerifyContextsUseCase: GetListOfVerifyContextsUseCaseInterface,
    private val onSessionProposeUse: OnSessionProposalUseCase,
    private val onAuthenticateSessionUseCase: OnSessionAuthenticateUseCase,
    private val onSessionSettleUseCase: OnSessionSettleUseCase,
    private val onSessionRequestUseCase: OnSessionRequestUseCase,
    private val onSessionDeleteUseCase: OnSessionDeleteUseCase,
    private val onSessionEventUseCase: OnSessionEventUseCase,
    private val onSessionUpdateUseCase: OnSessionUpdateUseCase,
    private val onSessionExtendUseCase: OnSessionExtendUseCase,
    private val onPingUseCase: OnPingUseCase,
    private val onSessionProposalResponseUseCase: OnSessionProposalResponseUseCase,
    private val onSessionAuthenticateResponseUseCase: OnSessionAuthenticateResponseUseCase,
    private val onSessionSettleResponseUseCase: OnSessionSettleResponseUseCase,
    private val onSessionUpdateResponseUseCase: OnSessionUpdateResponseUseCase,
    private val onSessionRequestResponseUseCase: OnSessionRequestResponseUseCase,
    private val reconcileOrphanSubscriptionsUseCase: ReconcileOrphanSubscriptionsUseCase,
    private val insertEventUseCase: InsertTelemetryEventUseCase,
    private val linkModeJsonRpcInteractor: LinkModeJsonRpcInteractorInterface,
    private val sessionRequestQueue: SessionRequestQueue,
    private val logger: Logger
) : ProposeSessionUseCaseInterface by proposeSessionUseCase,
    SessionAuthenticateUseCaseInterface by authenticateSessionUseCase,
    PairUseCaseInterface by pairUseCase,
    RejectSessionUseCaseInterface by rejectSessionUseCase,
    ApproveSessionUseCaseInterface by approveSessionUseCase,
    ApproveSessionAuthenticateUseCaseInterface by approveSessionAuthenticateUseCase,
    RejectSessionAuthenticateUseCaseInterface by rejectSessionAuthenticateUseCase,
    SessionUpdateUseCaseInterface by sessionUpdateUseCase,
    SessionRequestUseCaseInterface by sessionRequestUseCase,
    RespondSessionRequestUseCaseInterface by respondSessionRequestUseCase,
    PingUseCaseInterface by pingUseCase,
    FormatAuthenticateMessageUseCaseInterface by formatAuthenticateMessageUseCase,
    EmitEventUseCaseInterface by emitEventUseCase,
    ExtendSessionUseCaseInterface by extendSessionUseCase,
    DisconnectSessionUseCaseInterface by disconnectSessionUseCase,
    DecryptMessageUseCaseInterface by decryptMessageUseCase,
    GetSessionsUseCaseInterface by getSessionsUseCase,
    GetPairingsUseCaseInterface by getPairingsUseCase,
    GetPendingRequestsUseCaseByTopicInterface by getPendingRequestsByTopicUseCase,
    GetPendingAuthenticateRequestUseCaseInterface by getPendingAuthenticateRequestUseCase,
    GetPendingSessionRequestByTopicUseCaseInterface by getPendingSessionRequestByTopicUseCase,
    GetSessionProposalsUseCaseInterface by getSessionProposalsUseCase,
    GetVerifyContextByIdUseCaseInterface by getVerifyContextByIdUseCase,
    GetListOfVerifyContextsUseCaseInterface by getListOfVerifyContextsUseCase,
    LinkModeJsonRpcInteractorInterface by linkModeJsonRpcInteractor {
    private var jsonRpcRequestsJob: Job? = null
    private var jsonRpcResponsesJob: Job? = null

    private var internalErrorsJob: Job? = null
    private var signEventsJob: Job? = null

    private var envelopeRequestsJob: Job? = null
    private var envelopeResponsesJob: Job? = null

    private val _engineEvent: MutableSharedFlow<EngineEvent> = MutableSharedFlow()
    val engineEvent: SharedFlow<EngineEvent> = _engineEvent.asSharedFlow()
    val wssConnection: StateFlow<WSSConnectionState> = jsonRpcInteractor.wssConnectionState

    init {
        pairingController.register(
            JsonRpcMethod.WC_SESSION_PROPOSE,
            JsonRpcMethod.WC_SESSION_AUTHENTICATE,
            JsonRpcMethod.WC_SESSION_SETTLE,
            JsonRpcMethod.WC_SESSION_REQUEST,
            JsonRpcMethod.WC_SESSION_EVENT,
            JsonRpcMethod.WC_SESSION_DELETE,
            JsonRpcMethod.WC_SESSION_EXTEND,
            JsonRpcMethod.WC_SESSION_PING,
            JsonRpcMethod.WC_SESSION_UPDATE
        )
        setupSequenceExpiration()
        restorePendingSessionRequests()
        emitReceivedPendingRequestsWhilePairingOnTheSameURL()
        sessionProposalExpiryWatcher()
        sessionRequestsExpiryWatcher()
    }

    /** To be called when a wallet delegate is collecting [engineEvent], which has no replay: session requests are not delivered before that. */
    fun onWalletListening() = sessionRequestQueue.onWalletListening()

    fun setup() {
        handleLinkModeRequests()
        handleLinkModeResponses()

        if (signEventsJob == null) {
            signEventsJob = collectSignEvents()
        }

        if (internalErrorsJob == null) {
            internalErrorsJob = collectInternalErrors()
        }

        handleRelayRequestsAndResponses()
    }

    private fun handleRelayRequestsAndResponses() {
        jsonRpcInteractor.onResubscribe
            .onEach {
                scope.launch {
                    supervisorScope {
                        launch(Dispatchers.IO) {
                            resubscribeToSession()
                            resubscribeToPendingAuthenticateTopics()
                            reconcileOrphanSubscriptions()
                        }
                    }

                    if (jsonRpcRequestsJob == null) {
                        jsonRpcRequestsJob = collectJsonRpcRequests()
                    }

                    if (jsonRpcResponsesJob == null) {
                        jsonRpcResponsesJob = collectJsonRpcResponses()
                    }
                }
            }.launchIn(scope)
    }

    private fun handleLinkModeResponses() {
        if (envelopeResponsesJob == null) {
            envelopeResponsesJob = linkModeJsonRpcInteractor.peerResponse
                .filter { request -> request.params is SignParams }
                .onEach { response ->
                    when (val params = response.params) {
                        is SignParams.SessionAuthenticateParams -> onSessionAuthenticateResponseUseCase(response, params)
                        is SignParams.SessionRequestParams -> onSessionRequestResponseUseCase(response, params)
                    }
                }.launchIn(scope)
        }
    }

    private fun handleLinkModeRequests() {
        if (envelopeRequestsJob == null) {
            envelopeRequestsJob = linkModeJsonRpcInteractor.clientSyncJsonRpc
                .filter { request -> request.params is SignParams }
                .onEach { request ->
                    when (val requestParams = request.params) {
                        is SignParams.SessionAuthenticateParams -> onAuthenticateSessionUseCase(request, requestParams)
                        is SignParams.SessionRequestParams -> onSessionRequestUseCase(request, requestParams)
                    }
                }.launchIn(scope)
        }
    }

    private fun collectJsonRpcRequests(): Job =
        jsonRpcInteractor.clientSyncJsonRpc
            .filter { request -> request.params is SignParams }
            .onEach { request ->
                when (val requestParams = request.params) {
                    is SignParams.SessionProposeParams -> onSessionProposeUse(request, requestParams)
                    is SignParams.SessionAuthenticateParams -> onAuthenticateSessionUseCase(request, requestParams)
                    is SignParams.SessionSettleParams -> onSessionSettleUseCase(request, requestParams)
                    is SignParams.SessionRequestParams -> onSessionRequestUseCase(request, requestParams)
                    is SignParams.DeleteParams -> onSessionDeleteUseCase(request, requestParams)
                    is SignParams.EventParams -> onSessionEventUseCase(request, requestParams)
                    is SignParams.UpdateNamespacesParams -> onSessionUpdateUseCase(request, requestParams)
                    is SignParams.ExtendParams -> onSessionExtendUseCase(request, requestParams)
                    is SignParams.PingParams -> onPingUseCase(request)
                }
            }.launchIn(scope)

    private fun collectJsonRpcResponses(): Job =
        jsonRpcInteractor.peerResponse
            .filter { request -> request.params is SignParams }
            .onEach { response ->
                when (val params = response.params) {
                    is SignParams.SessionProposeParams -> onSessionProposalResponseUseCase(response, params)
                    is SignParams.SessionAuthenticateParams -> onSessionAuthenticateResponseUseCase(response, params)
                    is SignParams.SessionSettleParams -> onSessionSettleResponseUseCase(response)
                    is SignParams.UpdateNamespacesParams -> onSessionUpdateResponseUseCase(response)
                    is SignParams.SessionRequestParams -> onSessionRequestResponseUseCase(response, params)
                }
            }.launchIn(scope)

    private fun collectInternalErrors(): Job =
        merge(
            jsonRpcInteractor.internalErrors,
            linkModeJsonRpcInteractor.internalErrors,
            pairingController.findWrongMethodsFlow,
            sessionRequestUseCase.errors
        )
            .onEach { exception -> _engineEvent.emit(exception) }
            .launchIn(scope)

    private fun collectSignEvents(): Job =
        merge(
            sessionRequestQueue.events,
            onSessionRequestUseCase.events,
            onSessionDeleteUseCase.events,
            onSessionProposeUse.events,
            onAuthenticateSessionUseCase.events,
            onSessionEventUseCase.events,
            onSessionSettleUseCase.events,
            onSessionUpdateUseCase.events,
            onSessionExtendUseCase.events,
            onSessionProposalResponseUseCase.events,
            onSessionSettleResponseUseCase.events,
            onSessionUpdateResponseUseCase.events,
            onSessionRequestResponseUseCase.events,
            onSessionAuthenticateResponseUseCase.events,
            sessionRequestUseCase.requestEvents
        )
            .onEach { event -> _engineEvent.emit(event) }
            .launchIn(scope)

    private fun resubscribeToSession() {
        try {
            val (listOfExpiredSession, listOfValidSessions) =
                sessionStorageRepository.getListOfSessionVOsWithoutMetadata().partition { session -> !session.expiry.isSequenceValid() }

            listOfExpiredSession
                .map { session -> session.topic }
                .onEach { sessionTopic ->
                    runCatching { crypto.removeKeys(sessionTopic.value) }.onFailure { logger.error(it) }
                    sessionStorageRepository.deleteSession(sessionTopic)
                }

            val validSessionTopics = listOfValidSessions.map { it.topic.value }
            jsonRpcInteractor.batchSubscribe(
                validSessionTopics,
                onFailure = { error -> scope.launch { _engineEvent.emit(SDKError(error)) } })
        } catch (e: Exception) {
            scope.launch { _engineEvent.emit(SDKError(e)) }
        }
    }

    private suspend fun resubscribeToPendingAuthenticateTopics() {
        try {
            val responseTopics = authenticateResponseTopicRepository.getResponseTopics()
            jsonRpcInteractor.batchSubscribe(responseTopics) { error -> scope.launch { _engineEvent.emit(SDKError(error)) } }
        } catch (e: Exception) {
            scope.launch { _engineEvent.emit(SDKError(e)) }
        }
    }

    private suspend fun reconcileOrphanSubscriptions() {
        reconcileOrphanSubscriptionsUseCase.reconcile()
    }

    private fun setupSequenceExpiration() {
        try {
            sessionStorageRepository.onSessionExpired = { sessionTopic ->
                runCatching { crypto.removeKeys(sessionTopic.value) }.onFailure { logger.error(it) }
                jsonRpcInteractor.unsubscribe(sessionTopic,
                    onFailure = { logger.error("Failed to unsubscribe expired session topic: $it") }
                )
            }
        } catch (e: Exception) {
            scope.launch { _engineEvent.emit(SDKError(e)) }
        }
    }

    private fun restorePendingSessionRequests() = scope.launch {
        runCatching { pendingSessionRequestLimiter.cleanUp() }.onFailure { error -> logger.error(error) }
        val pendingRequests = runCatching {
            val settledSessions = getSessionsUseCase.getListOfSettledSessions().associateBy { session -> session.topic }
            val storedSessions = sessionStorageRepository.getListOfSessionVOsWithoutMetadata().associateBy { session -> session.topic }
            var restoredLength = 0L
            getPendingSessionRequests()
                .filter { request -> request.topic in settledSessions && request.expiry?.isExpired() != true }
                .filter { request -> storedSessions[request.topic]?.let { request.isForWallet(it) } == true }
                // Limits what many sessions can add up to. The remaining requests stay stored for the next launch.
                .takeWhile { request ->
                    restoredLength += request.params.length
                    restoredLength <= RESTORED_REQUESTS_MAX_LENGTH
                }
                .toList()
                .mapNotNull { request ->
                    // The requests of a session share its metadata, so it is loaded once per session.
                    val peerMetadata = (settledSessions[request.topic] ?: return@mapNotNull null).peerAppMetaData
                    val verifyContext = runCatching { verifyContextStorageRepository.get(request.id) }.onFailure { logger.error(it) }.getOrNull()
                        ?: VerifyContext(request.id, String.Empty, Validation.UNKNOWN, String.Empty, null)
                    EngineDO.SessionRequestEvent(request.toSessionRequest(peerMetadata), verifyContext.toEngineDO())
                }
        }.onFailure { error -> logger.error(error) }

        sessionRequestQueue.restore(pendingRequests.getOrDefault(emptyList()))
    }

    /**
     * The history also stores the requests that this client sent as a dapp, and the ones that it rejected when they arrived but could not answer.
     * None of them must reach the wallet.
     */
    private fun Request<String>.isForWallet(session: SessionVO): Boolean {
        if (session.isPeerController) return false
        SignValidator.validateSessionRequest(EngineDO.Request(topic.value, method, params, chainId.orEmpty())) { return false }
        SignValidator.validateChainIdWithMethodAuthorisation(chainId.orEmpty(), method, session.sessionNamespaces) { return false }
        return true
    }

    private fun sessionProposalExpiryWatcher() {
        repeatableFlow()
            .onEach {
                try {
                    proposalStorageRepository
                        .getProposals()
                        .onEach { proposal ->
                            proposal.expiry?.let {
                                if (it.isExpired()) {
                                    val pendingSessionTopic = pendingSessionTopicRepository.getAndRemove(proposal.proposerPublicKey)
                                    if (pendingSessionTopic != null) {
                                        runCatching { crypto.removeKeys(pendingSessionTopic) }.onFailure { logger.error(it) }
                                        jsonRpcInteractor.unsubscribe(Topic(pendingSessionTopic),
                                            onFailure = { logger.error("Failed to unsubscribe pending session topic: $it") }
                                        )
                                    }
                                    proposalStorageRepository.deleteProposal(proposal.proposerPublicKey)
                                    deleteRequestByIdUseCase(proposal.requestId)
                                    _engineEvent.emit(proposal.toExpiredProposal())
                                }
                            }
                        }
                } catch (e: Exception) {
                    logger.error(e)
                }
            }.launchIn(scope)
    }

    private fun sessionRequestsExpiryWatcher() {
        repeatableFlow()
            .onEach {
                try {
                    val storedIds = mutableSetOf<Long>()
                    getPendingSessionRequests()
                        .forEach { pendingRequest ->
                            storedIds.add(pendingRequest.id)
                            (pendingRequest.expiry ?: sessionRequestQueue.expiryOf(pendingRequest.id))?.let {
                                if (it.isExpired()) {
                                    deleteRequestByIdUseCase(pendingRequest.id)
                                    _engineEvent.emit(pendingRequest.toExpiredSessionRequest())
                                    sessionRequestQueue.onExpired(pendingRequest.id)
                                }
                            }
                        }
                    sessionRequestQueue.removeExpired(stillStored = storedIds)
                } catch (e: Exception) {
                    logger.error(e)
                }
            }.launchIn(scope)
    }

    private fun emitReceivedPendingRequestsWhilePairingOnTheSameURL() {
        pairingController.storedPairingFlow
            .onEach { (pairingTopic, trace) ->
                try {
                    val pendingAuthenticateRequests =
                        getPendingAuthenticateRequestUseCase.getPendingAuthenticateRequests().filter { request -> request.topic == pairingTopic }
                    if (pendingAuthenticateRequests.isNotEmpty()) {
                        pendingAuthenticateRequests.forEach { request ->
                            val context = verifyContextStorageRepository.get(request.id) ?: VerifyContext(
                                request.id,
                                String.Empty,
                                Validation.UNKNOWN,
                                String.Empty,
                                null
                            )
                            val sessionAuthenticateEvent = EngineDO.SessionAuthenticateEvent(
                                request.id,
                                request.topic.value,
                                request.params.authPayload.toEngineDO(),
                                request.params.requester.toEngineDO(),
                                request.params.expiryTimestamp,
                                context.toEngineDO(),
                                request.transportType ?: TransportType.RELAY
                            )
                            logger.log("Emitting pending authenticate request from active pairing: $sessionAuthenticateEvent")
                            scope.launch { _engineEvent.emit(sessionAuthenticateEvent) }
                        }
                    } else {
                        val proposal = proposalStorageRepository.getProposalByTopic(pairingTopic.value)
                        if (proposal.expiry?.isExpired() == true) {
                            insertEventUseCase(
                                Props(
                                    type = EventType.Error.PROPOSAL_EXPIRED,
                                    properties = Properties(trace = trace, topic = pairingTopic.value)
                                )
                            )
                            proposalStorageRepository.deleteProposal(proposal.proposerPublicKey)
                            scope.launch { _engineEvent.emit(proposal.toExpiredProposal()) }
                        } else {
                            val context = verifyContextStorageRepository.get(proposal.requestId) ?: VerifyContext(
                                proposal.requestId,
                                String.Empty,
                                Validation.UNKNOWN,
                                String.Empty,
                                null
                            )
                            val sessionProposalEvent = EngineDO.SessionProposalEvent(proposal = proposal.toEngineDO(), context = context.toEngineDO())
                            logger.log("Emitting session proposal from active pairing: $sessionProposalEvent")
                            trace.add(Trace.Pairing.EMIT_SESSION_PROPOSAL)
                            scope.launch { _engineEvent.emit(sessionProposalEvent) }
                        }
                    }
                } catch (e: Exception) {
                    logger.log("No proposal or pending session authenticate request for pairing topic: $e")
                    scope.launch { _engineEvent.emit(SDKError(Throwable("No proposal or pending session authenticate request for pairing topic: $e"))) }
                }
            }.launchIn(scope)
    }

    private fun repeatableFlow() = flow {
        while (true) {
            emit(Unit)
            delay(WATCHER_INTERVAL)
        }
    }

    companion object {
        private const val WATCHER_INTERVAL = 30000L //30s
        private const val RESTORED_REQUESTS_MAX_LENGTH = 20L * 1024 * 1024 // characters of the params of all the restored requests
    }
}
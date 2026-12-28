package com.reown.sign.engine.use_case.calls

import com.reown.android.internal.common.JsonRpcResponse
import com.reown.android.internal.common.exception.CannotFindSequenceForTopic
import com.reown.android.internal.common.exception.RequestExpiredException
import com.reown.android.internal.common.json_rpc.domain.link_mode.LinkModeJsonRpcInteractorInterface
import com.reown.android.internal.common.model.AppMetaDataType
import com.reown.android.internal.common.model.Expiry
import com.reown.android.internal.common.model.IrnParams
import com.reown.android.internal.common.model.Tags
import com.reown.android.internal.common.model.TransportType
import com.reown.android.internal.common.model.type.RelayJsonRpcInteractorInterface
import com.reown.android.internal.common.scope
import com.reown.android.internal.common.storage.metadata.MetadataStorageRepositoryInterface
import com.reown.android.internal.common.storage.verify.VerifyContextStorageRepository
import com.reown.android.internal.utils.CoreValidator.isExpired
import com.reown.android.internal.utils.fiveMinutesInSeconds
import com.reown.android.pulse.domain.InsertEventUseCase
import com.reown.android.pulse.model.Direction
import com.reown.android.pulse.model.EventType
import com.reown.android.pulse.model.properties.Properties
import com.reown.android.pulse.model.properties.Props
import com.reown.foundation.common.model.Topic
import com.reown.foundation.common.model.Ttl
import com.reown.foundation.util.Logger
import com.reown.sign.common.exceptions.NO_SEQUENCE_FOR_TOPIC_MESSAGE
import com.reown.sign.engine.SessionRequestQueue
import com.reown.sign.engine.model.tvf.TNV
import com.reown.sign.json_rpc.domain.GetPendingJsonRpcHistoryEntryByIdUseCase
import com.reown.sign.storage.sequence.SessionStorageRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope

internal class RespondSessionRequestUseCase(
    private val jsonRpcInteractor: RelayJsonRpcInteractorInterface,
    private val sessionStorageRepository: SessionStorageRepository,
    private val getPendingJsonRpcHistoryEntryByIdUseCase: GetPendingJsonRpcHistoryEntryByIdUseCase,
    private val linkModeJsonRpcInteractor: LinkModeJsonRpcInteractorInterface,
    private val logger: Logger,
    private val verifyContextStorageRepository: VerifyContextStorageRepository,
    private val metadataStorageRepository: MetadataStorageRepositoryInterface,
    private val insertEventUseCase: InsertEventUseCase,
    private val clientId: String,
    private val TNV: TNV,
    private val sessionRequestQueue: SessionRequestQueue
) : RespondSessionRequestUseCaseInterface {
    override suspend fun respondSessionRequest(
        topic: String,
        jsonRpcResponse: JsonRpcResponse,
        onSuccess: () -> Unit,
        onFailure: (Throwable) -> Unit,
    ) = supervisorScope {
        val topicWrapper = Topic(topic)
        if (!sessionStorageRepository.isSessionValid(topicWrapper)) {
            logger.error("Request response -  invalid session: $topic, id: ${jsonRpcResponse.id}")
            sessionRequestQueue.onSessionDeleted(topic)
            return@supervisorScope onFailure(CannotFindSequenceForTopic("$NO_SEQUENCE_FOR_TOPIC_MESSAGE$topic"))
        }
        val session = sessionStorageRepository.getSessionWithoutMetadataByTopic(topicWrapper)
            .run {
                val peerAppMetaData = metadataStorageRepository.getByTopicAndType(this.topic, AppMetaDataType.PEER)
                this.copy(peerAppMetaData = peerAppMetaData)
            }

        val pendingRequest = getPendingJsonRpcHistoryEntryByIdUseCase(jsonRpcResponse.id)
        if (pendingRequest == null) {
            logger.error("Request doesn't exist: $topic, id: ${jsonRpcResponse.id}")
            sessionRequestQueue.onExpired(jsonRpcResponse.id)
            return@supervisorScope onFailure(RequestExpiredException("This request has expired, id: ${jsonRpcResponse.id}"))
        }
        pendingRequest.params.expiry?.let {
            if (Expiry(it).isExpired()) {
                logger.error("Request Expired: $topic, id: ${jsonRpcResponse.id}")
                sessionRequestQueue.onExpired(jsonRpcResponse.id)
                return@supervisorScope onFailure(RequestExpiredException("This request has expired, id: ${jsonRpcResponse.id}"))
            }
        }

        if (session.transportType == TransportType.LINK_MODE && session.peerLinkMode == true) {
            if (session.peerAppLink.isNullOrEmpty()) return@supervisorScope onFailure(IllegalStateException("App link is missing"))
            sessionRequestQueue.onAnswering(jsonRpcResponse.id)
            try {
                linkModeJsonRpcInteractor.triggerResponse(Topic(topic), jsonRpcResponse, session.peerAppLink)
            } catch (e: Exception) {
                logger.error("Sending session response over link mode error: $e, id: ${jsonRpcResponse.id}")
                sessionRequestQueue.onAnswerFailed(jsonRpcResponse.id)
                return@supervisorScope onFailure(e)
            }
            onResponseSent(jsonRpcResponse.id, onSuccess)
            insertEventUseCase(
                Props(
                    EventType.SUCCESS,
                    Tags.SESSION_REQUEST_LINK_MODE_RESPONSE.id.toString(),
                    Properties(correlationId = jsonRpcResponse.id, clientId = clientId, direction = Direction.SENT.state)
                )
            )
        } else {
            val tvfData = TNV.collect(pendingRequest.params.rpcMethod, pendingRequest.params.rpcParams, pendingRequest.params.chainId)
            val txHashes = (jsonRpcResponse as? JsonRpcResponse.JsonRpcResult)?.let {
                TNV.collectTxHashes(
                    pendingRequest.params.rpcMethod,
                    it.result.toString(),
                    pendingRequest.params.rpcParams
                )
            }
            val irnParams = IrnParams(
                Tags.SESSION_REQUEST_RESPONSE,
                Ttl(fiveMinutesInSeconds),
                correlationId = jsonRpcResponse.id,
                rpcMethods = tvfData.first,
                contractAddresses = tvfData.second,
                txHashes = txHashes,
                chainId = tvfData.third
            )
            logger.log("Sending session request response on topic: $topic, id: ${jsonRpcResponse.id}")
            sessionRequestQueue.onAnswering(jsonRpcResponse.id)
            jsonRpcInteractor.publishJsonRpcResponse(
                topic = Topic(topic), params = irnParams, response = jsonRpcResponse,
                onSuccess = {
                    logger.log("Session request response sent successfully on topic: $topic, id: ${jsonRpcResponse.id}")
                    onResponseSent(jsonRpcResponse.id, onSuccess)
                },
                onFailure = { error ->
                    logger.error("Sending session response error: $error, id: ${jsonRpcResponse.id}")
                    sessionRequestQueue.onAnswerFailed(jsonRpcResponse.id)
                    onFailure(error)
                }
            )
        }
    }

    private fun onResponseSent(id: Long, onSuccess: () -> Unit) {
        try {
            onSuccess()
        } finally {
            sessionRequestQueue.onAnswered(id) // after onSuccess, so that the wallet is done with this request before it gets the next one
            scope.launch { runCatching { verifyContextStorageRepository.delete(id) }.onFailure { error -> logger.error("Cannot delete the verify context: $error") } }
        }
    }
}

internal interface RespondSessionRequestUseCaseInterface {
    suspend fun respondSessionRequest(
        topic: String,
        jsonRpcResponse: JsonRpcResponse,
        onSuccess: () -> Unit,
        onFailure: (Throwable) -> Unit,
    )
}
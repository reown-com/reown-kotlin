package com.reown.sign.json_rpc.domain

import com.reown.android.internal.common.model.WCRequest
import com.reown.android.internal.common.storage.rpc.JsonRpcHistory
import com.reown.sign.storage.sequence.SessionStorageRepository

/** Keeps the stored session requests of each session within the limits. */
internal class PendingSessionRequestLimiter(
    private val jsonRpcHistory: JsonRpcHistory,
    private val sessionStorageRepository: SessionStorageRepository,
    private val deleteRequestByIdUseCase: DeleteRequestByIdUseCase
) {
    /** Deletes a request that has just arrived if its session had already reached the limits. Returns whether it was deleted. */
    suspend fun deleteIfOverLimits(request: WCRequest): Boolean =
        (request.id in jsonRpcHistory.getPendingSessionRequestIdsOverLimits(request.topic)).also { isOver -> if (isOver) deleteRequestByIdUseCase(request.id) }

    /** Deletes the requests stored by previous versions that are over the limits, and the ones of sessions that no longer exist. */
    suspend fun cleanUp() {
        // The requests are listed before the sessions, so that a session settled in the meantime does not look deleted.
        val requestIdsByTopic = jsonRpcHistory.getPendingSessionRequestIdsByTopic()
        val sessions = sessionStorageRepository.getListOfSessionVOsWithoutMetadata().associateBy { session -> session.topic }

        requestIdsByTopic.forEach { (topic, ids) ->
            val session = sessions[topic]
            when {
                session == null -> ids
                session.isPeerController -> emptyList() // sent by this client as a dapp, and needed to handle the response
                else -> jsonRpcHistory.getPendingSessionRequestIdsOverLimits(topic)
            }.forEach { id -> deleteRequestByIdUseCase(id) }
        }
    }
}

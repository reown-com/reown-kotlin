package com.reown.android.internal.common.storage.rpc

import com.reown.android.internal.common.json_rpc.model.JsonRpcHistoryRecord
import com.reown.android.internal.common.model.TransportType
import com.reown.android.sdk.storage.data.dao.JsonRpcHistoryQueries
import com.reown.foundation.common.model.Topic
import com.reown.foundation.util.Logger

class JsonRpcHistory(
    private val jsonRpcHistoryQueries: JsonRpcHistoryQueries,
    private val logger: Logger,
) {

    fun setRequest(requestId: Long, topic: Topic, method: String, payload: String, transportType: TransportType): Boolean {
        return try {
            if (jsonRpcHistoryQueries.doesJsonRpcNotExist(requestId).executeAsOne()) {
                jsonRpcHistoryQueries.insertOrAbortJsonRpcHistory(requestId, topic.value, method, payload, transportType)
                jsonRpcHistoryQueries.selectLastInsertedRowId().executeAsOne() > 0L
            } else {
                logger.error("Duplicated JsonRpc RequestId: $requestId")
                false
            }
        } catch (e: Exception) {
            logger.error(e)
            false
        }
    }

    fun updateRequestWithResponse(requestId: Long, response: String): JsonRpcHistoryRecord? {
        val record = jsonRpcHistoryQueries.getJsonRpcHistoryRecord(requestId, mapper = ::toRecord).executeAsOneOrNull()
        return if (record != null) {
            updateRecord(record, requestId, response)
        } else {
            logger.log("No JsonRpcRequest matching response")
            null
        }
    }

    private fun updateRecord(record: JsonRpcHistoryRecord, requestId: Long, response: String): JsonRpcHistoryRecord? =
        if (record.response != null) {
            logger.log("Duplicated JsonRpc RequestId: $requestId")
            null
        } else {
            jsonRpcHistoryQueries.updateJsonRpcHistory(response = response, request_id = requestId)
            record
        }

    fun deleteRecordsByTopic(topic: Topic) {
        jsonRpcHistoryQueries.deleteJsonRpcHistory(topic.value)
    }

    fun deleteRecordById(id: Long) {
        jsonRpcHistoryQueries.deleteJsonRpcHistoryByRequestId(id)
    }

    fun getListOfPendingRecords(): List<JsonRpcHistoryRecord> =
        jsonRpcHistoryQueries.getPendingJsonRpcRecords(mapper = ::toRecord).executeAsList()

    /** The pending session requests of all the sessions, oldest first. They are read one by one, so that they are not all in memory at the same time. */
    fun getPendingSessionRequests(): Sequence<JsonRpcHistoryRecord> =
        jsonRpcHistoryQueries.getPendingSessionRequestIds().executeAsList().asSequence()
            .mapNotNull { (id, _) -> getPendingRecordById(id) }

    /** The pending session requests of [topic] that are within [PendingSessionRequestLimits], oldest first. */
    fun getPendingSessionRequests(topic: Topic): Sequence<JsonRpcHistoryRecord> =
        splitByLimits(topic).first.asSequence().mapNotNull { id -> getPendingRecordById(id) }

    /** The ids of the pending session requests of [topic] that arrived when it had already reached [PendingSessionRequestLimits]. */
    fun getPendingSessionRequestIdsOverLimits(topic: Topic): List<Long> = splitByLimits(topic).second

    /** Does not read the content of the requests. */
    fun getPendingSessionRequestIdsByTopic(): Map<Topic, List<Long>> =
        jsonRpcHistoryQueries.getPendingSessionRequestIds().executeAsList().groupBy({ (_, topic) -> Topic(topic) }, { (id, _) -> id })

    /** The oldest requests are kept, because the wallet gets them first. */
    private fun splitByLimits(topic: Topic): Pair<List<Long>, List<Long>> {
        var count = 0
        var totalSize = 0L
        return jsonRpcHistoryQueries.getPendingSessionRequestSizesByTopic(topic.value).executeAsList()
            .partition { (_, size) ->
                val fits = count < PendingSessionRequestLimits.COUNT && totalSize + size <= PendingSessionRequestLimits.SIZE_IN_BYTES
                if (fits) {
                    count++
                    totalSize += size
                }
                fits
            }
            .let { (within, over) -> within.map { it.request_id } to over.map { it.request_id } }
    }

    fun getPendingRecordById(id: Long): JsonRpcHistoryRecord? {
        val record = jsonRpcHistoryQueries.getJsonRpcHistoryRecord(id, mapper = ::toRecord).executeAsOneOrNull()
        return if (record != null && record.response == null) record else null
    }

    fun getRecordById(id: Long): JsonRpcHistoryRecord? {
        return jsonRpcHistoryQueries.getJsonRpcHistoryRecord(id, mapper = ::toRecord).executeAsOneOrNull()
    }

    private fun toRecord(requestId: Long, topic: String, method: String, body: String, response: String?, transportType: TransportType?): JsonRpcHistoryRecord =
        JsonRpcHistoryRecord(requestId, topic, method, body, response, transportType)
}
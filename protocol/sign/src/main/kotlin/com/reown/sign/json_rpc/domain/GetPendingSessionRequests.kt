package com.reown.sign.json_rpc.domain

import com.reown.android.internal.common.json_rpc.data.JsonRpcSerializer
import com.reown.android.internal.common.storage.rpc.JsonRpcHistory
import com.reown.sign.common.model.Request
import com.reown.sign.common.model.vo.clientsync.session.SignRpc
import com.reown.sign.json_rpc.model.toRequest

internal class GetPendingSessionRequests(
    private val jsonRpcHistory: JsonRpcHistory,
    private val serializer: JsonRpcSerializer
) {

    /** The requests of all the sessions. They are read one by one: collecting them in a list can take too much memory. */
    operator fun invoke(): Sequence<Request<String>> = jsonRpcHistory.getPendingSessionRequests()
        .mapNotNull { record -> serializer.tryDeserialize<SignRpc.SessionRequest>(record.body)?.toRequest(record) }
}
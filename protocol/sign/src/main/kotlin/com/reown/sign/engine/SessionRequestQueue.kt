@file:JvmSynthetic

package com.reown.sign.engine

import com.reown.android.internal.common.model.Expiry
import com.reown.android.internal.utils.CoreValidator.isExpired
import com.reown.android.internal.utils.currentTimeInSeconds
import com.reown.android.internal.utils.fiveMinutesInSeconds
import com.reown.sign.engine.model.EngineDO
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Owns the session requests waiting for the wallet and decides which one the wallet sees next.
 *
 * Requests are delivered through [events] in arrival order, one at a time. The next one is delivered when the current one is finished: answered,
 * expired, or its session was deleted. Delivery starts once the requests stored by a previous process are restored and a wallet delegate is
 * listening.
 *
 * The current request is delivered again when another one arrives, unless the wallet is answering it. The wallet may have closed it without
 * answering, and it would block the other requests until it expires. A wallet that still shows it can ignore the repeated id.
 *
 * A request that the dapp sent without expiry expires [defaultExpiryInSeconds] after it is delivered, so that it cannot block the next ones forever.
 *
 * Every operation only changes state under [lock]. [events] has a single collector, which picks the next request and emits it outside the lock.
 */
internal class SessionRequestQueue(private val defaultExpiryInSeconds: Long = fiveMinutesInSeconds) {
    private val lock = Any()
    private val requests = LinkedHashMap<Long, EngineDO.SessionRequestEvent>()
    private val finishedIds = mutableSetOf<Long>()
    private val deletedTopics = mutableSetOf<String>()
    private val answeringIds = mutableListOf<Long>() // a list, because the wallet can answer the same request twice at the same time
    private var currentId: Long? = null
    private var hasArrivedWhileAnsweringCurrent = false
    private var isRestored = false
    private var isWalletListening = false
    private var holds = 0

    private val changes = Channel<Unit>(Channel.CONFLATED)

    val events: Flow<EngineDO.SessionRequestEvent> = flow {
        while (true) {
            var next = takeNext()
            while (next != null) {
                emit(next)
                next = takeNext()
            }
            changes.receive()
        }
    }

    /** Adds a request that has just arrived. Does nothing with a request that is already known or finished. */
    fun add(event: EngineDO.SessionRequestEvent) = update {
        // A waiting request keeps its place. The arrived event wins over the restored one, which may lack the verify context.
        if (event.isAcceptable() && event.id != currentId) {
            val isNew = requests.put(event.id, event) == null
            if (isNew) redeliverCurrent()
        }
    }

    /** Puts the requests stored by a previous process before the ones that arrived in the meantime. Must be called once, even with nothing to restore. */
    fun restore(events: List<EngineDO.SessionRequestEvent>) = update {
        val arrived = LinkedHashMap(requests)
        requests.clear()
        events.filter { it.isAcceptable() }.forEach { requests[it.id] = arrived.remove(it.id) ?: it }
        requests.putAll(arrived)
        isRestored = true
    }

    fun onWalletListening() = update { isWalletListening = true }

    fun onAnswering(id: Long) = update { answeringIds.add(id) }

    /** The request stays available for the wallet to answer again. If another request arrived in the meantime, it is delivered again now. */
    fun onAnswerFailed(id: Long) = update {
        answeringIds.remove(id)
        if (id == currentId && hasArrivedWhileAnsweringCurrent) redeliverCurrent()
    }

    fun onAnswered(id: Long) = update {
        answeringIds.remove(id)
        finish(id)
    }

    fun onExpired(id: Long) = update { finish(id) }

    /** Finishes the expired requests that are not in [stillStored]: the stored ones finish through [onExpired] once the wallet is told they expired. */
    fun removeExpired(stillStored: Set<Long>) = update {
        requests.values.filter { it.isExpired() && it.id !in stillStored }.forEach { finish(it.id) }
    }

    fun onSessionDeleted(topic: String) = update {
        deletedTopics.add(topic)
        requests.values.filter { it.request.topic == topic }.forEach { finish(it.id) }
    }

    /** The expiry sent by the dapp or, once the request is delivered, the default one. */
    fun expiryOf(id: Long): Expiry? = synchronized(lock) { requests[id]?.request?.expiry }

    /** Delivers nothing while [block] runs, so that the wallet gets the events emitted by [block] before the next request. */
    suspend fun <T> holdDelivery(block: suspend () -> T): T {
        update { holds++ }
        return try {
            block()
        } finally {
            update { holds-- }
        }
    }

    private fun takeNext(): EngineDO.SessionRequestEvent? = synchronized(lock) {
        if (!isRestored || !isWalletListening || holds > 0 || currentId != null) return null
        val next = requests.values.firstOrNull { it.id !in answeringIds && !it.isExpired() } ?: return null
        currentId = next.id
        next.withExpiry().also { requests[it.id] = it }
    }

    private fun finish(id: Long) {
        requests.remove(id)
        finishedIds.add(id)
        if (currentId == id) releaseCurrent()
    }

    private fun redeliverCurrent() {
        val current = requests[currentId ?: return] ?: return
        when {
            current.id in answeringIds -> hasArrivedWhileAnsweringCurrent = true
            !current.isExpired() -> releaseCurrent() // an expired one finishes once the wallet is told that it expired
        }
    }

    private fun releaseCurrent() {
        currentId = null
        hasArrivedWhileAnsweringCurrent = false
    }

    private fun update(change: () -> Unit) {
        synchronized(lock) { change() }
        changes.trySend(Unit)
    }

    private fun EngineDO.SessionRequestEvent.withExpiry() =
        if (request.expiry != null) this else copy(request = request.copy(expiry = Expiry(currentTimeInSeconds + defaultExpiryInSeconds)))

    private fun EngineDO.SessionRequestEvent.isAcceptable() = id !in finishedIds && request.topic !in deletedTopics
    private fun EngineDO.SessionRequestEvent.isExpired() = request.expiry?.isExpired() == true
    private val EngineDO.SessionRequestEvent.id: Long get() = request.request.id
}

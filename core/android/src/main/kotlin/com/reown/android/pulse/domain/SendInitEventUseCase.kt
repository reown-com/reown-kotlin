package com.reown.android.pulse.domain

import com.reown.android.pulse.model.EventType
import com.reown.android.pulse.model.properties.Properties
import com.reown.android.pulse.model.properties.Props
import com.reown.foundation.util.Logger
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Stores the INIT event and flushes the stored events, once per process.
 *
 * Apps may call CoreClient.initialize more than once. Each call creates a new PairingEngine, which
 * would otherwise store an extra INIT and start a second flush.
 */
internal class SendInitEventUseCase(
    private val insertEventUseCase: InsertEventUseCaseInterface,
    private val sendBatchEventUseCase: SendBatchEventUseCase,
    private val clientId: String,
    private val userAgent: String,
    private val logger: Logger,
) {
    suspend operator fun invoke() {
        if (!hasRun.compareAndSet(false, true)) {
            logger.log("INIT event already sent in this process, skipping")
            return
        }

        try {
            insertEventUseCase(Props(event = EventType.INIT, properties = Properties(clientId = clientId, userAgent = userAgent)))
            sendBatchEventUseCase()
        } catch (e: Exception) {
            logger.error("Error when sending events: $e")
        }
    }

    companion object {
        private val hasRun = AtomicBoolean(false)

        // Test-only: the flag is process-wide, so tests reset it between cases.
        internal fun resetForTesting() {
            hasRun.set(false)
        }
    }
}

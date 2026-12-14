package com.reown.android.pulse.domain

import com.reown.android.internal.common.model.TelemetryEnabled
import com.reown.android.internal.common.storage.events.EventsRepository
import com.reown.android.pulse.data.PulseService
import com.reown.android.pulse.model.Event
import com.reown.android.pulse.model.SDKType
import com.reown.foundation.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SendBatchEventUseCase(
    private val pulseService: PulseService,
    private val eventsRepository: EventsRepository,
    private val telemetryEnabled: TelemetryEnabled,
    private val logger: Logger,
) {
    suspend operator fun invoke() = withContext(Dispatchers.IO) {
        flushMutex.withLock { flush() }
    }

    private suspend fun flush() {
        if (telemetryEnabled.value) {
            sendEventsInBatches { eventsRepository.getAllEventsWithLimitAndOffset(LIMIT, 0) }
        } else {
            try {
                eventsRepository.deleteAllTelemetry()
            } catch (e: Exception) {
                logger.error("Failed to delete events, error: $e")
            }

            sendEventsInBatches { eventsRepository.getAllNonTelemetryEventsWithLimitAndOffset(LIMIT, 0) }
        }
    }

    private suspend fun sendEventsInBatches(getEvents: suspend () -> List<Event>) {
        var continueProcessing = true
        while (continueProcessing) {
            val events = getEvents()
            if (events.isNotEmpty()) {
                try {
                    logger.log("Sending batch events: ${events.size}")
                    val response = pulseService.sendEventBatch(body = events, sdkType = SDKType.EVENTS.type)
                    if (response.isSuccessful) {
                        eventsRepository.deleteByIds(events.map { it.eventId })
                    } else {
                        logger.log("Failed to send events: ${events.size}")
                        continueProcessing = false
                    }
                } catch (e: Exception) {
                    logger.error("Error sending batch events: ${e.message}")
                    continueProcessing = false
                }
            } else {
                continueProcessing = false
            }
        }
    }

    companion object {
        private const val LIMIT = 500

        // Process-wide on purpose: re-initializing the SDK creates a new instance of this use case,
        // and two concurrent flushes would read and send the same stored events.
        private val flushMutex = Mutex()
    }
}
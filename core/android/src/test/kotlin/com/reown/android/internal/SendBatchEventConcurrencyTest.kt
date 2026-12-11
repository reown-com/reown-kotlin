package com.reown.android.internal

import com.reown.android.internal.common.model.TelemetryEnabled
import com.reown.android.internal.common.storage.events.EventsRepository
import com.reown.android.pulse.data.PulseService
import com.reown.android.pulse.domain.SendBatchEventUseCase
import com.reown.android.pulse.model.Event
import com.reown.android.pulse.model.properties.Props
import com.reown.foundation.util.Logger
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response
import java.util.Collections

class SendBatchEventConcurrencyTest {
    private val logger: Logger = mockk {
        every { log(any<String>()) } just Runs
        every { error(any<String>()) } just Runs
    }

    @Test
    fun `concurrent flushes from different instances should send each event once`() = runBlocking {
        val storedEvents = Collections.synchronizedList(
            MutableList(3) { index -> Event(eventId = index.toLong(), bundleId = "bundleId", props = Props(type = "test")) }
        )
        val sentEventIds = Collections.synchronizedList(mutableListOf<Long>())

        val eventsRepository: EventsRepository = mockk {
            coEvery { getAllEventsWithLimitAndOffset(any(), any()) } answers { synchronized(storedEvents) { storedEvents.toList() } }
            coEvery { deleteByIds(any()) } answers { storedEvents.removeAll { it.eventId in firstArg<List<Long>>() } }
        }
        val pulseService: PulseService = mockk {
            coEvery { sendEventBatch(any(), any()) } coAnswers {
                sentEventIds.addAll(secondArg<List<Event>>().map { it.eventId })
                // Keep the request in flight so both flushes overlap without the lock.
                delay(100)
                Response.success(Unit)
            }
        }

        // Re-initializing the SDK creates a new use case instance, so the lock must be shared across instances.
        val flushes = List(2) { SendBatchEventUseCase(pulseService, eventsRepository, TelemetryEnabled(true), logger) }
        flushes.map { useCase -> async(Dispatchers.Default) { useCase() } }.awaitAll()

        assertEquals(listOf(0L, 1L, 2L), sentEventIds.sorted())
        assertEquals(0, storedEvents.size)
    }
}

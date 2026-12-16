package com.reown.android.internal

import android.database.sqlite.SQLiteException
import com.reown.android.internal.common.model.TelemetryEnabled
import com.reown.android.internal.common.storage.events.EventsRepository
import com.reown.android.pulse.model.Event
import com.reown.android.pulse.model.properties.Props
import com.reown.android.sdk.storage.data.dao.EventQueries
import app.cash.sqldelight.Query
import app.cash.sqldelight.async.coroutines.awaitAsList
import com.reown.android.sdk.storage.data.dao.EventDao
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EventsRepositoryTest {
    private val eventQueries: EventQueries = mockk()
    private val telemetryEnabled: TelemetryEnabled = TelemetryEnabled(true)
    private val bundleId: String = "testBundleId"
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var repository: EventsRepository

    @OptIn(ExperimentalCoroutinesApi::class)
    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        repository = EventsRepository(eventQueries, bundleId, telemetryEnabled, testDispatcher)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `insertOrAbort should insert event when telemetry is enabled`() = runTest(testDispatcher) {
        val props = Props(event = "testEvent", type = "testType")
        every { eventQueries.insertOrAbort(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns app.cash.sqldelight.db.QueryResult.Value(0L)

        repository.insertOrAbortTelemetry(props)

        verify {
            eventQueries.insertOrAbort(
                event_id = any(),
                bundle_id = bundleId,
                timestamp = any(),
                event_name = "testEvent",
                type = "testType",
                topic = null,
                trace = null,
                correlation_id = any(),
                client_id = any(),
                direction = any(),
                user_agent = any()
            )
        }
    }

    @Test
    fun `insertOrAbort should insert event `() = runTest(testDispatcher) {
        val props = Props(event = "testEvent", type = "testType")
        every { eventQueries.insertOrAbort(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns app.cash.sqldelight.db.QueryResult.Value(0L)

        repository.insertOrAbort(props)

        verify {
            eventQueries.insertOrAbort(
                event_id = any(),
                bundle_id = bundleId,
                timestamp = any(),
                event_name = "testEvent",
                type = "testType",
                topic = null,
                trace = null,
                correlation_id = any(),
                client_id = any(),
                direction = any(),
                user_agent = any()
            )
        }
    }

    @Test
    fun `insertOrAbort should not insert event when telemetry is disabled`() = runTest(testDispatcher) {
        repository = EventsRepository(eventQueries, bundleId, TelemetryEnabled(false), testDispatcher)
        val props = Props(event = "testEvent", type = "testType")

        repository.insertOrAbortTelemetry(props)

        verify(exactly = 0) {
            eventQueries.insertOrAbort(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `insertOrAbort should throw SQLiteException when insertion fails`() = runTest(testDispatcher) {
        val props = Props(event = "testEvent", type = "testType")
        every { eventQueries.insertOrAbort(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } throws SQLiteException()

        assertFailsWith<SQLiteException> {
            repository.insertOrAbortTelemetry(props)
        }
    }

    @Test
    fun `deleteAll should delete all events`() = runTest(testDispatcher) {
        coEvery { eventQueries.deleteAllTelemetry() } returns app.cash.sqldelight.db.QueryResult.Value(0L)

        repository.deleteAllTelemetry()

        coVerify { eventQueries.deleteAllTelemetry() }
    }

    @Test
    fun `deleteByIds should delete events by ids`() = runTest(testDispatcher) {
        val eventIds = listOf(1L, 2L, 3L)
        coEvery { eventQueries.deleteByIds(eventIds) } returns app.cash.sqldelight.db.QueryResult.Value(0L)

        repository.deleteByIds(eventIds)

        coVerify { eventQueries.deleteByIds(eventIds) }
    }

    @Test
    fun `new events should default to a timestamp in milliseconds`() {
        val before = System.currentTimeMillis()
        val event = Event(bundleId = bundleId, props = Props(event = "testEvent", type = "testType"))
        val after = System.currentTimeMillis()

        assertTrue(event.timestamp in before..after)
    }

    @Test
    fun `getAllEventsWithLimitAndOffset should convert legacy seconds timestamps to milliseconds`() = runTest(testDispatcher) {
        val legacySeconds = 1_765_000_000L
        val millis = 1_765_000_000_123L
        val query: Query<EventDao> = mockk()
        every { eventQueries.getAllEventsWithLimitAndOffset(any(), any()) } returns query
        mockkStatic("app.cash.sqldelight.async.coroutines.QueryExtensionsKt")
        try {
            coEvery { query.awaitAsList() } returns listOf(eventDao(1L, legacySeconds), eventDao(2L, millis))

            val events = repository.getAllEventsWithLimitAndOffset(10, 0)

            assertEquals(listOf(legacySeconds * 1000, millis), events.map { it.timestamp })
        } finally {
            unmockkStatic("app.cash.sqldelight.async.coroutines.QueryExtensionsKt")
        }
    }

    private fun eventDao(id: Long, timestamp: Long) = EventDao(
        event_id = id,
        bundle_id = bundleId,
        timestamp = timestamp,
        event_name = "testEvent",
        type = "testType",
        topic = null,
        trace = null,
        correlation_id = null,
        client_id = null,
        direction = null,
        user_agent = null
    )
}

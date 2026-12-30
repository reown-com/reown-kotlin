package com.reown.android.internal.common.storage.rpc

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.EnumColumnAdapter
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.reown.android.internal.common.model.TransportType
import com.reown.android.sdk.core.AndroidCoreDatabase
import com.reown.android.sdk.storage.data.dao.EventDao
import com.reown.android.sdk.storage.data.dao.JsonRpcHistoryDao
import com.reown.android.sdk.storage.data.dao.MetaData
import com.reown.android.sdk.storage.data.dao.VerifyContext
import com.reown.foundation.common.model.Topic
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class JsonRpcHistoryTest {
    private val listAdapter = object : ColumnAdapter<List<String>, String> {
        override fun decode(databaseValue: String) = databaseValue.split(",")
        override fun encode(value: List<String>) = value.joinToString(",")
    }
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { AndroidCoreDatabase.Schema.create(it) }
    private val history = JsonRpcHistory(
        AndroidCoreDatabase(
            driver,
            EventDaoAdapter = EventDao.Adapter(listAdapter),
            JsonRpcHistoryDaoAdapter = JsonRpcHistoryDao.Adapter(EnumColumnAdapter()),
            MetaDataAdapter = MetaData.Adapter(listAdapter, EnumColumnAdapter()),
            VerifyContextAdapter = VerifyContext.Adapter(EnumColumnAdapter())
        ).jsonRpcHistoryQueries,
        mockk(relaxed = true)
    )
    private val session = Topic("session")

    @After
    fun tearDown() = driver.close()

    private fun store(id: Long, topic: Topic = session, method: String = "wc_sessionRequest", body: String = "{}") =
        history.setRequest(id, topic, method, body, TransportType.RELAY)

    private fun idsWithinLimits() = history.getPendingSessionRequests(session).map { it.id }.toList()

    @Test
    fun `requests are kept up to the count limit, oldest first`() {
        (1L..103L).reversed().forEach { store(it) }

        assertEquals((4L..103L).reversed().toList(), idsWithinLimits())
        assertEquals(listOf(3L, 2L, 1L), history.getPendingSessionRequestIdsOverLimits(session))
    }

    @Test
    fun `requests are kept up to the size limit, in bytes`() {
        val half = PendingSessionRequestLimits.SIZE_IN_BYTES.toInt() / 2
        store(1, body = "x".repeat(half))
        store(2, body = "\u0000" + "é".repeat(half / 2 + 1))
        store(3, body = "x".repeat(half))
        store(4)

        assertEquals(listOf(1L, 3L), idsWithinLimits())
        assertEquals(listOf(2L, 4L), history.getPendingSessionRequestIdsOverLimits(session))
    }

    @Test
    fun `answered requests, other methods and other sessions do not count for the limits`() {
        (1L..100L).forEach { store(it); history.updateRequestWithResponse(it, "{}") }
        (101L..200L).forEach { store(it, topic = Topic("other")) }
        (201L..300L).forEach { store(it, method = "wc_sessionPing") }
        store(301)

        assertEquals(listOf(301L), idsWithinLimits())
        assertEquals(emptyList<Long>(), history.getPendingSessionRequestIdsOverLimits(session))
        assertEquals(mapOf(Topic("other") to (101L..200L).toList(), session to listOf(301L)), history.getPendingSessionRequestIdsByTopic())
        assertEquals((101L..301L).toList(), history.getListOfPendingRecords().map { it.id })
    }

    @Test
    fun `a request answered while the pending ones are being read is skipped`() {
        (1L..3L).forEach { store(it) }
        val ids = mutableListOf<Long>()
        history.getPendingSessionRequests().forEach { ids += it.id; history.updateRequestWithResponse(2, "{}") }

        assertEquals(listOf(1L, 3L), ids)
    }
}

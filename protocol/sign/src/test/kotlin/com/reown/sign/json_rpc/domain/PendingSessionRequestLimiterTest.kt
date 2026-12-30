package com.reown.sign.json_rpc.domain

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.EnumColumnAdapter
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.reown.android.internal.common.model.TransportType
import com.reown.android.internal.common.model.WCRequest
import com.reown.android.internal.common.storage.rpc.JsonRpcHistory
import com.reown.android.sdk.core.AndroidCoreDatabase
import com.reown.android.sdk.storage.data.dao.EventDao
import com.reown.android.sdk.storage.data.dao.JsonRpcHistoryDao
import com.reown.android.sdk.storage.data.dao.MetaData
import com.reown.android.sdk.storage.data.dao.VerifyContext
import com.reown.foundation.common.model.Topic
import com.reown.sign.engine.SignEngineHarness
import com.reown.sign.engine.nowSec
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingSessionRequestLimiterTest {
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
    private val harness = SignEngineHarness()
    private val limiter = PendingSessionRequestLimiter(history, harness.sessions, DeleteRequestByIdUseCase(history, mockk(relaxed = true)))

    @After
    fun tearDown() = driver.close()

    private fun store(ids: LongRange, topic: String) = ids.forEach { history.setRequest(it, Topic(topic), "wc_sessionRequest", "{}", TransportType.RELAY) }
    private fun stored(topic: String) = history.getPendingSessionRequestIdsByTopic()[Topic(topic)].orEmpty()
    private suspend fun arrive(id: Long): Boolean {
        store(id..id, "s1")
        return limiter.deleteIfOverLimits(WCRequest(Topic("s1"), id, "wc_sessionRequest", mockk(), transportType = TransportType.RELAY))
    }

    @Test
    fun `a request over the limits is deleted until another one is answered`() = runTest {
        (1L..100L).forEach { assertFalse(arrive(it)) }
        assertTrue(arrive(101))
        assertEquals((1L..100L).toList(), stored("s1"))

        history.updateRequestWithResponse(1, "{}")
        assertFalse(arrive(102))
        assertEquals((2L..100L) + 102L, stored("s1"))
    }

    @Test
    fun `clean up keeps the oldest requests of a wallet session, hidden or expired`() = runTest {
        harness.addSession("s1"); harness.addSession("hidden", acknowledged = false)
        harness.sessions.extendSession(Topic("hidden"), nowSec() - 1)
        store(1L..150L, "s1"); store(201L..350L, "hidden")
        limiter.cleanUp()

        assertEquals((1L..100L).toList(), stored("s1"))
        assertEquals((201L..300L).toList(), stored("hidden"))
    }

    @Test
    fun `clean up deletes the requests of sessions that no longer exist`() = runTest {
        harness.addSession("s1")
        store(1L..2L, "s1"); store(3L..4L, "deleted")
        limiter.cleanUp()

        assertEquals(listOf(1L, 2L), stored("s1"))
        assertEquals(emptyList<Long>(), stored("deleted"))
    }

    @Test
    fun `clean up does not delete the requests sent as a dapp`() = runTest {
        harness.addSession("s1", controller = "peer")
        store(1L..150L, "s1")
        limiter.cleanUp()

        assertEquals((1L..150L).toList(), stored("s1"))
    }
}

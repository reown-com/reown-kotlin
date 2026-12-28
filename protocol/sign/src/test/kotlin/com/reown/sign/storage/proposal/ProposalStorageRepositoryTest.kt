package com.reown.sign.storage.proposal

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.EnumColumnAdapter
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.reown.android.internal.common.model.Expiry
import com.reown.android.internal.common.model.Namespace
import com.reown.foundation.common.model.Topic
import com.reown.sign.SignDatabase
import com.reown.sign.common.model.vo.clientsync.common.ProposalRequests
import com.reown.sign.common.model.vo.proposal.ProposalVO
import com.reown.sign.storage.data.dao.namespace.NamespaceDao
import com.reown.sign.storage.data.dao.optional_namespaces.OptionalNamespaceDao
import com.reown.sign.storage.data.dao.proposal.ProposalDao
import com.reown.sign.storage.data.dao.proposal_namespace.ProposalNamespaceDao
import com.reown.sign.storage.data.dao.session.SessionDao
import com.reown.sign.storage.data.dao.temp.TempNamespaceDao
import com.squareup.moshi.Moshi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ProposalStorageRepositoryTest {
    private val list = object : ColumnAdapter<List<String>, String> {
        override fun decode(databaseValue: String) = if (databaseValue.isBlank()) emptyList() else databaseValue.split(",")
        override fun encode(value: List<String>) = value.joinToString(",")
    }
    private val map = object : ColumnAdapter<Map<String, String>, String> {
        override fun decode(databaseValue: String) = emptyMap<String, String>()
        override fun encode(value: Map<String, String>) = ""
    }
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { SignDatabase.Schema.create(it) }
    private val database = SignDatabase(
        driver,
        NamespaceDaoAdapter = NamespaceDao.Adapter(list, list, list, list),
        OptionalNamespaceDaoAdapter = OptionalNamespaceDao.Adapter(list, list, list),
        ProposalDaoAdapter = ProposalDao.Adapter(list, map, map, list),
        ProposalNamespaceDaoAdapter = ProposalNamespaceDao.Adapter(list, list, list),
        SessionDaoAdapter = SessionDao.Adapter(map, EnumColumnAdapter(), map),
        TempNamespaceDaoAdapter = TempNamespaceDao.Adapter(list, list, list, list)
    )
    private val repository = ProposalStorageRepository(
        database.proposalDaoQueries, database.proposalNamespaceDaoQueries, database.optionalNamespaceDaoQueries, Moshi.Builder().build()
    )
    private val now = System.currentTimeMillis() / 1000
    private val huge = "x".repeat(1_000_000)

    @After
    fun tearDown() = driver.close()

    private fun proposal(id: Long, expiry: Long? = now + 300) = ProposalVO(
        requestId = id, pairingTopic = Topic("pairing$id"), name = "Dapp", description = "A dapp", url = "https://dapp.com",
        icons = listOf("https://dapp.com/icon.png"), redirect = "dapp://",
        requiredNamespaces = mapOf("eip155" to Namespace.Proposal(listOf("eip155:1"), listOf("personal_sign"), listOf("chainChanged"))),
        optionalNamespaces = emptyMap(), properties = null, scopedProperties = null, proposerPublicKey = "key$id",
        relayProtocol = "irn", relayData = null, expiry = expiry?.let { Expiry(it) }, requests = ProposalRequests(emptyList())
    )

    private fun oversized(id: Long, text: String) = proposal(id).copy(name = text, description = text, url = text, icons = listOf(text), redirect = text)

    private fun insertRaw(proposal: ProposalVO) = with(proposal) {
        database.proposalDaoQueries.insertOrAbortSession(
            requestId, pairingTopic.value, name, description, url, icons, relayProtocol, relayData, proposerPublicKey, properties, redirect,
            expiry?.seconds, scopedProperties, emptyList()
        )
    }

    @Test
    fun `regular proposal is stored unchanged`() {
        repository.insertProposal(proposal(1))

        assertEquals(proposal(1), repository.getProposalByKey("key1"))
    }

    @Test
    fun `oversized metadata is limited on insert and the namespaces are kept`() {
        repository.insertProposal(oversized(1, huge))

        val expected = proposal(1).copy(
            name = huge.take(ProposalLimits.NAME), description = huge.take(ProposalLimits.DESCRIPTION), url = "", icons = emptyList(), redirect = ""
        )
        assertEquals(expected, repository.getProposalByKey("key1"))
    }

    @Test
    fun `number of icons is limited on insert`() {
        repository.insertProposal(proposal(1).copy(icons = List(30_000) { "i" }))
        repository.insertProposal(proposal(2).copy(icons = listOf(",".repeat(30_000))))

        assertEquals(ProposalLimits.ICONS_COUNT, repository.getProposalByKey("key1").icons.size)
        assertEquals(emptyList<String>(), repository.getProposalByKey("key2").icons)
    }

    @Test
    fun `only expired proposals are returned as expired`() = runTest {
        repository.insertProposal(proposal(1, now - 10))
        repository.insertProposal(proposal(2))
        repository.insertProposal(proposal(3, expiry = null))

        assertEquals(listOf(ProposalStorageRepository.ExpiredProposal(1, Topic("pairing1"), "key1")), repository.getExpiredProposals())
    }

    @Test
    fun `migration limits oversized rows stored by previous versions and keeps the rest`() {
        insertRaw(oversized(1, huge))
        insertRaw(oversized(2, "\u0000$huge"))
        insertRaw(proposal(3).copy(icons = List(30_000) { "i" }))
        insertRaw(proposal(4))

        SignDatabase.Schema.migrate(driver, 14, 15)

        with(repository.getProposalByKey("key1")) {
            assertEquals(ProposalLimits.NAME to ProposalLimits.DESCRIPTION, name.length to description.length)
            assertEquals(Triple("", emptyList<String>(), ""), Triple(url, icons, redirect))
        }
        with(repository.getProposalByKey("key2")) { assertEquals(listOf("", "", "", ""), listOf(name, description, url, redirect)) }
        assertEquals(emptyList<String>(), repository.getProposalByKey("key3").icons)
        assertEquals(proposal(4).copy(requiredNamespaces = emptyMap()), repository.getProposalByKey("key4"))
    }
}

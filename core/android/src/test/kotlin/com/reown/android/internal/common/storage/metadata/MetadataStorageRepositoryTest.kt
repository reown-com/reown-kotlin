package com.reown.android.internal.common.storage.metadata

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.EnumColumnAdapter
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.reown.android.internal.common.model.AppMetaData
import com.reown.android.internal.common.model.AppMetaDataType
import com.reown.android.internal.common.model.Redirect
import com.reown.android.internal.common.storage.pairing.PairingStorageRepository
import com.reown.android.sdk.core.AndroidCoreDatabase
import com.reown.android.sdk.storage.data.dao.EventDao
import com.reown.android.sdk.storage.data.dao.JsonRpcHistoryDao
import com.reown.android.sdk.storage.data.dao.MetaData
import com.reown.android.sdk.storage.data.dao.VerifyContext
import com.reown.foundation.common.model.Topic
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataStorageRepositoryTest {
    private val listAdapter = object : ColumnAdapter<List<String>, String> {
        override fun decode(databaseValue: String) = if (databaseValue.isBlank()) listOf() else databaseValue.split(",")
        override fun encode(value: List<String>) = value.joinToString(",")
    }
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { AndroidCoreDatabase.Schema.create(it) }
    private val database = AndroidCoreDatabase(
        driver,
        EventDaoAdapter = EventDao.Adapter(listAdapter),
        JsonRpcHistoryDaoAdapter = JsonRpcHistoryDao.Adapter(EnumColumnAdapter()),
        MetaDataAdapter = MetaData.Adapter(listAdapter, EnumColumnAdapter()),
        VerifyContextAdapter = VerifyContext.Adapter(EnumColumnAdapter())
    )
    private val repository = MetadataStorageRepository(database.metaDataQueries)
    private val pairings = PairingStorageRepository(database.pairingQueries)

    private val topic = Topic("topic")
    private val metadata = AppMetaData(
        name = "Dapp",
        description = "A dapp",
        url = "https://dapp.com",
        icons = listOf("https://dapp.com/icon.png", "https://dapp.com/icon2.png"),
        redirect = Redirect(native = "dapp://", universal = "https://dapp.com/app", linkMode = true)
    )

    @After
    fun tearDown() = driver.close()

    private fun stored() = repository.getByTopicAndType(topic, AppMetaDataType.PEER)

    @Test
    fun `regular metadata is stored unchanged`() {
        repository.insertOrAbortMetadata(topic, metadata, AppMetaDataType.PEER)

        assertEquals(metadata, stored())
    }

    @Test
    fun `oversized icons are dropped on insert and the ones that fit are kept`() {
        repository.insertOrAbortMetadata(topic, metadata.copy(icons = metadata.icons + "x".repeat(1_000_000)), AppMetaDataType.PEER)

        assertEquals(metadata.icons, stored()?.icons)
    }

    @Test
    fun `a huge number of empty icons is limited on insert`() {
        repository.insertOrAbortMetadata(topic, metadata.copy(icons = List(1_000_000) { "" }), AppMetaDataType.PEER)

        assertTrue(stored()!!.icons.size <= MetadataLimits.ICONS_COUNT)
    }

    @Test
    fun `a single icon with a huge number of commas is dropped on insert`() {
        repository.insertOrAbortMetadata(topic, metadata.copy(icons = listOf(",".repeat(1_000_000))), AppMetaDataType.PEER)

        assertEquals(emptyList<String>(), stored()?.icons)
    }

    @Test
    fun `many short icons are limited and a data URI is kept`() {
        val dataUri = "data:image/png;base64," + "x".repeat(20_000)
        repository.insertOrAbortMetadata(topic, metadata.copy(icons = listOf(dataUri) + List(30_000) { "i" }), AppMetaDataType.PEER)

        val icons = stored()!!.icons
        assertEquals(MetadataLimits.ICONS_COUNT, icons.size)
        assertEquals(dataUri, icons.take(2).joinToString(","))
    }

    @Test
    fun `oversized metadata is limited on update`() {
        val huge = "x".repeat(1_000_000)
        repository.insertOrAbortMetadata(topic, metadata, AppMetaDataType.PEER)

        repository.updateMetaData(topic, AppMetaData(huge, huge, listOf(huge), huge, Redirect(huge, huge, true)), AppMetaDataType.PEER)

        with(stored()!!) {
            assertEquals(MetadataLimits.NAME, name.length)
            assertEquals(MetadataLimits.DESCRIPTION, description.length)
            assertEquals("", url)
            assertEquals(emptyList<String>(), icons)
            assertNull(redirect?.native)
            assertNull(redirect?.universal)
        }
    }

    @Test
    fun `migration repairs oversized rows stored by previous versions and keeps the rest`() = runTest {
        val huge = "x".repeat(1_000_000)
        fun insertRaw(topic: String, name: String, text: String, url: String, icons: String, link: String) {
            database.metaDataQueries.insertOrAbortMetaData(topic, name, text, url, icons.split(","), link, AppMetaDataType.PEER, link, true)
            database.pairingQueries.insertOrAbortPairing(topic, 1, "irn", null, "uri", "", true, true)
        }
        insertRaw("bad", huge, huge, huge, ",".repeat(1_000_000), huge)
        insertRaw("nul", "\u0000$huge", "\u0000$huge", "\u0000$huge", "\u0000$huge", "\u0000$huge")
        insertRaw("many", "Dapp", "A dapp", "https://dapp.com", List(30_000) { "i" }.joinToString(","), "dapp://")
        insertRaw("good", "Dapp", "A dapp", "https://dapp.com", "https://dapp.com/icon.png", "dapp://")

        AndroidCoreDatabase.Schema.migrate(driver, AndroidCoreDatabase.Schema.version - 1, AndroidCoreDatabase.Schema.version)

        val bad = repository.getByTopicAndType(Topic("bad"), AppMetaDataType.PEER)!!
        assertEquals(MetadataLimits.NAME, bad.name.length)
        assertEquals(MetadataLimits.DESCRIPTION, bad.description.length)
        assertEquals("", bad.url)
        assertEquals(emptyList<String>(), bad.icons)
        assertNull(bad.redirect?.native)
        assertNull(bad.redirect?.universal)

        val nul = repository.getByTopicAndType(Topic("nul"), AppMetaDataType.PEER)!!
        assertEquals(AppMetaData("", "", emptyList(), "", Redirect(null, null, true)), nul)
        assertEquals(emptyList<String>(), repository.getByTopicAndType(Topic("many"), AppMetaDataType.PEER)!!.icons)

        val good = AppMetaData("A dapp", "https://dapp.com", listOf("https://dapp.com/icon.png"), "Dapp", Redirect("dapp://", "dapp://", true))
        assertEquals(good, repository.getByTopicAndType(Topic("good"), AppMetaDataType.PEER))

        val icons = pairings.getListOfPairings().associate { it.topic.value to it.peerAppMetaData?.icons }
        assertEquals(mapOf("bad" to emptyList(), "nul" to emptyList(), "many" to emptyList(), "good" to listOf("https://dapp.com/icon.png")), icons)
    }
}

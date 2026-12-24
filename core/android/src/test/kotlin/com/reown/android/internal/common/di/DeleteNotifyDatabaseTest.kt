package com.reown.android.internal.common.di

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeleteNotifyDatabaseTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `should delete only the notify database`() {
        val config = DatabaseConfig(storagePrefix = "com.example.app")
        createDatabases(config.ANDROID_CORE_DB_NAME, config.SIGN_SDK_DB_NAME, config.NOTIFY_SDK_DB_NAME)

        val deleted = context.deleteNotifyDatabase(config)

        assertTrue(deleted)
        assertEquals(
            setOf(config.ANDROID_CORE_DB_NAME, config.SIGN_SDK_DB_NAME),
            context.databaseList().filterNot { it.endsWith("-journal") }.toSet()
        )
        assertEquals("com.example.appWalletConnectV2_notify.db", config.NOTIFY_SDK_DB_NAME)
    }

    @Test
    fun `should do nothing when the notify database does not exist`() {
        val config = DatabaseConfig()
        createDatabases(config.ANDROID_CORE_DB_NAME, config.SIGN_SDK_DB_NAME)

        val deleted = context.deleteNotifyDatabase(config)

        assertFalse(deleted)
        assertEquals(
            setOf(config.ANDROID_CORE_DB_NAME, config.SIGN_SDK_DB_NAME),
            context.databaseList().filterNot { it.endsWith("-journal") }.toSet()
        )
    }

    private fun createDatabases(vararg names: String) {
        names.forEach { name -> context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).close() }
    }
}

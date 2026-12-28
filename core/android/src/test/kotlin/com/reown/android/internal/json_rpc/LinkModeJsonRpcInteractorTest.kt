package com.reown.android.internal.json_rpc

import android.content.ActivityNotFoundException
import android.content.Context
import com.reown.android.internal.common.JsonRpcResponse
import com.reown.android.internal.common.crypto.codec.Codec
import com.reown.android.internal.common.json_rpc.data.JsonRpcSerializer
import com.reown.android.internal.common.json_rpc.domain.link_mode.LinkModeJsonRpcInteractor
import com.reown.android.internal.common.storage.rpc.JsonRpcHistory
import com.reown.android.internal.common.wcKoinApp
import com.reown.foundation.common.model.Topic
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [33])
class LinkModeJsonRpcInteractorTest {
    private val originalKoin = wcKoinApp
    private val context = mockk<Context>(relaxed = true)
    private val history = mockk<JsonRpcHistory>(relaxed = true)
    private val codec = mockk<Codec> { every { encrypt(any(), any(), any(), any()) } returns ByteArray(4) }
    private val interactor = LinkModeJsonRpcInteractor(codec, history, context)
    private val response = JsonRpcResponse.JsonRpcResult(1, "2.0", "0x")

    @Before
    fun setUp() {
        wcKoinApp = koinApplication { modules(module { single { mockk<JsonRpcSerializer> { every { serialize(any()) } returns "{}" } } }) }
    }

    @After
    fun tearDown() {
        wcKoinApp = originalKoin
    }

    @Test
    fun `should store the response after the dapp is opened`() {
        interactor.triggerResponse(Topic("topic"), response, "https://dapp.com")

        verifyOrder {
            context.startActivity(any())
            history.updateRequestWithResponse(1, "{}")
        }
    }

    @Test
    fun `should not store the response when the dapp cannot be opened`() {
        every { context.startActivity(any()) } throws ActivityNotFoundException()

        assertThrows(ActivityNotFoundException::class.java) { interactor.triggerResponse(Topic("topic"), response, "https://dapp.com") }

        verify(exactly = 0) { history.updateRequestWithResponse(any(), any()) }
    }
}

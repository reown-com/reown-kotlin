package com.reown.appkit.engine

import com.reown.android.pulse.domain.SendEventInterface
import com.reown.android.pulse.model.EventType
import com.reown.android.pulse.model.properties.Props
import com.reown.appkit.domain.delegate.AppKitDelegate
import com.reown.appkit.utils.TelemetryReason
import com.reown.sign.client.Sign
import com.reown.sign.client.SignClient
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class AppKitEngineTelemetryTest {

    private val sendEventUseCase = mockk<SendEventInterface>(relaxed = true)
    private val signDelegate = slot<SignClient.DappDelegate>()

    private val engine = AppKitEngine(
        getSessionUseCase = mockk(relaxed = true),
        getSelectedChainUseCase = mockk(relaxed = true),
        saveSessionUseCase = mockk(relaxed = true),
        deleteSessionDataUseCase = mockk(relaxed = true),
        sendEventUseCase = sendEventUseCase,
        connectionEventRepository = mockk(relaxed = true),
        enableAnalyticsUseCase = mockk(relaxed = true),
        logger = mockk(relaxed = true)
    )

    @Before
    fun setUp() {
        mockkObject(SignClient)
        every { SignClient.setDappDelegate(capture(signDelegate)) } returns Unit
    }

    @After
    fun tearDown() {
        unmockkObject(SignClient)
    }

    @Test
    fun `onSessionRejected sends user_rejected and never the wallet-written reason`() {
        val appKitDelegate = mockk<AppKitDelegate>(relaxed = true)
        engine.setInternalDelegate(appKitDelegate)
        val sentProps = slot<Props>()
        every { sendEventUseCase.send(capture(sentProps), any(), any(), any()) } returns Unit

        signDelegate.captured.onSessionRejected(Sign.Model.RejectedSession(topic = "topic", reason = "User said no: $SECRET"))

        verify(exactly = 1) { sendEventUseCase.send(any(), any(), any(), any()) }
        assertEquals(EventType.Track.CONNECT_ERROR, sentProps.captured.type)
        assertEquals(TelemetryReason.USER_REJECTED, sentProps.captured.properties?.message)
        assertFalse(sentProps.captured.toString().contains(SECRET))
        // The integrator still receives the wallet's reason through the delegate.
        verify { appKitDelegate.onSessionRejected(match { it.reason.contains(SECRET) }) }
    }

    private companion object {
        const val SECRET = "SECRET_RAW_0xdeadbeef"
    }
}

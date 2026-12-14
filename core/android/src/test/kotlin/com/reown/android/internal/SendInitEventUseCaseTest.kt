package com.reown.android.internal

import com.reown.android.pulse.domain.InsertEventUseCaseInterface
import com.reown.android.pulse.domain.SendBatchEventUseCase
import com.reown.android.pulse.domain.SendInitEventUseCase
import com.reown.android.pulse.model.EventType
import com.reown.android.pulse.model.properties.Props
import com.reown.foundation.util.Logger
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class SendInitEventUseCaseTest {
    private val insertEventUseCase: InsertEventUseCaseInterface = mockk()
    private val sendBatchEventUseCase: SendBatchEventUseCase = mockk()
    private val logger: Logger = mockk {
        every { log(any<String>()) } just Runs
        every { error(any<String>()) } just Runs
    }

    @Before
    fun setUp() {
        SendInitEventUseCase.resetForTesting()
        coEvery { insertEventUseCase(any()) } just Runs
        coEvery { sendBatchEventUseCase() } just Runs
    }

    @After
    fun tearDown() {
        SendInitEventUseCase.resetForTesting()
    }

    @Test
    fun `invoke should store the INIT event and flush`() = runTest {
        val props = slot<Props>()
        coEvery { insertEventUseCase(capture(props)) } just Runs

        newUseCase().invoke()

        assertEquals(EventType.INIT, props.captured.event)
        assertEquals("clientId", props.captured.properties?.clientId)
        assertEquals("userAgent", props.captured.properties?.userAgent)
        coVerify(exactly = 1) { sendBatchEventUseCase() }
    }

    @Test
    fun `invoke should run once per process even across instances`() = runTest {
        // Each CoreClient.initialize call creates a new instance.
        newUseCase().invoke()
        newUseCase().invoke()

        coVerify(exactly = 1) { insertEventUseCase(any()) }
        coVerify(exactly = 1) { sendBatchEventUseCase() }
    }

    @Test
    fun `invoke should log and not throw when the flush fails`() = runTest {
        coEvery { sendBatchEventUseCase() } throws IllegalStateException("boom")

        newUseCase().invoke()

        coVerify(exactly = 1) { logger.error(match<String> { it.startsWith("Error when sending events") }) }
    }

    private fun newUseCase() = SendInitEventUseCase(insertEventUseCase, sendBatchEventUseCase, "clientId", "userAgent", logger)
}

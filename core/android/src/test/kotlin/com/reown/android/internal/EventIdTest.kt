package com.reown.android.internal

import com.reown.android.pulse.model.Event
import com.reown.android.pulse.model.generateEventId
import com.reown.android.pulse.model.properties.Props
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EventIdTest {

    @Test
    fun `generateEventId should return non-negative ids`() {
        repeat(SAMPLE_SIZE) { assertTrue(generateEventId() >= 0) }
    }

    @Test
    fun `generateEventId should not repeat ids`() {
        val ids = List(SAMPLE_SIZE) { generateEventId() }

        assertEquals(SAMPLE_SIZE, ids.toSet().size)
    }

    @Test
    fun `Event should get a random id by default`() {
        val first = Event(bundleId = "bundleId", props = Props(type = "test"))
        val second = Event(bundleId = "bundleId", props = Props(type = "test"))

        assertNotEquals(first.eventId, second.eventId)
    }

    private companion object {
        const val SAMPLE_SIZE = 100_000
    }
}

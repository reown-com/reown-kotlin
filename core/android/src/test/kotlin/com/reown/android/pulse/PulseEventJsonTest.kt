package com.reown.android.pulse

import com.reown.android.internal.common.di.AndroidCommonDITags
import com.reown.android.internal.common.di.coreCommonModule
import com.reown.android.pulse.model.Event
import com.reown.android.pulse.model.EventType
import com.reown.android.pulse.model.properties.Properties
import com.reown.android.pulse.model.properties.Props
import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication

class PulseEventJsonTest {

    // The Moshi builder PulseService's Retrofit converter is built from.
    private val moshi = koinApplication { modules(coreCommonModule()) }
        .koin.get<Moshi.Builder>(named(AndroidCommonDITags.MOSHI))
        .build()

    @Test
    fun `track events send track in type and the event name in event`() {
        assertEquals("track", EventType.TRACK)

        val json = toJson(Props(type = EventType.TRACK, event = EventType.Track.MODAL_LOADED))

        assertEquals(
            """{"eventId":1,"bundleId":"bundle","timestamp":0,"props":{"event":"MODAL_LOADED","type":"track"}}""",
            json
        )
    }

    @Test
    fun `core error events keep their serialized shape`() {
        val json = toJson(
            Props(type = EventType.Error.NO_WSS_CONNECTION, properties = Properties(trace = listOf("a", "b"), topic = "topic"))
        )

        assertEquals(
            """{"eventId":1,"bundleId":"bundle","timestamp":0,"props":{"event":"ERROR","type":"NO_WSS_CONNECTION","properties":{"trace":["a","b"],"topic":"topic"}}}""",
            json
        )
    }

    @Test
    fun `core init events keep their serialized shape`() {
        val json = toJson(Props(event = EventType.INIT, properties = Properties(clientId = "client", userAgent = "agent")))

        assertEquals(
            """{"eventId":1,"bundleId":"bundle","timestamp":0,"props":{"event":"INIT","type":"","properties":{"client_id":"client","user_agent":"agent"}}}""",
            json
        )
    }

    private fun toJson(props: Props): String =
        moshi.adapter(Event::class.java).toJson(Event(eventId = 1L, bundleId = "bundle", timestamp = 0L, props = props))
}

package com.reown.android.pulse

import com.reown.android.internal.common.di.AndroidCommonDITags
import com.reown.android.internal.common.di.coreCommonModule
import com.reown.android.pulse.model.Event
import com.reown.android.pulse.model.EventType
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
    fun `track events are sent with the lowercase track event value`() {
        assertEquals("track", EventType.TRACK)

        val json = moshi.adapter(Event::class.java).toJson(
            Event(eventId = 1L, bundleId = "bundle", timestamp = 0L, props = Props(event = EventType.TRACK, type = EventType.Track.MODAL_LOADED))
        )

        assertEquals(
            """{"eventId":1,"bundleId":"bundle","timestamp":0,"props":{"event":"track","type":"MODAL_LOADED"}}""",
            json
        )
    }
}

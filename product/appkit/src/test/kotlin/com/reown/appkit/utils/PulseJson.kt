package com.reown.appkit.utils

import com.reown.android.internal.common.di.AndroidCommonDITags
import com.reown.android.internal.common.di.coreCommonModule
import com.reown.android.pulse.model.Event
import com.reown.android.pulse.model.properties.Props
import com.squareup.moshi.Moshi
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication

/**
 * Serializes [props] the way `PulseService` sends them: an [Event] body through the Moshi
 * builder that core registers for Retrofit.
 */
internal fun pulseEventJson(props: Props): String {
    val moshi = koinApplication { modules(coreCommonModule()) }
        .koin.get<Moshi.Builder>(named(AndroidCommonDITags.MOSHI))
        .build()
    return moshi.adapter(Event::class.java).toJson(Event(eventId = 1L, bundleId = "bundle", timestamp = 0L, props = props))
}

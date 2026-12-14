@file:JvmSynthetic

package com.reown.android.pulse.model

import java.security.SecureRandom

private val secureRandom = SecureRandom()

/**
 * Random, non-negative 63-bit event id.
 *
 * Event ids must be unique across all devices so the backend can deduplicate retried events.
 * [com.reown.util.generateId] (current millis + 3 random digits) only allows 900 ids per millisecond
 * globally, so it is not used here.
 */
@JvmSynthetic
internal fun generateEventId(): Long = secureRandom.nextLong() and Long.MAX_VALUE

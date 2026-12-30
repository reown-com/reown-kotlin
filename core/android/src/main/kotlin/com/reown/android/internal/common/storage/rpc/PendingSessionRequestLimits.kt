package com.reown.android.internal.common.storage.rpc

/** How many session requests without an answer a session can have. The peer controls their number and size, and they are read on every launch. */
object PendingSessionRequestLimits {
    const val COUNT = 100
    const val SIZE_IN_BYTES = 5L * 1024 * 1024 // all the requests of the session together
}

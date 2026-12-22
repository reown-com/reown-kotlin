@file:JvmSynthetic

package com.reown.appkit.utils

import com.reown.android.internal.common.exception.NoConnectivityException
import com.reown.android.internal.common.exception.NoInternetConnectionException
import com.reown.android.internal.common.exception.UnableToConnectToWebsocketException
import com.reown.android.pulse.model.EventType
import com.reown.android.pulse.model.properties.Properties
import com.reown.android.pulse.model.properties.Props
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * Fixed vocabulary for the free-text `message` field of AppKit telemetry events.
 *
 * Raw exception messages and wallet-written rejection reasons must never reach telemetry:
 * reasons are derived from exception types only, never from message text.
 */
internal object TelemetryReason {
    const val MAX_LENGTH = 64

    const val USER_REJECTED = "user_rejected"
    const val NO_CONNECTION = "no_connection"
    const val RELAY_ERROR = "relay_error"
    const val TIMEOUT = "timeout"
    const val NETWORK_ERROR = "network_error"
    const val UNKNOWN_ERROR = "unknown_error"

    fun fromThrowable(throwable: Throwable): String = when (throwable) {
        is SocketTimeoutException,
        is TimeoutException,
        is TimeoutCancellationException -> TIMEOUT

        is NoInternetConnectionException -> NO_CONNECTION
        is NoConnectivityException,
        is UnableToConnectToWebsocketException -> RELAY_ERROR

        is IOException -> NETWORK_ERROR
        else -> UNKNOWN_ERROR
    }

    fun sanitize(reason: String): String = reason.take(MAX_LENGTH)
}

internal fun connectErrorProps(throwable: Throwable): Props =
    connectErrorProps(TelemetryReason.fromThrowable(throwable))

internal fun sessionRejectedProps(): Props =
    trackProps(EventType.Track.USER_REJECTED, TelemetryReason.USER_REJECTED)

private fun connectErrorProps(reason: String): Props =
    trackProps(EventType.Track.CONNECT_ERROR, reason)

private fun trackProps(event: String, reason: String): Props =
    Props(type = EventType.TRACK, event = event, properties = Properties(message = TelemetryReason.sanitize(reason)))

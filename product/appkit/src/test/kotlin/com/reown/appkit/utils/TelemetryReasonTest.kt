package com.reown.appkit.utils

import com.reown.android.internal.common.exception.GenericException
import com.reown.android.internal.common.exception.NoInternetConnectionException
import com.reown.android.internal.common.exception.NoRelayConnectionException
import com.reown.android.internal.common.exception.UnableToConnectToWebsocketException
import com.reown.android.pulse.model.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException

class TelemetryReasonTest {

    @Test
    fun `fromThrowable maps exception types to the fixed vocabulary`() {
        assertEquals(TelemetryReason.TIMEOUT, TelemetryReason.fromThrowable(SocketTimeoutException(SECRET)))
        assertEquals(TelemetryReason.TIMEOUT, TelemetryReason.fromThrowable(TimeoutException(SECRET)))
        assertEquals(TelemetryReason.NO_CONNECTION, TelemetryReason.fromThrowable(NoInternetConnectionException(SECRET)))
        assertEquals(TelemetryReason.RELAY_ERROR, TelemetryReason.fromThrowable(NoRelayConnectionException(SECRET)))
        assertEquals(TelemetryReason.RELAY_ERROR, TelemetryReason.fromThrowable(UnableToConnectToWebsocketException(SECRET)))
        assertEquals(TelemetryReason.NETWORK_ERROR, TelemetryReason.fromThrowable(IOException(SECRET)))
        assertEquals(TelemetryReason.UNKNOWN_ERROR, TelemetryReason.fromThrowable(GenericException(SECRET)))
        assertEquals(TelemetryReason.UNKNOWN_ERROR, TelemetryReason.fromThrowable(IllegalStateException()))
    }

    @Test
    fun `connectErrorProps never carries the raw exception message`() {
        val props = connectErrorProps(IllegalStateException("Creating Pairing failed: $SECRET"))

        assertEquals(EventType.TRACK, props.type)
        assertEquals(EventType.Track.CONNECT_ERROR, props.event)
        assertEquals(TelemetryReason.UNKNOWN_ERROR, props.properties?.message)
        assertFalse(props.toString().contains(SECRET))
    }

    @Test
    fun `CONNECT_ERROR serializes with the event name in event and track in type`() {
        val json = pulseEventJson(connectErrorProps(IllegalStateException(SECRET)))

        assertEquals(
            """{"eventId":1,"bundleId":"bundle","timestamp":0,"props":{"event":"CONNECT_ERROR","type":"track","properties":{"message":"unknown_error"}}}""",
            json
        )
    }

    @Test
    fun `USER_REJECTED serializes with the event name in event and track in type`() {
        val json = pulseEventJson(sessionRejectedProps())

        assertEquals(
            """{"eventId":1,"bundleId":"bundle","timestamp":0,"props":{"event":"USER_REJECTED","type":"track","properties":{"message":"user_rejected"}}}""",
            json
        )
    }

    @Test
    fun `connectErrorProps classifies relay failures`() {
        val props = connectErrorProps(NoRelayConnectionException("No connection to $SECRET"))

        assertEquals(TelemetryReason.RELAY_ERROR, props.properties?.message)
    }

    @Test
    fun `sessionRejectedProps sends a USER_REJECTED event with the fixed user_rejected reason`() {
        val props = sessionRejectedProps()

        assertEquals(EventType.TRACK, props.type)
        assertEquals(EventType.Track.USER_REJECTED, props.event)
        assertEquals("USER_REJECTED", props.event)
        assertEquals(TelemetryReason.USER_REJECTED, props.properties?.message)
    }

    @Test
    fun `reason values match the vocabulary shared with POS`() {
        assertEquals("user_rejected", TelemetryReason.USER_REJECTED)
        assertEquals("timeout", TelemetryReason.TIMEOUT)
        assertEquals("no_connection", TelemetryReason.NO_CONNECTION)
        assertEquals("relay_error", TelemetryReason.RELAY_ERROR)
        assertEquals("network_error", TelemetryReason.NETWORK_ERROR)
        assertEquals("unknown_error", TelemetryReason.UNKNOWN_ERROR)
        assertEquals(64, TelemetryReason.MAX_LENGTH)
    }

    @Test
    fun `sanitize enforces the max length`() {
        val long = "x".repeat(TelemetryReason.MAX_LENGTH * 3)

        assertEquals(TelemetryReason.MAX_LENGTH, TelemetryReason.sanitize(long).length)
        assertEquals(TelemetryReason.USER_REJECTED, TelemetryReason.sanitize(TelemetryReason.USER_REJECTED))
    }

    private companion object {
        const val SECRET = "SECRET_RAW_0xdeadbeef"
    }
}

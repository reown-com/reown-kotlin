package com.walletconnect.pos.api

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Fixed vocabulary for the free-text fields of POS telemetry: the `message` of pulse error
 * events and the `error_message` of ingest `payment_failed` events.
 *
 * Raw exception messages and server response bodies must never reach telemetry:
 * reasons are derived from exception types and HTTP status codes only.
 */
internal object PulseErrorReason {
    const val MAX_LENGTH = 64

    const val TIMEOUT = "timeout"
    const val NO_CONNECTION = "no_connection"
    const val TLS_ERROR = "tls_error"
    const val NETWORK_ERROR = "network_error"
    const val PARSE_ERROR = "parse_error"
    const val UNKNOWN_ERROR = "unknown_error"
    private const val SERVER_ERROR_PREFIX = "server_error:"

    fun fromException(exception: Throwable): String = when (exception) {
        // Moshi's JsonEncodingException extends IOException, so match parse failures first.
        is JsonEncodingException,
        is JsonDataException -> PARSE_ERROR

        is SocketTimeoutException -> TIMEOUT
        is UnknownHostException,
        is ConnectException -> NO_CONNECTION
        is SSLException -> TLS_ERROR
        is IOException -> NETWORK_ERROR
        else -> UNKNOWN_ERROR
    }

    fun serverError(httpStatus: Int): String = "$SERVER_ERROR_PREFIX$httpStatus"

    fun sanitize(reason: String): String = reason.take(MAX_LENGTH)
}

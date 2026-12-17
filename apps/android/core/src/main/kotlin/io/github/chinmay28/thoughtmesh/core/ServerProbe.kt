package io.github.chinmay28.thoughtmesh.core

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** What one look at a server's `GET /api/health` found. */
sealed interface ProbeResult {
    /** A Thought Mesh answered "ok". */
    data class Healthy(val version: String) : ProbeResult

    /** Anything else, with why in plain words ("timed out", "HTTP 503", …). */
    data class Down(val reason: String) : ProbeResult
}

/** Why a server counts as unreachable, worded for the journal and the notice. */
object Reasons {
    const val TIMED_OUT = "timed out"
    const val REFUSED = "connection refused"
    const val NAME_NOT_FOUND = "name not found"
    const val NO_ROUTE = "no route to the server"
    const val NOT_THOUGHT_MESH = "not a Thought Mesh server"
    const val CERTIFICATE = "secure connection failed"

    fun http(status: Int) = "HTTP $status"

    /** The words for a failed connection. */
    fun of(e: Throwable): String = when (e) {
        is SocketTimeoutException -> TIMED_OUT
        is UnknownHostException -> NAME_NOT_FOUND
        is ConnectException -> if (e.message?.contains("timed out", ignoreCase = true) == true) TIMED_OUT else REFUSED
        is NoRouteToHostException -> NO_ROUTE
        is SSLException -> CERTIFICATE
        else -> "network error" + (e.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "")
    }
}

/**
 * Looks at a server's health endpoint, with short timeouts, the way failover
 * needs it: not just "up or not" but why not, in words.
 */
object ServerProbe {
    const val CONNECT_TIMEOUT_MS = 5_000
    const val READ_TIMEOUT_MS = 5_000

    fun check(origin: Origin, connectTimeoutMs: Int = CONNECT_TIMEOUT_MS, readTimeoutMs: Int = READ_TIMEOUT_MS): ProbeResult = try {
        val conn = URL(origin.url("/api/health")).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            val status = conn.responseCode
            if (status != 200) {
                ProbeResult.Down(Reasons.http(status))
            } else {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                Health.version(body)?.let { ProbeResult.Healthy(it) } ?: ProbeResult.Down(Reasons.NOT_THOUGHT_MESH)
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: IOException) {
        ProbeResult.Down(Reasons.of(e))
    } catch (e: RuntimeException) {
        ProbeResult.Down(Reasons.of(e))
    }
}

/**
 * The web view's main-frame load errors, as failover reads them. The codes
 * are WebViewClient's ERROR_* constants, mirrored so this stays plain Kotlin.
 * Only failures to reach the server count; an HTTP error page from the
 * server itself never arrives here, and a bad address or an unsupported
 * scheme says nothing about whether the server is up.
 */
object PageError {
    const val ERROR_UNKNOWN = -1
    const val ERROR_HOST_LOOKUP = -2
    const val ERROR_CONNECT = -6
    const val ERROR_IO = -7
    const val ERROR_TIMEOUT = -8

    /** Whether a load failing with [code] means the server may be unreachable. */
    fun counts(code: Int): Boolean = code in setOf(ERROR_UNKNOWN, ERROR_HOST_LOOKUP, ERROR_CONNECT, ERROR_IO, ERROR_TIMEOUT)

    fun reason(code: Int, description: String?): String = when (code) {
        ERROR_HOST_LOOKUP -> Reasons.NAME_NOT_FOUND
        ERROR_CONNECT -> Reasons.REFUSED
        ERROR_TIMEOUT -> Reasons.TIMED_OUT
        else -> description?.takeIf { it.isNotBlank() }?.let { "network error: $it" } ?: "network error"
    }
}

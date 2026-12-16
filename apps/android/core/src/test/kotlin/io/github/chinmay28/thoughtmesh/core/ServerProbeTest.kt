package io.github.chinmay28.thoughtmesh.core

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** [ServerProbe] against real HTTP servers on this machine's loopback. */
class ServerProbeTest {
    private val closers = mutableListOf<() -> Unit>()

    @After
    fun tearDown() = closers.reversed().forEach { runCatching(it) }

    private fun serve(status: Int, body: String): Origin {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/api/health") { ex ->
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
            ex.close()
        }
        server.start()
        closers += { server.stop(0) }
        return Origin("http", "127.0.0.1", server.address.port)
    }

    @Test
    fun aThoughtMeshAnsweringOkIsHealthy() {
        val o = serve(200, """{"status":"ok","version":"v2026.12.1"}""")
        assertEquals(ProbeResult.Healthy("v2026.12.1"), ServerProbe.check(o))
    }

    @Test
    fun anotherAppIsNotAThoughtMeshServer() {
        val o = serve(200, """{"hello":"world"}""")
        assertEquals(ProbeResult.Down("not a Thought Mesh server"), ServerProbe.check(o))
        val html = serve(200, "<html>router login</html>")
        assertEquals(ProbeResult.Down("not a Thought Mesh server"), ServerProbe.check(html))
    }

    @Test
    fun anHttpErrorSaysWhichOne() {
        assertEquals(ProbeResult.Down("HTTP 503"), ServerProbe.check(serve(503, "busy")))
        assertEquals(ProbeResult.Down("HTTP 404"), ServerProbe.check(serve(404, "")))
    }

    @Test
    fun aClosedPortIsRefused() {
        val port = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(ProbeResult.Down("connection refused"), ServerProbe.check(Origin("http", "127.0.0.1", port)))
    }

    @Test
    fun aServerThatNeverAnswersTimesOut() {
        // Accepts the connection (the backlog does) and never says a word.
        val silent = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        closers += { silent.close() }
        val started = System.nanoTime()
        val r = ServerProbe.check(Origin("http", "127.0.0.1", silent.localPort), connectTimeoutMs = 300, readTimeoutMs = 300)
        assertEquals(ProbeResult.Down("timed out"), r)
        assertTrue("gave up promptly", System.nanoTime() - started < 5_000_000_000L)
    }

    @Test
    fun failuresAreWordedPlainly() {
        assertEquals("timed out", Reasons.of(SocketTimeoutException("connect timed out")))
        assertEquals("timed out", Reasons.of(ConnectException("Connection timed out")))
        assertEquals("connection refused", Reasons.of(ConnectException("Connection refused")))
        assertEquals("name not found", Reasons.of(UnknownHostException("pi.local")))
        assertEquals("secure connection failed", Reasons.of(SSLHandshakeException("bad cert")))
        assertEquals("network error: reset", Reasons.of(java.io.IOException("reset")))
        assertEquals("network error", Reasons.of(java.io.IOException()))
    }

    @Test
    fun pageErrorsThatMeanUnreachable() {
        assertTrue(PageError.counts(PageError.ERROR_HOST_LOOKUP))
        assertTrue(PageError.counts(PageError.ERROR_CONNECT))
        assertTrue(PageError.counts(PageError.ERROR_TIMEOUT))
        assertTrue(PageError.counts(PageError.ERROR_IO))
        assertTrue(PageError.counts(PageError.ERROR_UNKNOWN))
        // Bad URL, unsupported scheme, too many redirects, auth: not about reachability.
        for (code in listOf(-12, -10, -9, -4, -5, -3, -11)) assertTrue(code.toString(), !PageError.counts(code))
        assertEquals("name not found", PageError.reason(PageError.ERROR_HOST_LOOKUP, "net::ERR_NAME_NOT_RESOLVED"))
        assertEquals("connection refused", PageError.reason(PageError.ERROR_CONNECT, null))
        assertEquals("timed out", PageError.reason(PageError.ERROR_TIMEOUT, null))
        assertEquals("network error: net::ERR_ADDRESS_UNREACHABLE", PageError.reason(PageError.ERROR_UNKNOWN, "net::ERR_ADDRESS_UNREACHABLE"))
    }
}

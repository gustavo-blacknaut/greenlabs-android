package me.blacknaut.greenlabs

import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenStreamServerTest {
    private fun connectAndReadHeaders(port: Int, path: String, receiveBuffer: Int = 64 * 1024): Pair<Socket, String> {
        val socket = Socket()
        socket.receiveBufferSize = receiveBuffer
        socket.soTimeout = 3000
        socket.connect(InetSocketAddress("127.0.0.1", port))
        socket.getOutputStream().write("GET $path HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        val input = socket.getInputStream()
        val headers = StringBuilder()
        while (!headers.endsWith("\r\n\r\n")) {
            val byte = input.read()
            check(byte >= 0) { "Unexpected EOF while reading headers: $headers" }
            headers.append(byte.toChar())
        }
        return socket to headers.toString()
    }

    @Test
    fun slowViewerDoesNotBlockCaptureOrOtherViewer() {
        val server = ScreenStreamServer()
        val port = server.start()
        val (slow, slowHeaders) = connectAndReadHeaders(port, "/stream?token=${server.sessionToken}", 1024)
        val (healthy, healthyHeaders) = connectAndReadHeaders(port, "/${server.sessionToken}/stream", 1024 * 1024)
        assertTrue(slowHeaders.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(healthyHeaders.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(
            "CORS must be restricted to local asset server origin",
            slowHeaders.contains("Access-Control-Allow-Origin: ${ScreenStreamServer.DEFAULT_ALLOWED_ORIGIN}\r\n"),
        )
        val received = AtomicInteger()
        val reader = Thread {
            try {
                val input = DataInputStream(healthy.getInputStream())
                while (!healthy.isClosed) {
                    val size = input.readInt()
                    check(size == 1024 * 1024)
                    input.readFully(ByteArray(size))
                    received.incrementAndGet()
                }
            } catch (_: Exception) {
                // Closing the server/socket terminates the reader.
            }
        }
        reader.isDaemon = true
        reader.start()
        try {
            val frame = ByteArray(1024 * 1024)
            val start = System.nanoTime()
            repeat(100) { server.pushFrame(frame); Thread.sleep(10) }
            assertTrue("capture blocked on a viewer", System.nanoTime() - start < 4_000_000_000L)
            val deadline = System.nanoTime() + 3_000_000_000L
            while (received.get() < 10 && System.nanoTime() < deadline) Thread.sleep(10)
            assertTrue("healthy viewer stopped receiving", received.get() >= 10)
        } finally {
            server.stop()
            slow.close()
            healthy.close()
            reader.join(3000)
        }
    }

    @Test
    fun rejectsMissingAndInvalidTokenWith403() {
        val server = ScreenStreamServer()
        val port = server.start()
        try {
            val (noTokenSocket, noTokenHeaders) = connectAndReadHeaders(port, "/stream")
            noTokenSocket.close()
            assertTrue(
                "Missing token should return 403, got: $noTokenHeaders",
                noTokenHeaders.startsWith("HTTP/1.1 403 Forbidden\r\n"),
            )

            val (wrongQuerySocket, wrongQueryHeaders) = connectAndReadHeaders(port, "/stream?token=invalid-token")
            wrongQuerySocket.close()
            assertTrue(
                "Invalid query token should return 403, got: $wrongQueryHeaders",
                wrongQueryHeaders.startsWith("HTTP/1.1 403 Forbidden\r\n"),
            )

            val (wrongPathSocket, wrongPathHeaders) = connectAndReadHeaders(port, "/invalid-token/stream")
            wrongPathSocket.close()
            assertTrue(
                "Invalid path token should return 403, got: $wrongPathHeaders",
                wrongPathHeaders.startsWith("HTTP/1.1 403 Forbidden\r\n"),
            )
        } finally {
            server.stop()
        }
    }

    @Test
    fun resolveCaptureSizeAdaptsToPortraitAndLandscape() {
        // Portrait 1080x2400 with 1280x720 requested -> portrait aspect ratio, even dimensions
        val (pw, ph) = ScreenCaptureService.resolveCaptureSize(1280, 720, 1080, 2400)
        assertTrue("portrait width ($pw) must be smaller than height ($ph)", pw < ph)
        assertEquals(576, pw)
        assertEquals(1280, ph)

        // Landscape 2400x1080 with 1280x720 requested -> landscape aspect ratio, even dimensions
        val (lw, lh) = ScreenCaptureService.resolveCaptureSize(1280, 720, 2400, 1080)
        assertTrue("landscape width ($lw) must be larger than height ($lh)", lw > lh)
        assertEquals(1280, lw)
        assertEquals(576, lh)

        // Standard 16:9 portrait 1080x1920 -> 720x1280
        val (p16w, p16h) = ScreenCaptureService.resolveCaptureSize(1280, 720, 1080, 1920)
        assertEquals(720, p16w)
        assertEquals(1280, p16h)
    }
}

package com.flitio.server

import com.flitio.storage.FileErrorCode
import com.flitio.storage.FileMetadata
import com.flitio.storage.FileStore
import com.flitio.storage.FileStoreException
import com.flitio.storage.OpenedFile
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Socket

/**
 * `Expect: 100-continue` against a **real** CIO socket (issue #34, second symptom):
 * `testApplication` never exercises the engine's 100-continue handler or the
 * connection pipeline, so this test speaks raw HTTP over a `java.net.Socket`.
 *
 * Scenario from the issue: the store refuses the row insert (500
 * `storage_unavailable`) *before* a single body byte is read, while the client
 * (curl with `Expect: 100-continue`, the default for larger bodies) is still
 * sending the file. The final response must arrive without a timeout.
 */
@RunWith(RobolectricTestRunner::class)
class UploadExpectContinueTest {
    private lateinit var server: EmbeddedServer<*, *>
    private var port = 0

    @Before
    fun setUp() {
        server =
            embeddedServer(factory = CIO, port = 0, host = "127.0.0.1") {
                routing {
                    uploadHandler(
                        repository = FailingStore(),
                        availableBytes = { 100L * 1024 * 1024 * 1024 },
                    )
                }
            }.start(wait = false)
        port =
            runBlocking {
                server.engine
                    .resolvedConnectors()
                    .first()
                    .port
            }
        assertTrue("server did not bind an ephemeral port", port > 0)
    }

    @After
    fun tearDown() {
        server.stop(gracePeriodMillis = 0, timeoutMillis = 1000)
    }

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `insert failure answers 500 without waiting for Expect-continue body`() {
        val exchange = post(expectContinue = true)

        assertTrue(
            "expected '100 Continue' first, got: ${exchange.summary()}",
            exchange.firstLine.contains("100 Continue"),
        )
        assertFinal500(exchange)
        assertTrue(
            "final 500 took ${exchange.finalAfterBodyMillis} ms after the body — " +
                "must not wait for a timeout, got: ${exchange.summary()}",
            exchange.finalAfterBodyMillis < RESPONSE_DEADLINE_MILLIS,
        )
    }

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `insert failure answers 500 without Expect header`() {
        val exchange = post(expectContinue = false)

        assertFinal500(exchange)
        assertTrue(
            "final 500 took ${exchange.finalAfterBodyMillis} ms after the body, " +
                "got: ${exchange.summary()}",
            exchange.finalAfterBodyMillis < RESPONSE_DEADLINE_MILLIS,
        )
    }

    /**
     * The issue's device hung with a *large* body: the client sends the file in
     * chunks (as over Wi-Fi) and must still get the 500 right after the upload
     * finishes — not after a curl `--max-time` timeout.
     */
    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `insert failure answers 500 for a chunked slow body with Expect-continue`() {
        val exchange = post(expectContinue = true, chunkDelayMillis = 50)

        assertFinal500(exchange)
        assertTrue(
            "final 500 took ${exchange.finalAfterBodyMillis} ms after the body — " +
                "must follow the upload promptly, got: ${exchange.summary()}",
            exchange.finalAfterBodyMillis < RESPONSE_DEADLINE_MILLIS,
        )
    }

    /**
     * The sharpest form of the issue's symptom: the client sends only the
     * multipart part headers (enough for `readPart()` to yield the file item and
     * the insert to fail) and then **never sends the file payload**. The final
     * 500 must still arrive — before, not after, the body is drained. With the
     * old drain-before-respond order this test times out in `readLine`.
     */
    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `insert failure answers 500 before the file payload is sent`() {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = READ_TIMEOUT_MILLIS
            val out = socket.getOutputStream()
            val input = socket.getInputStream()

            val body = multipartBody()
            out.write(requestHeaders(body.size, expectContinue = true).encodeToByteArray())
            out.flush()

            val firstLine = readLine(input)
            assertTrue(
                "expected '100 Continue' first, got: $firstLine",
                firstLine.contains("100 Continue"),
            )

            // Part headers only — the BODY_SIZE payload never leaves the client.
            out.write(partHead())
            out.flush()

            // Collect the response inside a bounded window: with the old
            // drain-before-respond order nothing ever arrives here and the
            // window simply closes with an empty buffer.
            val received = StringBuilder()
            socket.soTimeout = RESPONSE_DEADLINE_MILLIS.toInt()
            val buf = ByteArray(1024)
            try {
                while (!received.contains("storage_unavailable")) {
                    val n = input.read(buf)
                    if (n == -1) break
                    received.append(buf.decodeToString(0, n))
                }
            } catch (e: java.net.SocketTimeoutException) {
                // no response within the deadline — the assertions report it
            }

            val text = received.toString()
            assertTrue(
                "expected a final 500 without sending the payload within " +
                    "${RESPONSE_DEADLINE_MILLIS}ms, got: ${text.take(300)}",
                text.contains("HTTP/1.1 500"),
            )
            assertTrue(
                "expected storage_unavailable, got: ${text.take(300)}",
                text.contains("storage_unavailable"),
            )
        }
    }

    private fun assertFinal500(exchange: Exchange) {
        assertTrue(
            "expected a final 500, got: ${exchange.summary()}",
            exchange.finalStatus.startsWith("HTTP/1.1 500"),
        )
        assertTrue(
            "expected storage_unavailable in the body, got: ${exchange.summary()}",
            exchange.body.contains("storage_unavailable"),
        )
    }

    // ------------------------------------------------------------- raw client

    private data class Exchange(
        val firstLine: String,
        val finalStatus: String,
        val body: String,
        val finalAfterBodyMillis: Long,
    ) {
        fun summary(): String =
            "firstLine='$firstLine' finalStatus='$finalStatus' " +
                "finalAfterBodyMillis=$finalAfterBodyMillis body=${body.take(200)}"
    }

    private fun partHead(): ByteArray =
        (
            "--$BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"file\"; filename=\"probe.bin\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n"
        ).encodeToByteArray()

    private fun partTail(): ByteArray = "\r\n--$BOUNDARY--\r\n".encodeToByteArray()

    private fun multipartBody(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(partHead())
        out.write(ByteArray(BODY_SIZE))
        out.write(partTail())
        return out.toByteArray()
    }

    private fun requestHeaders(
        bodySize: Int,
        expectContinue: Boolean,
    ): String {
        val sb = StringBuilder()
        sb.append("POST /upload HTTP/1.1\r\n")
        sb.append("Host: 127.0.0.1:$port\r\n")
        sb.append("Content-Type: multipart/form-data; boundary=$BOUNDARY\r\n")
        sb.append("Content-Length: $bodySize\r\n")
        if (expectContinue) sb.append("Expect: 100-continue\r\n")
        sb.append("Connection: close\r\n")
        sb.append("\r\n")
        return sb.toString()
    }

    private fun post(
        expectContinue: Boolean,
        chunkDelayMillis: Long = 0,
    ): Exchange {
        val body = multipartBody()
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = READ_TIMEOUT_MILLIS
            val out = socket.getOutputStream()
            val input = socket.getInputStream()

            out.write(requestHeaders(body.size, expectContinue).encodeToByteArray())
            out.flush()

            val firstLine =
                if (expectContinue) {
                    // The engine answers the Expect header before the body is sent.
                    val line = readLine(input)
                    check(line.contains("100 Continue")) {
                        "expected '100 Continue' first, got: $line"
                    }
                    line
                } else {
                    // Without Expect the response may already be racing the body.
                    ""
                }

            // Send the body exactly the way curl does: only after 100 Continue,
            // optionally in chunks (Wi-Fi-like pacing).
            if (chunkDelayMillis > 0) {
                var offset = 0
                while (offset < body.size) {
                    val end = minOf(offset + CHUNK, body.size)
                    out.write(body, offset, end - offset)
                    out.flush()
                    offset = end
                    Thread.sleep(chunkDelayMillis)
                }
            } else {
                out.write(body)
                out.flush()
            }
            val bodySentAt = System.currentTimeMillis()

            // Without Expect the status line may have arrived before the body was
            // fully sent — the first non-empty line is the final status (no 1xx
            // is possible: the request carried no Expect header).
            val statusLine =
                if (expectContinue) {
                    readFinalStatus(input)
                } else {
                    var line = readLine(input)
                    if (line.isEmpty()) line = readLine(input)
                    line
                }
            val finalAt = System.currentTimeMillis()

            // Skip response headers (the empty line ends them), then the body.
            var line = readLine(input)
            while (line.isNotEmpty()) {
                line = readLine(input)
            }
            val responseBody = input.readBytes().toString(Charsets.UTF_8)

            return Exchange(
                firstLine = firstLine,
                finalStatus = statusLine,
                body = responseBody,
                finalAfterBodyMillis = finalAt - bodySentAt,
            )
        }
    }

    /** Reads lines until a non-1xx `HTTP/1.1` status line arrives. */
    private fun readFinalStatus(input: InputStream): String {
        while (true) {
            val line = readLine(input)
            if (line.startsWith("HTTP/") && !line.startsWith("HTTP/1.1 1")) return line
            if (line.isEmpty()) continue
            if (line.startsWith("HTTP/1.1 1")) continue // 1xx interim response
            return line
        }
    }

    private fun readLine(input: InputStream): String {
        val bytes = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b != '\r'.code) bytes.append(b.toChar())
        }
        return bytes.toString()
    }

    /** A store that refuses every insert — the device's MediaStore in issue #34. */
    private class FailingStore : FileStore {
        override fun getFileMetadata(id: String): FileMetadata? = null

        override fun getVisibleFiles(): List<FileMetadata> = emptyList()

        override fun openFile(id: String): OpenedFile? = null

        override fun hideFile(id: String): Boolean = false

        override fun saveFile(
            fileName: String,
            contentLength: Long?,
            inputStream: () -> InputStream,
            maxBytes: Long,
            mime: String?,
            dir: String,
        ): String = throw FileStoreException(FileErrorCode.FILE_INSERT_FAILED)
    }

    companion object {
        private const val BOUNDARY = "flitioExpectBoundary"
        private const val BODY_SIZE = 256 * 1024
        private const val CHUNK = 16 * 1024

        /** Mirrors the issue's reproductions (curl timeouts were 8 s and 20 s). */
        private const val READ_TIMEOUT_MILLIS = 8_000
        private const val RESPONSE_DEADLINE_MILLIS = 3_000L
        private const val TEST_TIMEOUT_MILLIS = 60_000L
    }
}

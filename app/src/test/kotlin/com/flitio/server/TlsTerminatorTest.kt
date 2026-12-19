package com.flitio.server

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.concurrent.LinkedBlockingQueue
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issue #45 end-to-end on a plain JVM: a real [TlsTerminator] in front of a
 * real (minimal) HTTP backend — TLS round-trip, the cleartext→301 migration,
 * rejection of foreign hosts/ports, a 1 MiB payload and concurrency.
 *
 * The device identity is stood in by a software key through the same
 * [TlsKeyManager] the AndroidKeyStore path builds, so only the keystore glue
 * itself stays untested here.
 */
class TlsTerminatorTest {
    private lateinit var backend: ServerSocket
    private lateinit var terminator: TlsTerminator
    private val backendHeads = LinkedBlockingQueue<String>()

    /** Bodies the backend serves, keyed by request path. */
    private val bigBody = ByteArray(BIG_BODY_BYTES) { i -> ((i * 31) and 0xFF).toByte() }

    @Before
    fun setUp() {
        backend = startBackend()
        terminator = TlsTerminator(testKeyManager())
        terminator.bind(0)
        terminator.startAccepting(backend.localPort)
    }

    @After
    fun tearDown() {
        terminator.close()
        backend.close()
    }

    // --- TLS -----------------------------------------------------------------

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `TLS request reaches the backend and the answer comes back`() {
        val port = terminator.boundPort
        val socket = tlsClient(port)
        socket.getOutputStream().apply {
            write(request("GET /hello HTTP/1.1", port))
            flush()
        }

        val response = socket.getInputStream().readAllText()
        socket.close()

        assertTrue("status line: $response", response.startsWith("HTTP/1.1 200"))
        assertTrue("body: $response", response.contains("hello-from-backend"))
        assertEquals("the backend saw the forwarded head", "GET /hello HTTP/1.1", backendHeads.take().lines().first())
    }

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `one megabyte round-trips through TLS unbroken`() {
        val port = terminator.boundPort
        val socket = tlsClient(port)
        socket.getOutputStream().apply {
            write(request("GET /big HTTP/1.1", port))
            flush()
        }

        val response = socket.getInputStream().readAllBytes()
        socket.close()

        val separator = indexOfHeaderEnd(response)
        assertTrue("headers terminated", separator >= 0)
        val body = response.copyOfRange(separator + 4, response.size)
        assertEquals("length survived the relay", bigBody.size, body.size)
        assertArrayEquals("bytes survived the relay", bigBody, body)
    }

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `eight parallel TLS requests all get their answer`() {
        val port = terminator.boundPort
        val failures = LinkedBlockingQueue<String>()

        val workers =
            (1..8).map {
                thread(isDaemon = true) {
                    runCatching {
                        val socket = tlsClient(port)
                        socket.getOutputStream().apply {
                            write(request("GET /hello HTTP/1.1", port))
                            flush()
                        }
                        val response = socket.getInputStream().readAllText()
                        socket.close()
                        check(response.startsWith("HTTP/1.1 200")) { "status: $response" }
                    }.onFailure { failures.offer(it.message ?: it.javaClass.simpleName) }
                }
            }
        workers.forEach { it.join(TEST_TIMEOUT_MILLIS) }

        assertTrue("failed workers: ${failures.toList()}", failures.isEmpty())
    }

    // --- cleartext migration (issue #45) --------------------------------------

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `plain HTTP on the TLS port answers 301 to the same host and path`() {
        val port = terminator.boundPort
        val socket = Socket("127.0.0.1", port).apply { soTimeout = CLIENT_TIMEOUT_MILLIS }
        socket.getOutputStream().apply {
            write("GET /old/path?q=1 HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n".toByteArray())
            flush()
        }

        val response = socket.getInputStream().readAllText()
        socket.close()

        assertTrue("status: $response", response.startsWith("HTTP/1.1 301"))
        assertTrue(
            "location: $response",
            response.contains("Location: https://127.0.0.1:$port/old/path?q=1"),
        )
        assertTrue("no-store per spec #1", response.contains("Cache-Control: no-store"))
    }

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `plain HTTP with a foreign Host is dropped without a byte`() {
        val port = terminator.boundPort
        val socket = Socket("127.0.0.1", port).apply { soTimeout = CLIENT_TIMEOUT_MILLIS }
        socket.getOutputStream().apply {
            write("GET / HTTP/1.1\r\nHost: evil.com\r\n\r\n".toByteArray())
            flush()
        }

        val response = socket.getInputStream().readAllBytes()
        socket.close()

        assertEquals("no redirect to a foreign host", 0, response.size)
    }

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `plain HTTP with a foreign port is dropped without a byte`() {
        val port = terminator.boundPort
        val socket = Socket("127.0.0.1", port).apply { soTimeout = CLIENT_TIMEOUT_MILLIS }
        socket.getOutputStream().apply {
            write("GET / HTTP/1.1\r\nHost: 127.0.0.1:9999\r\n\r\n".toByteArray())
            flush()
        }

        val response = socket.getInputStream().readAllBytes()
        socket.close()

        assertEquals("no redirect to a foreign port", 0, response.size)
    }

    @Test(timeout = TEST_TIMEOUT_MILLIS)
    fun `garbage on the TLS port is dropped without a byte`() {
        val port = terminator.boundPort
        val socket = Socket("127.0.0.1", port).apply { soTimeout = CLIENT_TIMEOUT_MILLIS }
        socket.getOutputStream().apply {
            write(byteArrayOf(0x00, 0x01, 0x02, 0x03))
            flush()
        }

        val response = socket.getInputStream().readAllBytes()
        socket.close()

        assertEquals(0, response.size)
    }

    // --- redirectLocation: the pure gate ---------------------------------------

    @Test
    fun `redirectLocation keeps path and query`() {
        val head = "GET /a/b?x=1 HTTP/1.1\r\nHost: flitio-ab12.local:27345\r\n\r\n".toByteArray()

        assertEquals(
            "https://flitio-ab12.local:27345/a/b?x=1",
            redirectLocation(head, expectedPort = 27345),
        )
    }

    @Test
    fun `redirectLocation normalises absolute-form targets`() {
        val head =
            (
                "GET http://flitio-ab12.local:27345/deep/path HTTP/1.1\r\n" +
                    "Host: flitio-ab12.local:27345\r\n\r\n"
            ).toByteArray()

        assertEquals(
            "https://flitio-ab12.local:27345/deep/path",
            redirectLocation(head, expectedPort = 27345),
        )
    }

    @Test
    fun `redirectLocation drops incomplete, foreign and portless heads`() {
        assertNull(
            "no terminator yet",
            redirectLocation("GET / HTTP/1.1\r\nHost: x".toByteArray(), 27345),
        )
        assertNull(
            "foreign host",
            redirectLocation("GET / HTTP/1.1\r\nHost: evil.com\r\n\r\n".toByteArray(), 27345),
        )
        assertNull(
            "foreign port",
            redirectLocation("GET / HTTP/1.1\r\nHost: localhost:80\r\n\r\n".toByteArray(), 27345),
        )
        assertNull(
            "no Host header",
            redirectLocation("GET / HTTP/1.1\r\n\r\n".toByteArray(), 27345),
        )
        assertNull(
            "garbage",
            redirectLocation("not http at all\r\n\r\n".toByteArray(), 27345),
        )
    }

    // --- fixtures ---------------------------------------------------------------

    /** Minimal HTTP backend: records request heads, serves a fixed or 1 MiB body. */
    private fun startBackend(): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val connection =
                    try {
                        server.accept()
                    } catch (e: IOException) {
                        break
                    }
                thread(isDaemon = true) {
                    try {
                        val head = readHead(connection.getInputStream())
                        backendHeads.offer(head)
                        val output = connection.getOutputStream()
                        val body =
                            if (head.startsWith("GET /big ")) {
                                bigBody
                            } else {
                                "hello-from-backend".toByteArray()
                            }
                        output.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: ${body.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                            ).toByteArray(),
                        )
                        output.write(body)
                        output.flush()
                    } catch (e: IOException) {
                        // client gone; closing below
                    } finally {
                        runCatching { connection.close() }
                    }
                }
            }
        }
        return server
    }

    private fun readHead(input: InputStream): String {
        val bytes = ByteArrayOutputStream()
        while (bytes.size() < MAX_HEAD_BYTES) {
            val byte = input.read()
            if (byte < 0) break
            bytes.write(byte)
            val soFar = bytes.toByteArray()
            if (soFar.size >= 4 &&
                soFar[soFar.size - 4] == '\r'.code.toByte() &&
                soFar[soFar.size - 3] == '\n'.code.toByte() &&
                soFar[soFar.size - 2] == '\r'.code.toByte() &&
                soFar[soFar.size - 1] == '\n'.code.toByte()
            ) {
                break
            }
        }
        return bytes.toString(Charsets.ISO_8859_1.name())
    }

    private fun request(
        requestLine: String,
        port: Int,
    ): ByteArray = "$requestLine\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n".toByteArray()

    /** A client that accepts the test's self-signed certificate. */
    private fun tlsClient(port: Int): SSLSocket {
        val context =
            SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
        val socket =
            context.socketFactory.createSocket("127.0.0.1", port) as SSLSocket
        socket.soTimeout = CLIENT_TIMEOUT_MILLIS
        socket.startHandshake()
        return socket
    }

    private val trustAll: Array<TrustManager> =
        arrayOf(
            object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                ) = Unit

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                ) = Unit

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )

    /** The identity the device path builds — same class, software key. */
    private fun testKeyManager(): TlsKeyManager {
        val keyPair =
            KeyPairGenerator.getInstance("EC").run {
                initialize(ECGenParameterSpec("secp256r1"))
                generateKeyPair()
            }
        val now = System.currentTimeMillis()
        val der =
            SelfSignedCertificate.build(
                publicKey = keyPair.public,
                commonName = "flitio-test.local",
                dnsSan = "flitio-test.local",
                notBefore = Date(now - 60_000),
                notAfter = Date(now + 86_400_000),
                serial = BigInteger.ONE,
                sign = { tbs ->
                    Signature.getInstance("SHA256withECDSA").run {
                        initSign(keyPair.private)
                        update(tbs)
                        sign()
                    }
                },
            )
        val certificate =
            CertificateFactory.getInstance("X.509")
                .generateCertificate(der.inputStream()) as X509Certificate
        return TlsKeyManager("test", certificate, keyPair.private)
    }

    private fun InputStream.readAllText(): String = String(readAllBytes(), Charsets.ISO_8859_1)

    private fun indexOfHeaderEnd(bytes: ByteArray): Int {
        for (i in 0..bytes.size - 4) {
            if (bytes[i] == '\r'.code.toByte() &&
                bytes[i + 1] == '\n'.code.toByte() &&
                bytes[i + 2] == '\r'.code.toByte() &&
                bytes[i + 3] == '\n'.code.toByte()
            ) {
                return i
            }
        }
        return -1
    }

    companion object {
        private const val BIG_BODY_BYTES = 1024 * 1024
        private const val MAX_HEAD_BYTES = 16 * 1024
        private const val CLIENT_TIMEOUT_MILLIS = 10_000
        private const val TEST_TIMEOUT_MILLIS = 30_000L
    }
}

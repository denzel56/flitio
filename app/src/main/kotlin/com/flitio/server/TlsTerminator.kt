package com.flitio.server

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.SSLContext
import javax.net.ssl.X509ExtendedKeyManager
import kotlin.concurrent.withLock

/**
 * The public TLS front door of the server (issue #45, owner decision
 * 2026-12-12: HTTPS only, CIO stays the engine).
 *
 * Ktor CIO refuses HTTPS connectors outright
 * (`CIOApplicationEngine`: «CIO Engine does not currently support HTTPS»),
 * so this class terminates TLS *in front of* it: the public port speaks
 * TLS/1.2–1.3 with the device identity ([TlsKeyManager]), the Ktor engine
 * listens on `127.0.0.1` an ephemeral port, and every decrypted byte is
 * piped to it. Plain HTTP on the same port never reaches Ktor — it gets a
 * `301` to `https://` (the migration of old saved tabs), gated by the same
 * Host allowlist the in-server request guard uses, or the connection is
 * dropped.
 *
 * Threading: one accept loop; each connection gets the handler thread for
 * the client→backend pump and one pooled thread for backend→client. Both
 * pumps serialise every SSLEngine call (and every write to the client
 * socket) on the relay lock — wrap/unwrap from two threads at once is not
 * safe, and interleaved writes would corrupt the TLS byte stream.
 *
 * Everything here is plain JVM sockets + JSSE, so [TlsTerminatorTest] runs
 * the whole path (TLS round-trip, redirect, rejection, large payload)
 * without a device.
 */
internal class TlsTerminator(
    // Strictly the extended manager: a plain X509KeyManager is silently
    // ignored by the JDK's SSLContext (see TlsKeyManager KDoc).
    keyManager: X509ExtendedKeyManager,
) {
    private val sslContext: SSLContext =
        SSLContext.getInstance("TLS").apply { init(arrayOf(keyManager), null, null) }

    private val serverSocket = ServerSocket()

    /** Live client sockets — [close] drops them so pooled pumps unblock. */
    private val clients = CopyOnWriteArraySet<Socket>()

    private val pool =
        Executors.newCachedThreadPool { runnable ->
            Thread(runnable, THREAD_NAME).apply { isDaemon = true }
        }

    @Volatile private var running = false

    /** Loopback port of the Ktor engine; set before [startAccepting]. */
    @Volatile private var backendPort = 0

    /** The port this terminator actually serves — the redirect's `Host` port. */
    private var expectedPort = 0

    /**
     * Bind the public port only ([port] = 0 in tests → ephemeral). Throws
     * [java.net.BindException] when the port is taken — the engine walks its
     * candidate list on that, exactly as it did when Ktor bound directly.
     * No traffic flows until [startAccepting].
     */
    fun bind(port: Int) {
        serverSocket.reuseAddress = true
        serverSocket.bind(InetSocketAddress(InetAddress.getByName(BIND_ADDRESS), port))
        expectedPort = serverSocket.localPort
    }

    /** Begin accepting once Ktor answers on the loopback [port]. */
    fun startAccepting(port: Int) {
        backendPort = port
        running = true
        try {
            pool.execute(::acceptLoop)
        } catch (e: RejectedExecutionException) {
            running = false
        }
    }

    /** The port actually bound — `bind(0)` in tests resolves to ephemeral. */
    val boundPort: Int
        get() = serverSocket.localPort

    /** Stop accepting, drop every connection, join the pool (idempotent). */
    fun close() {
        running = false
        runCatching { serverSocket.close() }
        clients.forEach { socket -> runCatching { socket.close() } }
        pool.shutdownNow()
        runCatching { pool.awaitTermination(POOL_SHUTDOWN_SECONDS, TimeUnit.SECONDS) }
    }

    private fun acceptLoop() {
        while (running) {
            val client =
                try {
                    serverSocket.accept()
                } catch (e: IOException) {
                    break // socket closed → shutdown
                }
            if (!running) {
                runCatching { client.close() }
                break
            }
            clients.add(client)
            try {
                pool.execute { handleConnection(client) }
            } catch (e: RejectedExecutionException) {
                clients.remove(client)
                runCatching { client.close() }
            }
        }
    }

    /**
     * One connection: read the first byte and decide — TLS handshake, a
     * cleartext HTTP request to redirect, or garbage to drop. The deadline
     * keeps a silent peer from pinning a pool thread.
     */
    private fun handleConnection(client: Socket) {
        try {
            client.tcpNoDelay = true
            client.soTimeout = SNIFF_TIMEOUT_MILLIS
            val input = client.getInputStream()
            when (val first = input.read()) {
                -1 -> Unit
                TLS_HANDSHAKE_RECORD -> relayTls(client, input, first)
                in 'A'.code..'Z'.code, in 'a'.code..'z'.code -> redirectPlainHttp(client, input, first)
                else -> Unit // neither TLS nor HTTP — drop without a byte
            }
        } catch (e: SocketTimeoutException) {
            // slow or silent peer; handled by closing below
        } catch (e: IOException) {
            // peer vanished mid-handshake — normal on a LAN
        } finally {
            runCatching { client.close() }
            clients.remove(client)
        }
    }

    // --- cleartext HTTP → 301 (old saved tabs, issue #45) --------------------

    private fun redirectPlainHttp(
        client: Socket,
        input: InputStream,
        first: Int,
    ) {
        val head = ByteArrayOutputStream()
        head.write(first)
        val matcher = HeaderEndMatcher()
        val deadline = System.currentTimeMillis() + SNIFF_TIMEOUT_MILLIS
        var ended = false
        while (!ended) {
            if (System.currentTimeMillis() > deadline || head.size() > MAX_HEAD_BYTES) return
            val byte =
                try {
                    input.read()
                } catch (e: SocketTimeoutException) {
                    return
                }
            if (byte < 0) return
            head.write(byte)
            ended = matcher.feed(byte)
        }

        val location = redirectLocation(head.toByteArray(), expectedPort) ?: return
        val output = client.getOutputStream()
        output.write(redirectResponse(location).toByteArray(Charsets.US_ASCII))
        output.flush()

        // A body may still be inbound (POST): announce the close and drain —
        // closing with unread bytes sends RST, which can swallow the 301
        // already written to the socket.
        runCatching { client.shutdownOutput() }
        drain(input)
    }

    /**
     * Read-and-discard what the peer keeps sending, bounded by a fresh
     * deadline — a trickler must not hold the thread after the response.
     */
    private fun drain(input: InputStream) {
        val buffer = ByteArray(DRAIN_CHUNK_BYTES)
        try {
            val end = System.currentTimeMillis() + DRAIN_TIMEOUT_MILLIS
            while (System.currentTimeMillis() < end) {
                if (input.read(buffer) < 0) break
            }
        } catch (e: IOException) {
            // peer closed or timed out — the response is already out
        }
    }

    // --- TLS relay -----------------------------------------------------------

    private fun relayTls(
        client: Socket,
        input: InputStream,
        firstByte: Int,
    ) {
        val backend = Socket(BACKEND_HOST, backendPort).apply { tcpNoDelay = true }
        try {
            val engine =
                sslContext.createSSLEngine().apply {
                    useClientMode = false
                    // No legacy protocol on a new surface (issue #45).
                    enabledProtocols = supportedProtocols.filter { it in ENABLED_PROTOCOLS }.toTypedArray()
                    beginHandshake()
                }
            val relay = Relay(client, input, backend, engine)
            // Backend→client on its own thread; this (handler) thread pumps
            // client→backend and blocks until the connection is done.
            pool.execute { relay.pumpBackendToClient() }
            relay.pumpClientToBackend(firstByte)
        } finally {
            runCatching { backend.close() }
        }
    }

    /**
     * The byte pumps of one TLS connection. Invariants:
     *
     *  - every `SSLEngine` call and every client-socket write happens under
     *    [lock] (engine state and the output stream are not thread-safe);
     *  - [shutdown] runs exactly once and closes both sockets, which is what
     *    unblocks the other pump;
     *  - after the handshake the client read timeout is dropped to zero — an
     *    idle keep-alive connection is the normal case, not a stall.
     */
    private inner class Relay(
        private val client: Socket,
        private val input: InputStream,
        private val backend: Socket,
        private val engine: SSLEngine,
    ) {
        private val lock = ReentrantLock()

        /**
         * Bounded wait while the engine demands inbound bytes before it can
         * wrap (key update): the client pump delivers them under [lock], and
         * the timeout slice means no wakeup can ever be lost.
         */
        private val wrapCondition = lock.newCondition()

        private val shutdownOnce = AtomicBoolean(false)

        private val clientOutput = client.getOutputStream()
        private val backendOutput = backend.getOutputStream()
        private val backendInput = backend.getInputStream()

        private val session = engine.session
        private val rawIn = ByteBuffer.allocate(2 * session.packetBufferSize)
        private val rawOut = ByteBuffer.allocate(session.packetBufferSize)
        private val plainToBackend = ByteBuffer.allocate(session.applicationBufferSize)
        private val plainFromBackend = ByteBuffer.allocate(session.applicationBufferSize)
        private val emptySource = ByteBuffer.allocate(0)

        private val clientScratch = ByteArray(session.packetBufferSize)
        private val backendScratch = ByteArray(session.applicationBufferSize)

        /** The sniffed first byte, consumed by the first read of the A pump. */
        private var seed: ByteArray? = null

        @Volatile private var handshakeComplete = false

        fun pumpClientToBackend(firstByte: Int) {
            try {
                seed = byteArrayOf(firstByte.toByte())
                while (true) {
                    val read = readClientChunk()
                    if (read < 0) break
                    val stop = lock.withLock {
                        if (shutdownOnce.get()) {
                            return@withLock true
                        }
                        rawIn.put(clientScratch, 0, read)
                        unwrapClientData()
                        flushPendingWraps()
                        updateReadTimeout()
                        false
                    }
                    if (stop) break
                }
                // The peer is done talking: answer with close_notify if the
                // engine still has something to say.
                lock.withLock { closeOutboundQuietly() }
            } catch (e: IOException) {
                // connection-level failure; teardown below
            } finally {
                shutdown()
            }
        }

        fun pumpBackendToClient() {
            try {
                while (true) {
                    val read = backendInput.read(backendScratch)
                    if (read < 0) break
                    val stop = lock.withLock {
                        if (shutdownOnce.get()) {
                            return@withLock true
                        }
                        plainFromBackend.clear()
                        plainFromBackend.put(backendScratch, 0, read)
                        plainFromBackend.flip()
                        wrapBackendData()
                        flushPendingWraps()
                        false
                    }
                    if (stop) break
                }
                lock.withLock { closeOutboundQuietly() }
            } catch (e: IOException) {
                // backend closed or client gone; teardown below
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                shutdown()
            }
        }

        private fun readClientChunk(): Int {
            seed?.let { bytes ->
                seed = null
                System.arraycopy(bytes, 0, clientScratch, 0, bytes.size)
                return bytes.size
            }
            return input.read(clientScratch)
        }

        /** Pull every complete record out of [rawIn]; underflow waits for more. */
        private fun unwrapClientData() {
            while (!shutdownOnce.get()) {
                // The three handshake states, read from getHandshakeStatus() —
                // SSLEngineResult.Status has only OK/UNDERFLOW/OVERFLOW/CLOSED.
                when (engine.handshakeStatus) {
                    HandshakeStatus.NEED_TASK -> {
                        runDelegatedTasks()
                        continue
                    }

                    HandshakeStatus.NEED_WRAP -> {
                        // Emit the pending flight right here: the caller's
                        // flush would come after a blocking read, stranding
                        // whatever is already buffered in rawIn.
                        flushPendingWraps()
                        if (engine.handshakeStatus == HandshakeStatus.NEED_WRAP) return // no progress: pathological
                        continue
                    }

                    else -> Unit
                }
                rawIn.flip()
                if (!rawIn.hasRemaining()) {
                    rawIn.compact()
                    return
                }
                val result = engine.unwrap(rawIn, plainToBackend)
                rawIn.compact()
                flushPlainToBackend()
                when (result.status) {
                    Status.BUFFER_OVERFLOW -> Unit // drained above; retry
                    Status.OK -> Unit
                    // Underflow: partial record. CLOSED: close_notify received.
                    else -> return
                }
            }
        }

        /** Encrypt backend bytes into the client stream; waits out rekeying. */
        private fun wrapBackendData() {
            while (plainFromBackend.hasRemaining() && !shutdownOnce.get()) {
                when (engine.handshakeStatus) {
                    HandshakeStatus.NEED_TASK -> {
                        runDelegatedTasks()
                        continue
                    }

                    // A key update demands inbound bytes first; the client
                    // pump delivers them — wait in slices so no wakeup can be
                    // lost (await releases the lock, unlike a spin).
                    HandshakeStatus.NEED_UNWRAP -> {
                        wrapCondition.await(LOCK_WAIT_SLICE_MILLIS, TimeUnit.MILLISECONDS)
                        continue
                    }

                    else -> Unit
                }
                rawOut.clear()
                val result = engine.wrap(plainFromBackend, rawOut)
                rawOut.flip()
                if (rawOut.hasRemaining()) writeClient(rawOut)
                if (result.status == Status.CLOSED) return
                runDelegatedTasks()
            }
        }

        /**
         * Emit whatever the engine wants to say without application input:
         * the handshake flights, post-handshake tickets, alerts. The guard
         * bounds a pathological engine — a healthy one always makes progress
         * per `NEED_WRAP` call.
         */
        private fun flushPendingWraps() {
            var guard = 0
            while (
                engine.handshakeStatus == HandshakeStatus.NEED_WRAP &&
                !shutdownOnce.get() &&
                guard++ < MAX_WRAP_ITERATIONS
            ) {
                rawOut.clear()
                engine.wrap(emptySource, rawOut)
                rawOut.flip()
                if (rawOut.hasRemaining()) writeClient(rawOut)
                runDelegatedTasks()
            }
        }

        private fun runDelegatedTasks() {
            while (engine.handshakeStatus == HandshakeStatus.NEED_TASK) {
                val task = engine.delegatedTask ?: return
                task.run()
            }
        }

        private fun flushPlainToBackend() {
            plainToBackend.flip()
            if (plainToBackend.hasRemaining()) {
                // Every buffer here comes from ByteBuffer.allocate → heap,
                // so array()/arrayOffset() are valid.
                backendOutput.write(
                    plainToBackend.array(),
                    plainToBackend.arrayOffset() + plainToBackend.position(),
                    plainToBackend.remaining(),
                )
                plainToBackend.position(plainToBackend.limit())
                backendOutput.flush()
            }
            plainToBackend.clear()
        }

        private fun writeClient(buffer: ByteBuffer) {
            if (buffer.hasRemaining()) {
                clientOutput.write(
                    buffer.array(),
                    buffer.arrayOffset() + buffer.position(),
                    buffer.remaining(),
                )
                buffer.position(buffer.limit())
                clientOutput.flush()
            }
        }

        private fun closeOutboundQuietly() {
            if (shutdownOnce.get()) return
            runCatching {
                engine.closeOutbound()
                flushPendingWraps()
            }
        }

        /** First pump to finish tears the connection down for both sides. */
        private fun shutdown() {
            if (shutdownOnce.compareAndSet(false, true)) {
                runCatching { client.close() }
                runCatching { backend.close() }
            }
        }

        private fun updateReadTimeout() {
            val complete = engine.handshakeStatus == HandshakeStatus.NOT_HANDSHAKING
            if (complete != handshakeComplete) {
                handshakeComplete = complete
                runCatching { client.soTimeout = if (complete) 0 else SNIFF_TIMEOUT_MILLIS }
            }
        }
    }

    companion object {
        private const val BIND_ADDRESS = "0.0.0.0"
        private const val BACKEND_HOST = "127.0.0.1"
        private const val THREAD_NAME = "flitio-tls"

        /** TLS record content type of a ClientHello — the sniff decision. */
        private const val TLS_HANDSHAKE_RECORD = 0x16

        /** Bound for the sniff, the request head and a stalled handshake. */
        private const val SNIFF_TIMEOUT_MILLIS = 10_000
        private const val DRAIN_TIMEOUT_MILLIS = 2_000
        private const val DRAIN_CHUNK_BYTES = 4096
        private const val MAX_HEAD_BYTES = 16 * 1024

        private const val LOCK_WAIT_SLICE_MILLIS = 500L
        private const val MAX_WRAP_ITERATIONS = 64
        private const val POOL_SHUTDOWN_SECONDS = 1L

        private val ENABLED_PROTOCOLS = setOf("TLSv1.2", "TLSv1.3")
    }
}

/**
 * `Location: https://<Host><path>` for a cleartext request that arrived on
 * the TLS port — the http→https migration of old saved tabs (issue #45).
 *
 * Returns null when the request must be dropped without a response: a
 * malformed head, a `Host` outside the allowlist or a foreign port would
 * otherwise make the phone an open redirector on the LAN. The gate is the
 * very pair the Ktor request guard uses ([isAllowedHost] /
 * [isExpectedPort]), so «what may address this server» has one definition.
 *
 * Top-level and `internal`: unit-tested directly, no sockets needed.
 */
internal fun redirectLocation(
    requestHead: ByteArray,
    expectedPort: Int,
): String? {
    val text = String(requestHead, Charsets.ISO_8859_1)
    val headEnd = text.indexOf("\r\n\r\n").takeIf { it >= 0 } ?: return null
    val lines = text.substring(0, headEnd).split("\r\n")

    val requestLine = lines.firstOrNull()?.split(' ') ?: return null
    if (requestLine.size < 3) return null

    val host =
        lines
            .drop(1)
            .firstOrNull { it.startsWith("Host:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?: return null
    if (!isAllowedHost(host)) return null
    if (!isExpectedPort(host, expectedPort)) return null

    val target = requestLine[1]
    val path =
        when {
            target.startsWith("/") -> target
            "://" in target -> {
                // absolute-form (proxy style): keep path + query only
                val authority = target.substringAfter("://")
                if ('/' in authority) authority.substring(authority.indexOf('/')) else "/"
            }

            else -> "/"
        }
    return "https://$host$path"
}

/** The 301 itself — `Cache-Control: no-store` per spec #1 (all responses). */
private fun redirectResponse(location: String): String =
    "HTTP/1.1 301 Moved Permanently\r\n" +
        "Location: $location\r\n" +
        "Connection: close\r\n" +
        "Content-Length: 0\r\n" +
        "Cache-Control: no-store\r\n" +
        "\r\n"

/** Four-state matcher for the terminating `\r\n\r\n` of a request head. */
private class HeaderEndMatcher {
    private var state = 0

    /** Feed one byte; true once the header terminator has been seen. */
    fun feed(byte: Int): Boolean {
        state =
            when (state) {
                0 -> if (byte == '\r'.code) 1 else 0
                1 ->
                    when (byte) {
                        '\n'.code -> 2
                        '\r'.code -> 1
                        else -> 0
                    }

                2 -> if (byte == '\r'.code) 3 else 0
                else ->
                    return when (byte) {
                        '\n'.code -> true
                        '\r'.code -> {
                            state = 1
                            false
                        }

                        else -> {
                            state = 0
                            false
                        }
                    }
            }
        return false
    }
}

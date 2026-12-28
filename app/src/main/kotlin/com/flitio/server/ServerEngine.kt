package com.flitio.server

import com.flitio.BuildConfig
import com.flitio.network.Addresses
import com.flitio.storage.FileStore
import com.flitio.storage.ServerPortStore
import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.path
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.BindException

/**
 * Ktor CIO engine (issue #3): routes/plugins only, everything injected;
 * implements [ServerControl]; HTTPS (#45): [TlsTerminator] fronts the public port, Ktor on `127.0.0.1` ephemeral ([start] binds both).
 */
class ServerEngine(
    private val repository: FileStore,
    private val staticContent: StaticHandler,
    private val addressSupplier: () -> Addresses,
    private val portStore: ServerPortStore,
    private val tlsIdentity: TlsIdentity,
) : ServerControl {
    @Volatile private var server: EmbeddedServer<*, *>? = null

    /** The TLS front door; non-null exactly while [server] runs (issue #45). */
    @Volatile private var terminator: TlsTerminator? = null

    /**
     * The public port the terminator bound; the saved port (#49) until [start]
     * resolves it. Ktor's loopback port never surfaces.
     */
    @Volatile private var boundPort: Int = portStore.serverPort

    private val lock = Any()

    /** Epoch millis of a successful [start]; 0 while stopped (spec #1 /status). */
    @Volatile
    override var serverStartedAtMillis: Long = 0L
        private set

    /** Epoch millis of the last accepted HTTP request; feeds /status and the idle-timer. */
    @Volatile
    override var lastActivityAtMillis: Long = 0L
        private set

    /**
     * Epoch millis of the last *content* request (issue #41, variant C) — the
     * «Last activity» line; a `/status` poll or static load never refreshes it.
     */
    @Volatile
    override var lastContentActivityAtMillis: Long = 0L
        private set

    /**
     * Start TLS terminator + Ktor behind it (non-blocking): walk [portCandidates], bind the first free public port, persist it (#49);
     * all busy → [ServerStartException.PortInUse], any error → [ServerStartException].
     */
    override fun start() {
        synchronized(lock) {
            if (server != null) {
                throw ServerStartException.ServerAlreadyRunning()
            }

            // One device identity for every candidate (issue #45): a keystore
            // or certificate failure is not a port problem and must not be
            // retried against the range.
            val keyManager =
                try {
                    tlsIdentity.keyManager()
                } catch (e: Exception) {
                    throw ServerStartException.Unknown(e)
                }

            var lastBind: Exception? = null
            for (candidate in portCandidates()) {
                val terminator = TlsTerminator(keyManager)
                try {
                    terminator.bind(candidate)
                } catch (e: Exception) {
                    if (isPortInUse(e)) {
                        lastBind = e
                        continue
                    }
                    throw ServerStartException.Unknown(e)
                }
                // Kept outside the try so a failure after the engine is up
                // (an unresolved loopback port) can stop it — otherwise the
                // started instance leaks with no reference left to stop it.
                var started: EmbeddedServer<*, *>? = null
                try {
                    started =
                        embeddedServer(
                            factory = CIO,
                            // Loopback + ephemeral (issue #45): the public
                            // port belongs to the terminator, so the engine
                            // can never collide with it — and cleartext HTTP
                            // from the LAN has no path to Ktor at all.
                            port = 0,
                            host = LOOPBACK_HOST,
                            module = { flitioModule(candidate) },
                        ).start(wait = false)
                    // The bind is done by now (CIO completes the connectors before
                    // startupJob, which start() awaits), so the resolved port is ready.
                    val backendPort = resolveBackendPort(started)
                    terminator.startAccepting(backendPort)
                    server = started
                    this.terminator = terminator
                    boundPort = candidate
                    if (boundPort != portStore.serverPort && boundPort != BuildConfig.SERVER_PORT) {
                        // A busy saved port was replaced by a free range candidate —
                        // persist it so the next launch starts from the working port.
                        // The 17321 fallback is never persisted: it is emergency-only.
                        portStore.saveServerPort(boundPort)
                    }
                    val now = System.currentTimeMillis()
                    serverStartedAtMillis = now
                    lastActivityAtMillis = now
                    lastContentActivityAtMillis = now
                    return
                } catch (e: Exception) {
                    terminator.close()
                    runCatching { started?.stop(gracePeriodMillis = 0, timeoutMillis = 1_000) }
                    if (e is ServerStartException) throw e
                    // Check for BindException (port already in use) first, then fallback
                    if (isPortInUse(e)) {
                        lastBind = e
                        continue
                    }
                    throw ServerStartException.Unknown(e)
                }
            }
            throw ServerStartException.PortInUse(lastBind)
        }
    }

    /**
     * The ports to try (issue #49): the saved port, then [PORT_BIND_ATTEMPTS]
     * randoms from the range, then the `BuildConfig.SERVER_PORT` fallback.
     */
    internal fun portCandidates(): List<Int> {
        val candidates = mutableListOf(portStore.serverPort)
        while (candidates.size < 1 + PORT_BIND_ATTEMPTS) {
            val next = portStore.nextCandidatePort()
            if (next !in candidates) candidates += next
        }
        if (BuildConfig.SERVER_PORT !in candidates) candidates += BuildConfig.SERVER_PORT
        return candidates
    }

    /**
     * The module: plugins in strict order, then routes. [port] is this instance's bound candidate (#49); guard + counters run at Plugins,
     * before routing (Call), so a rejected request never reaches a handler.
     */
    private fun Application.flitioModule(port: Int) {
        installNoStore()
        installRequestGuard(port)
        installActivityCounters(
            onAnyRequest = { lastActivityAtMillis = System.currentTimeMillis() },
            onContentRequest = { lastContentActivityAtMillis = System.currentTimeMillis() },
        )

        routing {
            uploadHandler(repository)
            filesHandler(repository)
            statusHandler(
                repository = repository,
                status = this@ServerEngine,
            )
            staticHandler(staticContent)
        }
    }

    /**
     * Check if exception indicates port is already in use.
     */
    private fun isPortInUse(exception: Throwable): Boolean {
        var current: Throwable? = exception
        while (current != null) {
            if (current is BindException) {
                return true
            }
            // Also check for generic IOExceptions that indicate address already in use
            if (current is IOException && current.message?.contains("Address already in use") == true) {
                return true
            }
            current = current.cause
        }
        return false
    }

    /**
     * The loopback port Ktor bound (`port = 0` → resolved connector, #14); non-positive is fatal — the terminator would dial itself.
     * Awaited under `runBlocking` on the lifecycle thread, never the main one (PR #31 iteration 2: no ANR).
     */
    private fun resolveBackendPort(started: EmbeddedServer<*, *>): Int {
        val port =
            try {
                runBlocking {
                    withTimeoutOrNull(PORT_RESOLVE_TIMEOUT_MILLIS) {
                        started.engine.resolvedConnectors().firstOrNull()?.port
                    }
                }
            } catch (e: Exception) {
                null
            }
        if (port == null || port <= 0) {
            throw ServerStartException.Unknown(null)
        }
        return port
    }

    /**
     * Stop the TLS terminator and the Ktor server.
     * Releases the public port.
     */
    override fun stop(
        gracePeriodMillis: Long,
        timeoutMillis: Long,
    ) {
        synchronized(lock) {
            // Terminator first (issue #45): no new TLS connections while Ktor
            // drains, and its sockets closing unblocks the byte pumps.
            terminator?.close()
            terminator = null
            server?.stop(gracePeriodMillis, timeoutMillis)
            server = null
        }
    }

    /**
     * Check if server is running.
     */
    override val isRunning: Boolean
        get() = server != null

    /**
     * The public port the terminator is bound to (issue #45: the port the
     * address carries); the configured port while stopped.
     */
    override val port: Int
        get() = boundPort

    /**
     * Addresses advertised by `GET /status` via [addressSupplier] — live #14
     * model; `.local` only while mDNS advertises, never `0.0.0.0`.
     */
    override val addresses: Addresses
        get() = addressSupplier()
}

/**
 * Upper bound for the port readout in [ServerEngine.resolveBackendPort] — the
 * await is immediate after a bind; this only guards a Ktor regression.
 */
private const val PORT_RESOLVE_TIMEOUT_MILLIS = 1_000L

/** Ktor's bind address behind the TLS terminator (issue #45) — never `0.0.0.0`. */
private const val LOOPBACK_HOST = "127.0.0.1"

/**
 * Random range candidates tried after the saved port when busy (issue #49,
 * owner: «N раз, например 10»); the fallback is tried once more, never persisted.
 */
private const val PORT_BIND_ATTEMPTS = 10

/**
 * `Cache-Control: no-store` on every response (spec #1), skipping headers that
 * already carry it (appendIfAbsent). Top-level for contract tests (no [ServerEngine] boot).
 */
internal fun Application.installNoStore() {
    sendPipeline.intercept(ApplicationSendPipeline.Before) {
        call.response.headers.appendIfAbsent(HttpHeaders.CacheControl, "no-store")
    }
}

/**
 * The two counters of issue #41 (variant C), after [installRequestGuard] — rejected requests count as nothing: [onAnyRequest] feeds the idle-timer
 * (FR-5.2), [onContentRequest] (transfer routes only) feeds «Last activity».
 */
internal fun Application.installActivityCounters(
    onAnyRequest: () -> Unit,
    onContentRequest: () -> Unit,
) {
    intercept(ApplicationCallPipeline.Plugins) {
        onAnyRequest()
        if (isContentPath(call.request.path())) onContentRequest()
    }
}

/**
 * Endpoints that count as *content* activity (issue #41, variant C): the
 * transfer routes; `/status`, the root page and assets deliberately don't.
 */
internal fun isContentPath(path: String): Boolean =
    path == "/upload" || path == "/files" || path.startsWith("/files/")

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
 * Ktor CIO engine (issue #3): routes and plugins only — it creates no storage
 * dependencies itself (issue #28 §3). Everything it needs is injected:
 * [repository] (the `FileStore` interface, implemented by `FileRepository`),
 * [staticContent], [addressSupplier] for `GET /status`, [portStore] for the
 * port choice (issue #49) and [tlsIdentity] for HTTPS (issue #45).
 * Implements [ServerControl] so [ServerLifecycle] drives it through the
 * interface.
 *
 * HTTPS (issue #45): CIO refuses `ConnectorType.HTTPS` outright, so the
 * public port is served by [TlsTerminator] — TLS terminated in front of the
 * engine — while Ktor listens on `127.0.0.1` an ephemeral port. [start]
 * binds both as one unit; every port-related failure still walks
 * [portCandidates] exactly as before.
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
     * The public port the terminator bound; the saved port (issue #49) until
     * [start] resolves the actual one. Ktor's loopback port never surfaces —
     * it is routing detail, not part of the address.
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
     * Epoch millis of the last *content* request (issue #41, variant C) —
     * feeds the screen line «Last activity». Unlike [lastActivityAtMillis],
     * a `GET /status` poll or a static page load never refreshes it.
     */
    @Volatile
    override var lastContentActivityAtMillis: Long = 0L
        private set

    /**
     * Start the TLS terminator and the Ktor server behind it.
     * Non-blocking, returns immediately.
     *
     * Issue #49 + #45: the port is not fixed — [start] walks
     * [portCandidates] (the saved port first, then fresh randoms from the
     * range, then the `BuildConfig.SERVER_PORT` fallback), binds the first
     * free **public** port with the terminator, starts Ktor on `127.0.0.1`
     * an ephemeral port and persists the public one via
     * [ServerPortStore.saveServerPort] so the address stays stable across
     * launches. Every candidate busy → [ServerStartException.PortInUse].
     * Throws [ServerStartException] on any error.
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
     * The ports to try, in order (issue #49, owner algorithm 2026-12-17):
     * the saved port, then [PORT_BIND_ATTEMPTS] distinct random candidates
     * from the range, then the `BuildConfig.SERVER_PORT` fallback (never
     * tried twice). `internal` for [ServerEngineTest].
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
     * The application module: plugins in strict order, then all routes.
     * [port] is the candidate this engine instance is binding (issue #49):
     * the request guard pins `Host` to it, not to a compile-time constant.
     *
     * Pipeline order matters (Ktor 3.x): the request guard (Host allowlist +
     * port + Origin) and the activity counters live at the Plugins phase —
     * before routing at Call — so a rejected request never reaches a handler and
     * never refreshes either counter, while every accepted request does.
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
     * The loopback port Ktor actually bound — it binds `port = 0`, so the
     * resolved connector (issue #14: Ktor resolves connector specs after the
     * bind, before `startupJob`) is the ephemeral port the OS chose.
     *
     * A missing or non-positive result is fatal, never a fallback: routing
     * the terminator to the public port would make it dial itself. The await
     * cannot stall the lifecycle thread in practice (see the KDoc above of
     * the old reader): [start] only returns after the bind, and CIO
     * completes the resolved connectors *before* `startupJob`; the timeout
     * additionally bounds a hypothetical Ktor regression. Runs under
     * `runBlocking` on the **lifecycle executor thread**, never the main one
     * (review PR #31, итерация 2: no ANR).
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
     * Addresses advertised by `GET /status` (via [addressSupplier]) — the live
     * [Addresses] model (issue #14): real LAN IPv4, and the `.local` name only
     * while mDNS actually advertises it. Never the bind address `0.0.0.0`.
     */
    override val addresses: Addresses
        get() = addressSupplier()
}

/**
 * Upper bound for the port readout in [ServerEngine.resolveBackendPort]: the
 * await is immediate after a successful bind (see its KDoc), so this only
 * keeps a hypothetical Ktor regression from stalling the lifecycle thread.
 */
private const val PORT_RESOLVE_TIMEOUT_MILLIS = 1_000L

/** Ktor's bind address behind the TLS terminator (issue #45) — never `0.0.0.0`. */
private const val LOOPBACK_HOST = "127.0.0.1"

/**
 * Random range candidates tried after the saved port when it is busy
 * (issue #49, owner: «N раз, например 10»). The `BuildConfig.SERVER_PORT`
 * fallback is tried once more after these and is never persisted.
 */
private const val PORT_BIND_ATTEMPTS = 10

/**
 * `Cache-Control: no-store` on every response (spec #1): set at the start of the
 * send pipeline, skipping responses that already carry the header (the upload
 * handler sets it itself; [appendIfAbsent] keeps a single value). Top-level so
 * contract tests can install it without booting [ServerEngine].
 */
internal fun Application.installNoStore() {
    sendPipeline.intercept(ApplicationSendPipeline.Before) {
        call.response.headers.appendIfAbsent(HttpHeaders.CacheControl, "no-store")
    }
}

/**
 * The two activity counters of issue #41 (variant C), installed at the Plugins
 * phase — *after* [installRequestGuard], so a rejected request counts as
 * nothing. Top-level so contract tests can install it without booting
 * [ServerEngine] (same reason as [installNoStore]).
 *
 * [onAnyRequest] runs for **every** accepted request: it feeds the idle-timer
 * and `GET /status` (FR-5.2 — a background tab polling must keep the server
 * awake). [onContentRequest] runs for transfer endpoints only ([isContentPath]):
 * it feeds the screen line «Last activity», which must not sit at 0–1 s just
 * because a tab polls.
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
 * The endpoints that count as *content* activity (issue #41, variant C): the
 * transfer routes of spec #1. `GET /status`, the root page and the static
 * assets are deliberately absent — they say nothing about a transfer.
 */
internal fun isContentPath(path: String): Boolean =
    path == "/upload" || path == "/files" || path.startsWith("/files/")

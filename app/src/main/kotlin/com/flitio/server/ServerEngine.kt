package com.flitio.server

import com.flitio.BuildConfig
import com.flitio.network.Addresses
import com.flitio.storage.FileStore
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
 * [staticContent] and [addressSupplier] for `GET /status`. Implements
 * [ServerControl] so [ServerLifecycle] drives it through the interface.
 */
class ServerEngine(
    private val repository: FileStore,
    private val staticContent: StaticHandler,
    private val addressSupplier: () -> Addresses,
) : ServerControl {
    @Volatile private var server: EmbeddedServer<*, *>? = null

    /** The port the engine really bound; the configured one until [start] resolves it. */
    @Volatile private var boundPort: Int = BuildConfig.SERVER_PORT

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
     * Start the Ktor server.
     * Non-blocking, returns immediately.
     * Throws [ServerStartException] on error (e.g., port in use).
     */
    override fun start() {
        synchronized(lock) {
            if (server != null) {
                throw ServerStartException.ServerAlreadyRunning()
            }

            try {
                val started =
                    embeddedServer(
                        factory = CIO,
                        port = BuildConfig.SERVER_PORT,
                        host = "0.0.0.0",
                        module = { flitioModule() },
                    ).start(wait = false)
                server = started
                // The bind is done by now (CIO completes the connectors before
                // startupJob, which start() awaits), so the resolved port is ready.
                boundPort = resolveBoundPort(started)
                val now = System.currentTimeMillis()
                serverStartedAtMillis = now
                lastActivityAtMillis = now
                lastContentActivityAtMillis = now
            } catch (e: Exception) {
                // Check for BindException (port already in use) first, then fallback
                if (isPortInUse(e)) {
                    throw ServerStartException.PortInUse(e)
                }
                throw ServerStartException.Unknown(e)
            }
        }
    }

    /**
     * The application module: plugins in strict order, then all routes.
     *
     * Pipeline order matters (Ktor 3.x): the request guard (Host allowlist +
     * port + Origin) and the activity counters live at the Plugins phase —
     * before routing at Call — so a rejected request never reaches a handler and
     * never refreshes either counter, while every accepted request does.
     */
    private fun Application.flitioModule() {
        installNoStore()
        installRequestGuard()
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
     * The port the engine actually bound (issue #14): Ktor resolves the
     * connector specs after the bind (`ApplicationEngine.resolvedConnectors()`),
     * so a configured `port = 0` would report the ephemeral port the OS chose
     * instead of `0`.
     *
     * `resolvedConnectors()` is suspend and this reader is synchronous, so it
     * runs under `runBlocking` — on the **lifecycle executor thread**, never
     * the main one (review PR #31, итерация 2: no ANR). The await cannot stall
     * that thread in practice: [start] only returns after the bind, and CIO
     * completes the resolved connectors *before* `startupJob`. The timeout
     * additionally bounds the pathological case so a Ktor regression can never
     * wedge the lifecycle queue; on timeout, a non-positive port or any
     * exception the configured port is reported — which is what we bound.
     */
    private fun resolveBoundPort(started: EmbeddedServer<*, *>): Int =
        try {
            runBlocking {
                withTimeoutOrNull(PORT_RESOLVE_TIMEOUT_MILLIS) {
                    started.engine
                        .resolvedConnectors()
                        .firstOrNull()
                        ?.port
                }
            }?.takeIf { it > 0 }
                ?: BuildConfig.SERVER_PORT
        } catch (e: Exception) {
            BuildConfig.SERVER_PORT
        }

    /**
     * Stop the Ktor server.
     * Releases the port.
     */
    override fun stop(
        gracePeriodMillis: Long,
        timeoutMillis: Long,
    ) {
        synchronized(lock) {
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
     * The port the engine is bound to (issue #14: the *actual* port, resolved
     * after the bind — see [resolveBoundPort]); the configured port while stopped.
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
 * Upper bound for the port readout in [ServerEngine.resolveBoundPort]: the
 * await is immediate after a successful bind (see its KDoc), so this only
 * keeps a hypothetical Ktor regression from stalling the lifecycle thread.
 */
private const val PORT_RESOLVE_TIMEOUT_MILLIS = 1_000L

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

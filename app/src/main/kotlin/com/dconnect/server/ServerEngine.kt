package com.dconnect.server

import com.dconnect.BuildConfig
import com.dconnect.storage.FileStore
import io.ktor.http.HttpHeaders
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.ApplicationSendPipeline
import io.ktor.server.response.appendIfAbsent
import io.ktor.server.routing.routing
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
    private val addressSupplier: () -> List<String>,
) : ServerControl {
    @Volatile private var server: EmbeddedServer<*, *>? = null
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
                server =
                    embeddedServer(
                        factory = CIO,
                        port = BuildConfig.SERVER_PORT,
                        host = "0.0.0.0",
                        module = { dconnectModule() },
                    ).start(wait = false)
                val now = System.currentTimeMillis()
                serverStartedAtMillis = now
                lastActivityAtMillis = now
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
     * port + Origin) and the activity counter live at the Plugins phase —
     * before routing at Call — so a rejected request never reaches a handler and
     * never refreshes the idle timer, while every accepted request (including
     * `GET /status`, FR-5.2) does.
     */
    private fun Application.dconnectModule() {
        installNoStore()
        installRequestGuard()
        intercept(ApplicationCallPipeline.Plugins) {
            // Registered after the guard: only accepted requests count as activity.
            // FR-5.2 counts GET /status as activity as well — the idle-timer must not
            // let a background tab polling /status keep the server awake forever.
            lastActivityAtMillis = System.currentTimeMillis()
        }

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
     * Get the configured server port.
     */
    override val port: Int
        get() = BuildConfig.SERVER_PORT

    /**
     * Addresses advertised by `GET /status` (via [addressSupplier]).
     *
     * Never the bind address `0.0.0.0` — it is not connectable — and real LAN IPs
     * appear here once NetworkMonitor/mDNS (#14/#16) are wired. Shape
     * (`addresses[]` present) is what the contract tests assert.
     */
    override val addresses: List<String>
        get() = addressSupplier()
}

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

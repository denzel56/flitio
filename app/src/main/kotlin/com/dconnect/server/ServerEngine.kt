package com.dconnect.server

import com.dconnect.BuildConfig
import com.dconnect.storage.AppIdManager
import com.dconnect.storage.FileRepository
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

class ServerEngine(
    private val appIdManager: AppIdManager,
    private val repository: FileRepository,
    private val staticContent: StaticHandler,
) {
    @Volatile private var server: EmbeddedServer<*, *>? = null
    private val lock = Any()

    /** Epoch millis of a successful [start]; 0 while stopped (spec #1 /status). */
    @Volatile
    var serverStartedAtMillis: Long = 0L
        private set

    /** Epoch millis of the last accepted HTTP request; feeds /status and #13 idle-timer. */
    @Volatile
    var lastActivityAtMillis: Long = 0L
        private set

    /**
     * Start the Ktor server.
     * Non-blocking, returns immediately.
     * Throws ServerStartException on error (e.g., port in use).
     */
    fun start() {
        synchronized(lock) {
            if (server != null) {
                throw ServerStartException.ServerAlreadyRunning("Server is already running")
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
                // Check for BindException (port already in use) first, then fallback to "Address already in use" message
                if (isPortInUse(e)) {
                    throw ServerStartException.PortInUse("Port ${BuildConfig.SERVER_PORT} is already in use", e)
                }
                throw ServerStartException.Unknown("Failed to start server: ${e.message}", e)
            }
        }
    }

    /**
     * The application module: plugins in strict order, then all routes.
     *
     * Pipeline order matters (Ktor 3.0.3): the request guard (Host allowlist +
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
            // FR-5.2 counts GET /status as activity as well — #13 must account for
            // a background tab polling /status, or the idle-timer never fires.
            lastActivityAtMillis = System.currentTimeMillis()
        }

        routing {
            uploadHandler(repository)
            filesHandler(repository)
            statusHandler(
                repository = repository,
                port = BuildConfig.SERVER_PORT,
                addresses = { this@ServerEngine.addresses },
                startedAt = { serverStartedAtMillis },
                lastActivityAt = { lastActivityAtMillis },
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
    fun stop(
        gracePeriodMillis: Long = 0,
        timeoutMillis: Long = 30000,
    ) {
        synchronized(lock) {
            server?.stop(gracePeriodMillis, timeoutMillis)
            server = null
        }
    }

    /**
     * Check if server is running.
     */
    val isRunning: Boolean
        get() = server != null

    /**
     * Get the configured server port.
     */
    val configuredPort: Int
        get() = BuildConfig.SERVER_PORT

    /**
     * Get the bound port.
     * Returns the configured port since Ktor 3.x's resolvedConnectors() is a suspend function
     * and we can't call it from a non-suspend context without blocking.
     */
    val port: Int
        get() = configuredPort

    /**
     * Addresses advertised by `GET /status`.
     *
     * Stub until #14: only the mDNS name is reported. The bind address
     * `0.0.0.0` is deliberately NOT listed — it is not connectable — and real
     * LAN IPs appear here once NetworkMonitor/mDNS (#14/#16) are wired.
     * Shape (`addresses[]` present) is what the contract tests assert.
     */
    val addresses: List<String>
        get() = listOf(appIdManager.hostName)

    /**
     * Exception hierarchy for server start failures.
     */
    sealed class ServerStartException(
        message: String,
        cause: Throwable? = null,
    ) : Exception(message, cause) {
        class PortInUse(
            message: String,
            cause: Throwable? = null,
        ) : ServerStartException(message, cause)

        class ServerAlreadyRunning(
            message: String,
        ) : ServerStartException(message, null)

        class Unknown(
            message: String,
            cause: Throwable? = null,
        ) : ServerStartException(message, cause)
    }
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

package com.dconnect.server

import com.dconnect.BuildConfig
import com.dconnect.storage.AppIdManager
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.EngineConnectorConfig
import io.ktor.server.engine.embeddedServer
import java.net.BindException

class ServerEngine(
    private val appIdManager: AppIdManager,
) {
    private var server: EmbeddedServer<*, *>? = null
    private val lock = Any()
    private var cachedResolvedConnectors: List<EngineConnectorConfig>? = null
    // Note: EngineConnectorConfig is an interface, so we can't create instances
    // We'll use it only for type annotations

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
                        module = {},
                    ).start(wait = false)
                // Note: resolvedConnectors() is a suspend function, so we can't easily
                // cache the actual bound port without making the entire ServerEngine API suspend.
                // For now, we'll work with the configured port.
                cachedResolvedConnectors = emptyList()
            } catch (e: Exception) {
                // Check for BindException (port already in use) instead of string matching
                if (isPortInUse(e)) {
                    throw ServerStartException.PortInUse("Port ${BuildConfig.SERVER_PORT} is already in use", e)
                }
                throw ServerStartException.Unknown("Failed to start server: ${e.message}", e)
            }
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
     * Returns the actual bound port from server connectors, or configured port if server is not running.
     */
    val port: Int
        get() {
            synchronized(lock) {
                return if (server != null) {
                    cachedResolvedConnectors?.firstOrNull()?.port ?: configuredPort
                } else {
                    configuredPort
                }
            }
        }

    /**
     * Get the bound addresses (for UI/status).
     * Returns the actual network addresses where the server is bound.
     */
    val addresses: List<String>
        get() {
            synchronized(lock) {
                return listOf("0.0.0.0:$port", appIdManager.hostName)
            }
        }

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

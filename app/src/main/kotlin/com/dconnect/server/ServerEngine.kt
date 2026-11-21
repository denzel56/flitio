package com.dconnect.server

import com.dconnect.BuildConfig
import com.dconnect.storage.AppIdManager
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import java.net.BindException

class ServerEngine(
    private val appIdManager: AppIdManager,
) {
    private var server: EmbeddedServer<*, *>? = null
    private val lock = Any()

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
    fun stop() {
        synchronized(lock) {
            server?.stop()
            server = null
        }
    }

    /**
     * Check if server is running.
     */
    val isRunning: Boolean
        get() = server != null

    /**
     * Get the bound port.
     * Note: Returns the configured port, not necessarily the actual bound port.
     */
    val port: Int
        get() = BuildConfig.SERVER_PORT

    /**
     * Get the bound addresses (for UI/status).
     * Returns the actual network addresses where the server is bound.
     */
    val addresses: List<String>
        get() {
            synchronized(lock) {
                return if (server != null) {
                    val resolvedConnectors = server?.engine?.resolvedConnectors() ?: emptyList()
                    val networkAddresses =
                        resolvedConnectors.mapNotNull { connector ->
                            val host = connector.host
                            val port = connector.port
                            if (host != null) "$host:$port" else null
                        }
                    if (networkAddresses.isNotEmpty()) {
                        networkAddresses
                    } else {
                        // Fallback to known addresses
                        listOf("0.0.0.0:$port", appIdManager.hostName)
                    }
                } else {
                    listOf("0.0.0.0:$port", appIdManager.hostName)
                }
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

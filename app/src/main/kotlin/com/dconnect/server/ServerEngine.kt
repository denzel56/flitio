package com.dconnect.server

import com.dconnect.BuildConfig
import com.dconnect.storage.AppIdManager
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

class ServerEngine(
    private val appIdManager: AppIdManager,
) {
    @Volatile private var server: EmbeddedServer<*, *>? = null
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
        get() {
            synchronized(lock) {
                return configuredPort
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

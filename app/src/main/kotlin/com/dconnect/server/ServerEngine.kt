package com.dconnect.server

import com.dconnect.BuildConfig
import com.dconnect.storage.AppIdManager
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer

class ServerEngine(
    private val appIdManager: AppIdManager,
) {
    private var server: EmbeddedServer<*, *>? = null

    private val port: Int = BuildConfig.SERVER_PORT

    /**
     * Start the Ktor server.
     * Non-blocking, returns immediately.
     * Throws ServerStartException on error (e.g., port in use).
     */
    fun start() {
        if (server != null) {
            throw ServerStartException.ServerAlreadyRunning("Server is already running")
        }

        try {
            server =
                embeddedServer(
                    factory = CIO,
                    port = port,
                    host = "0.0.0.0",
                    module = {},
                ).start(wait = false)
        } catch (e: Exception) {
            if (e.message?.contains("address already in use") == true ||
                e.message?.contains("Port in use") == true
            ) {
                throw ServerStartException.PortInUse("Port $port is already in use", e)
            }
            throw ServerStartException.Unknown("Failed to start server: ${e.message}", e)
        }
    }

    /**
     * Stop the Ktor server.
     * Releases the port.
     */
    fun stop() {
        server?.stop()
        server = null
    }

    /**
     * Check if server is running.
     */
    fun isRunning(): Boolean = server != null

    /**
     * Get the bound port.
     */
    fun getPort(): Int = port

    /**
     * Get the bound addresses (for UI/status).
     */
    fun getAddresses(): List<String> = listOf("0.0.0.0:$port", appIdManager.hostName)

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

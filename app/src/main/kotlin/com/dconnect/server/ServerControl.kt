package com.dconnect.server

/**
 * Values behind `GET /status` (issue #28 §3): the handler depends on this
 * interface, not on [ServerEngine].
 */
interface StatusProvider {
    val port: Int

    /** Addresses advertised to the browser; never the bind address `0.0.0.0`. */
    val addresses: List<String>

    /** Epoch millis of a successful start; 0 while stopped (spec #1 /status). */
    val serverStartedAtMillis: Long

    /** Epoch millis of the last accepted HTTP request; feeds the idle-timer. */
    val lastActivityAtMillis: Long
}

/**
 * Everything [ServerLifecycle] needs from a running server (issue #28 §2/§3):
 * the Ktor engine implements it, tests substitute a fake — no port binding and
 * no Ktor on the test classpath of the lifecycle itself.
 */
interface ServerControl : StatusProvider {
    val isRunning: Boolean

    /** Bind the port. Non-blocking; throws [ServerStartException] on failure. */
    fun start()

    /** Stop the server and release the port (idempotent). */
    fun stop(
        gracePeriodMillis: Long,
        timeoutMillis: Long,
    )
}

/**
 * Start failures as codes, not messages (issue #28 §4 / issue #13): the type
 * itself is the machine-readable signal; the original cause stays for logs.
 * [ServerLifecycle] maps these to [ServerErrorCode].
 */
sealed class ServerStartException(
    cause: Throwable? = null,
) : Exception(null, cause) {
    /** Port already in use. */
    class PortInUse(
        cause: Throwable? = null,
    ) : ServerStartException(cause)

    /** `start()` called while the server is already running. */
    class ServerAlreadyRunning : ServerStartException()

    /** Any other bind failure. */
    class Unknown(
        cause: Throwable? = null,
    ) : ServerStartException(cause)
}

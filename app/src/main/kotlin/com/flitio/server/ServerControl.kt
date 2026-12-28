package com.flitio.server

import com.flitio.network.Addresses

/**
 * Values behind `GET /status` (issue #28 §3): the handler depends on this
 * interface, not on [ServerEngine].
 */
interface StatusProvider {
    /** The port actually bound, not the configured one (issue #14). */
    val port: Int

    /**
     * The one address model (issue #14): real LAN IPv4 (never the bind
     * address `0.0.0.0`) plus the `.local` name only while it resolves.
     */
    val addresses: Addresses

    /** Epoch millis of a successful start; 0 while stopped (spec #1 /status). */
    val serverStartedAtMillis: Long

    /** Epoch millis of the last accepted HTTP request; feeds the idle-timer. */
    val lastActivityAtMillis: Long
}

/**
 * Everything [ServerLifecycle] needs from a running server (issue #28 §2/§3):
 * the engine implements it, tests substitute a fake — no Ktor on the test classpath.
 */
interface ServerControl : StatusProvider {
    val isRunning: Boolean

    /**
     * Epoch millis of the last *content* request (`/upload`, `/files`…) — the
     * «Last activity» line (issue #41, variant C); `/status` polls never refresh it.
     */
    val lastContentActivityAtMillis: Long

    /** Bind the port. Non-blocking; throws [ServerStartException] on failure. */
    fun start()

    /** Stop the server and release the port (idempotent). */
    fun stop(
        gracePeriodMillis: Long,
        timeoutMillis: Long,
    )
}

/**
 * Start failures as codes, not messages (issue #28 §4 / #13): the type is the
 * signal, the cause stays for logs; [ServerLifecycle] maps them to [ServerErrorCode].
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

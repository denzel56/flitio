package com.dconnect.server

/**
 * State machine of the HTTP server (spec #1, issue #28 §2 — the type #13 asked
 * for): observable as a `StateFlow<ServerStatus>` from [ServerLifecycle], the
 * single owner of start/stop/idle. `Error.code` is an enum of machine codes —
 * never a string with text (spec #1 language policy).
 */
sealed interface ServerStatus {
    /** No server running (initial state, and after stop / idle-timeout). */
    data object Idle : ServerStatus

    /** Start enqueued on the lifecycle thread; bind not finished. */
    data object Starting : ServerStatus

    /** Bound and answering: [port] and the advertised [addresses] for the UI. */
    data class Running(
        val port: Int,
        val addresses: List<String>,
    ) : ServerStatus

    /** Stop in progress (explicit stop or idle-timeout). */
    data object Stopping : ServerStatus

    /** Start failed; the code maps to the UI text (`strings.xml`). */
    data class Error(
        val code: ServerErrorCode,
    ) : ServerStatus
}

/** Start-failure codes (issue #13: `port_in_use` / `already_running` / `unknown`). */
enum class ServerErrorCode(
    val code: String,
) {
    /** The port is taken by another process. */
    PORT_IN_USE("port_in_use"),

    /** `start()` while a server is already bound (idempotent starts hit this first). */
    ALREADY_RUNNING("already_running"),

    /** Anything else — an unexpected error during bind. */
    UNKNOWN("unknown"),
}

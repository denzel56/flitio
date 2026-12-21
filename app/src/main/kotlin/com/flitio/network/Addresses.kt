package com.flitio.network

/**
 * The one address model behind the UI, `GET /status` and the FGS notification
 * (issue #14): a single source instead of the former `List<String>`, so the
 * three consumers can never disagree.
 *
 * - [localName] — `flitio-<id>.local` **only while the name is actually
 *   advertised** (spec FR-1.2 / issue #14: `.local` before registration would
 *   be an address the user cannot open). `null` otherwise → the UI hides it and
 *   falls back to `IP:port` (FR-2.3).
 * - [ipv4] — a real connectable LAN address, **never the bind address
 *   `0.0.0.0`** (issue #14, PR #20 review). Empty when no interface is up —
 *   the UI disables copy/open for an empty address (#16); it is also empty
 *   while Wi-Fi is off (#79), so a mobile-network address can never leak in.
 * - [wifiOff] — Wi-Fi is off (issue #79): the UI shows «Включите Wi-Fi»
 *   instead of any address — the phone is unreachable from the computer
 *   then, whatever `ipv4` might otherwise say.
 * - [port] — the port the engine actually bound, not the configured one.
 */
data class Addresses(
    val localName: String?,
    val ipv4: String,
    val port: Int,
    val wifiOff: Boolean = false,
) {
    /** The `.local` name may be shown/opened only when it resolves (FR-1.2). */
    val mdnsRegistered: Boolean
        get() = localName != null

    /** `IP:port` — the always-available fallback (FR-2.3); empty without an IP. */
    val ipPort: String
        get() = if (ipv4.isEmpty()) "" else "$ipv4:$port"

    /** `<name>.local:port` — non-null only while [localName] is advertised. */
    val localTarget: String?
        get() = localName?.let { "$it:$port" }

    /**
     * Advertised targets for `GET /status` `addresses[]`: the `.local` target
     * first when it resolves, then `IP:port`, both with the `https` scheme
     * (issue #45 — the address is what the browser opens, and only TLS is
     * served). Either may be absent; the array itself is always present
     * (spec #1 HTTP API).
     */
    fun advertised(): List<String> =
        buildList {
            localTarget?.let { add("https://$it") }
            if (ipv4.isNotEmpty()) add("https://$ipPort")
        }
}

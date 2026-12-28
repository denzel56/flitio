package com.flitio.mdns

/**
 * Advertises the `.local` **host name** (issue #14): `NsdManager` registers a DNS-SD service, never an A record — [MdnsResponder]
 * answers that A query over UDP 5353; this seam lets tests substitute a fake instead of binding sockets.
 */
interface HostnameAdvertiser {
    /**
     * Start (or update) the advertisement of [name] (e.g. `flitio-ab12.local`)
     * resolving to [ipv4]. Returns true while queries for the name are answered.
     */
    fun advertise(
        name: String,
        ipv4: String,
    ): Boolean

    /** Stop advertising; idempotent. */
    fun stop()

    /** True while queries for the advertised name are being answered. */
    val isAdvertising: Boolean
}

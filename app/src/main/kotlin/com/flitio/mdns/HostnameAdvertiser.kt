package com.dconnect.mdns

/**
 * Advertises the `.local` **host name** of the app on the LAN (issue #14).
 *
 * Why a separate seam from [MdnsAdvertiser]: `NsdManager.registerService`
 * registers a DNS-SD *service* (`dconnect-<id>._http._tcp.local`), whose SRV
 * record points at the *device's* host name — it never creates an A record
 * for `dconnect-<id>.local`, which is what a browser resolves when the user
 * types the address. [MdnsResponder] supplies that A record over raw UDP 5353;
 * this interface lets `MdnsAdvertiser` drive it and lets tests substitute a
 * deterministic fake instead of binding sockets.
 */
interface HostnameAdvertiser {
    /**
     * Start (or update) the advertisement of [name] (e.g. `dconnect-ab12.local`)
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

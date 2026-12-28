package com.flitio.network

/**
 * The one address model behind the UI, `GET /status` and the FGS notification (issue #14). [localName] only while advertised
 * (FR-1.2 → `IP:port` else, FR-2.3); [ipv4] never `0.0.0.0`, empty on no Wi-Fi (#79); [wifiOff] asks for Wi-Fi; [port] is bound.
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
     * Advertised targets for `GET /status` `addresses[]`: `.local` first when
     * it resolves, then `IP:port`, both `https` (#45); array always present.
     */
    fun advertised(): List<String> =
        buildList {
            localTarget?.let { add("https://$it") }
            if (ipv4.isNotEmpty()) add("https://$ipPort")
        }
}

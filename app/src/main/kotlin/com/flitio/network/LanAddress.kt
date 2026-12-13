package com.dconnect.network

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Addresses of up, non-loopback interfaces — socket metadata only, no disk
 * or network I/O. Feeds `App.serverAddress` (the FGS notification text).
 * Enumeration failures answer null → the caller falls back to the `.local`
 * host name.
 *
 * Extracted from `App.kt` into `network/` (issue #28 §7) so the address logic
 * has a home of its own and its picker is unit-tested in
 * `PickLanAddressTest` next to it.
 */
internal fun lanIpv4(): String? =
    try {
        NetworkInterface
            .getNetworkInterfaces()
            ?.toList()
            ?.filter { it.isUp && !it.isLoopback }
            ?.flatMap { it.inetAddresses.toList() }
            ?.let { pickLanAddress(it) }
    } catch (e: Exception) {
        null // enumeration unavailable → .local fallback
    }

/**
 * Picks the LAN address for `App.serverAddress` out of enumerated interface
 * addresses (spec FR-1.2): IPv4 only, loopback and link-local dropped,
 * site-local (10/8, 172.16/12, 192.168/16) preferred so a VPN/tunnel address
 * never wins over the Wi-Fi one; falls back to the first remaining IPv4.
 * Top-level `internal` so contract tests cover it directly (PR #26 review #6).
 */
internal fun pickLanAddress(addresses: List<InetAddress>): String? {
    val ipv4 =
        addresses
            .filterIsInstance<Inet4Address>()
            .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
    return (ipv4.firstOrNull { it.isSiteLocalAddress } ?: ipv4.firstOrNull())?.hostAddress
}

package com.flitio.network

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Addresses of up, non-loopback interfaces — socket metadata only, no I/O. Feeds `App.serverAddress`; enumeration failure answers
 * null → the caller falls back to the `.local` host name (extracted from `App.kt`, issue #28 §7).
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
 * Picks the LAN address (spec FR-1.2): IPv4 only, loopback/link-local dropped, site-local (10/8, 172.16/12, 192.168/16) preferred
 * over VPN/tunnel, else the first remaining IPv4. Top-level `internal` for contract tests (PR #26 #6).
 */
internal fun pickLanAddress(addresses: List<InetAddress>): String? {
    val ipv4 =
        addresses
            .filterIsInstance<Inet4Address>()
            .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
    return (ipv4.firstOrNull { it.isSiteLocalAddress } ?: ipv4.firstOrNull())?.hostAddress
}

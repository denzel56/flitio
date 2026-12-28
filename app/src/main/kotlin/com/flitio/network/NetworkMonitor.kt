package com.flitio.network

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Wi-Fi state of the phone (issue #14 / spec FR-2.2): the flow `mDNS
 * re-registration and the «No Wi-Fi» UI status are built on.
 */
sealed interface WifiState {
    /** A Wi-Fi network is up **and** carries a usable IPv4 (spec is IPv4-only). */
    data class WifiConnected(
        val ipv4: String,
    ) : WifiState

    /** No Wi-Fi, or Wi-Fi without an IPv4 — the UI shows «Нет Wi-Fi» (FR-2.2). */
    data object NoWifi : WifiState
}

/**
 * Turns `ConnectivityManager.NetworkCallback` events into [wifiState] (issue #14 / FR-2.2). Callbacks arrive on the main thread — * state writes and inline listener delivery stay ordered; listeners must be cheap and not re-enter [start]/[stop]. Address source is
 * `LinkProperties`; sync reads in other callbacks are racy per platform docs, so [onAvailable] is best-effort, the rest read nothing.
 */
class NetworkMonitor(
    private val connectivityManager: ConnectivityManager,
) {
    private val _wifiState = MutableStateFlow<WifiState>(WifiState.NoWifi)

    /** Observable Wi-Fi state (issue #14): `WifiConnected(ip)` / `NoWifi`. */
    val wifiState: StateFlow<WifiState> = _wifiState.asStateFlow()

    private val listeners = CopyOnWriteArrayList<(WifiState) -> Unit>()

    /** Networks currently satisfying the Wi-Fi request; touched on the callback thread only. */
    private val trackedNetworks = LinkedHashSet<Network>()

    private val request: NetworkRequest =
        NetworkRequest
            .Builder()
            // Wi-Fi only, no NET_CAPABILITY_INTERNET on purpose: a LAN without
            // internet is exactly the spec scenario (the PC may be offline).
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

    @Volatile private var started = false

    /**
     * Exposed for tests: Robolectric's shadow can drive
     * `onLinkPropertiesChanged` only by invoking the callback directly.
     */
    internal val networkCallback: ConnectivityManager.NetworkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                track(network)
                // Not prohibited by onAvailable's docs (unlike onLost); a null or
                // empty answer here is tolerated — onLinkPropertiesChanged follows.
                publishIp(network)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                // No synchronous ConnectivityManager calls here (platform docs: they
                // race in this callback) and capabilities carry no address — the
                // authoritative update arrives via onLinkPropertiesChanged.
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties,
            ) {
                publish(network, linkProperties)
            }

            override fun onLost(network: Network) {
                val stillUp =
                    synchronized(trackedNetworks) {
                        trackedNetworks.remove(network)
                        trackedNetworks.isNotEmpty()
                    }
                // Single-Wi-Fi scenario (spec): losing the last Wi-Fi network means
                // no address — deregister mDNS and show «Нет Wi-Fi» (FR-2.2).
                if (!stillUp) publishState(WifiState.NoWifi)
            }
        }

    /**
     * Begin monitoring: publish the current state from a synchronous scan
     * (outside any callback), then subscribe. Idempotent.
     */
    fun start() {
        if (started) return
        started = true
        scanCurrentWifi()
        connectivityManager.registerNetworkCallback(request, networkCallback)
    }

    /**
     * Stop monitoring and reset to [WifiState.NoWifi] — without callbacks we cannot claim Wi-Fi is up. Idempotent (unregister may
     * throw if never registered — platform docs wrap it in a catch).
     */
    fun stop() {
        if (!started) return
        started = false
        try {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        } catch (e: IllegalArgumentException) {
            // never registered — nothing to undo
        }
        synchronized(trackedNetworks) { trackedNetworks.clear() }
        publishState(WifiState.NoWifi)
    }

    /**
     * Observe Wi-Fi changes, delivered inline on the callback thread. The current value is *not* replayed — read [wifiState] once
     * after adding; delivery is ordered, so nothing is lost between add and read.
     */
    fun addWifiStateListener(listener: (WifiState) -> Unit) {
        listeners.add(listener)
    }

    fun removeWifiStateListener(listener: (WifiState) -> Unit) {
        listeners.remove(listener)
    }

    /** Initial state before any callback: scan the currently up networks. */
    private fun scanCurrentWifi() {
        for (network in connectivityManager.allNetworks ?: return) {
            val capabilities = connectivityManager.getNetworkCapabilities(network) ?: continue
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            track(network)
            publishIp(network)
        }
    }

    private fun track(network: Network) {
        synchronized(trackedNetworks) { trackedNetworks.add(network) }
    }

    private fun publishIp(network: Network) {
        val linkProperties = connectivityManager.getLinkProperties(network) ?: return
        publish(network, linkProperties)
    }

    private fun publish(
        network: Network,
        linkProperties: LinkProperties,
    ) {
        track(network)
        val ipv4 = pickLanAddress(linkProperties.linkAddresses.map { it.address })
        publishState(
            // No IPv4 yet (DHCP in progress, IPv6-only): the product is
            // IPv4-only, so this counts as no usable Wi-Fi until the address
            // arrives with the next LinkProperties callback.
            ipv4?.let { WifiState.WifiConnected(it) } ?: WifiState.NoWifi,
        )
    }

    private fun publishState(newState: WifiState) {
        if (_wifiState.value == newState) return
        _wifiState.value = newState
        listeners.forEach { it(newState) }
    }
}

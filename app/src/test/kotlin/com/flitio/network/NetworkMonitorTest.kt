package com.dconnect.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.util.ReflectionHelpers
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Issue #14 DoD: «Юнит-тест `NetworkMonitor` на подменённом `ConnectivityManager`».
 *
 * The substitute is Robolectric's [ShadowConnectivityManager]: it serves every
 * `ConnectivityManager` answer the monitor reads (the initial scan,
 * `getLinkProperties`, `getNetworkCapabilities`) and records the
 * register/unregister calls. The system *events* are driven on the registered
 * [NetworkMonitor.networkCallback] directly — deliberately: the shadow's
 * `setNetworkCapabilities` matching rejects a request carrying the app's
 * requestor uid, and it cannot emit `onLinkPropertiesChanged` at all, which is
 * the only callback that carries addresses (see [NetworkMonitor]).
 */
@RunWith(RobolectricTestRunner::class)
class NetworkMonitorTest {
    private lateinit var connectivityManager: ConnectivityManager
    private lateinit var shadowConnectivityManager: ShadowConnectivityManager
    private lateinit var monitor: NetworkMonitor
    private lateinit var wifiNetwork: Network

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        connectivityManager = context.getSystemService(ConnectivityManager::class.java)
        shadowConnectivityManager = shadowOf(connectivityManager)
        monitor = NetworkMonitor(connectivityManager)

        // Robolectric's default state ships a Wi-Fi and a cellular network.
        wifiNetwork = connectivityManager.allNetworks.first { hasTransport(it, NetworkCapabilities.TRANSPORT_WIFI) }
    }

    @After
    fun tearDown() {
        monitor.stop()
    }

    private fun hasTransport(
        network: Network,
        transport: Int,
    ): Boolean = connectivityManager.getNetworkCapabilities(network)?.hasTransport(transport) == true

    private fun linkProperties(ip: String): LinkProperties {
        val bytes =
            ip
                .split('.')
                .map(String::toInt)
                .map(Int::toByte)
                .toByteArray()
        // LinkAddress's public constructors are hidden from the SDK stub — the
        // (InetAddress, int) one exists in the runtime Robolectric loads, so it
        // is invoked reflectively (the sanctioned way per ShadowConnectivityManager).
        val linkAddress =
            ReflectionHelpers.callConstructor(
                LinkAddress::class.java,
                ReflectionHelpers.ClassParameter.from(InetAddress::class.java, Inet4Address.getByAddress(bytes)),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, 24),
            )
        return LinkProperties().apply { setLinkAddresses(listOf(linkAddress)) }
    }

    /** The shadow posts callbacks to the main looper — flush them like the app does. */
    private fun idleMain() = shadowOf(Looper.getMainLooper()).idle()

    /** Simulate "Wi-Fi connected with [ip]": address into the shadow, then the system events. */
    private fun connectWifi(ip: String) {
        val linkProperties = linkProperties(ip)
        shadowConnectivityManager.setLinkProperties(wifiNetwork, linkProperties)
        monitor.networkCallback.onAvailable(wifiNetwork)
        monitor.networkCallback.onLinkPropertiesChanged(wifiNetwork, linkProperties)
    }

    /** Simulate the system reporting the Wi-Fi network gone. */
    private fun loseWifi() {
        monitor.networkCallback.onLost(wifiNetwork)
    }

    @Test
    fun `starts with NoWifi when no address is known yet`() {
        monitor.start()

        // The initial scan sees the Wi-Fi network but no LinkProperties yet —
        // an IPv4-only product must not claim a usable address before it has one.
        assertEquals(WifiState.NoWifi, monitor.wifiState.value)
    }

    @Test
    fun `wifi with an IPv4 publishes WifiConnected`() {
        monitor.start()

        connectWifi("192.168.1.42")

        assertEquals(WifiState.WifiConnected("192.168.1.42"), monitor.wifiState.value)
    }

    @Test
    fun `an address learned before start is published by the initial scan`() {
        shadowConnectivityManager.setLinkProperties(wifiNetwork, linkProperties("10.0.0.7"))

        monitor.start()

        assertEquals(WifiState.WifiConnected("10.0.0.7"), monitor.wifiState.value)
    }

    @Test
    fun `link properties change updates the ip without a capability event`() {
        monitor.start()
        connectWifi("192.168.1.42")

        // A DHCP renew / roam changes only LinkProperties — the authoritative
        // callback for addresses (the shadow cannot emit it, so call it directly).
        monitor.networkCallback.onLinkPropertiesChanged(wifiNetwork, linkProperties("192.168.1.77"))

        assertEquals(WifiState.WifiConnected("192.168.1.77"), monitor.wifiState.value)
    }

    @Test
    fun `losing the wifi network publishes NoWifi`() {
        monitor.start()
        connectWifi("192.168.1.42")

        loseWifi()

        assertEquals(WifiState.NoWifi, monitor.wifiState.value)
    }

    @Test
    fun `stop unregisters the callback and resets the state`() {
        monitor.start()
        connectWifi("192.168.1.42")

        monitor.stop()

        assertEquals(WifiState.NoWifi, monitor.wifiState.value)
        assertFalse(
            "the callback must be unregistered on stop",
            shadowConnectivityManager.networkCallbacks.contains(monitor.networkCallback),
        )
        // Idempotent: a second stop and a stop-before-start are no-ops.
        monitor.stop()
        monitor = NetworkMonitor(connectivityManager)
        monitor.stop()
    }

    @Test
    fun `listeners receive every transition inline and stop after removal`() {
        monitor.start()
        val received = mutableListOf<WifiState>()
        val listener: (WifiState) -> Unit = { received.add(it) }
        monitor.addWifiStateListener(listener)

        connectWifi("192.168.1.42")
        loseWifi()

        assertEquals(
            listOf<WifiState>(WifiState.WifiConnected("192.168.1.42"), WifiState.NoWifi),
            received,
        )

        monitor.removeWifiStateListener(listener)
        connectWifi("192.168.1.43")
        assertEquals("a removed listener must not be called", 2, received.size)
    }
}

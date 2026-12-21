package com.flitio.mdns

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.flitio.network.NetworkMonitor
import com.flitio.network.WifiState
import com.flitio.storage.AppIdManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 * Issue #14: `MdnsAdvertiser` drives NsdManager + the hostname responder +
 * the MulticastLock from the Wi-Fi state. The shadowed `NsdManager` confirms
 * registrations inline (direct callback executor), the shadowed
 * `ConnectivityManager` serves every address answer, Wi-Fi events are driven
 * on the registered callback (see NetworkMonitorTest for why), and a fake
 * [HostnameAdvertiser] stands in for the socket responder.
 */
@RunWith(RobolectricTestRunner::class)
class MdnsAdvertiserTest {
    /** Records what the advertiser told the A-record responder. */
    private class FakeHostnameAdvertiser : HostnameAdvertiser {
        var advertisedName: String? = null
        var advertisedIp: String? = null
        var stopCalls = 0

        override val isAdvertising: Boolean
            get() = advertisedName != null

        override fun advertise(
            name: String,
            ipv4: String,
        ): Boolean {
            advertisedName = name
            advertisedIp = ipv4
            return true
        }

        override fun stop() {
            stopCalls++
            advertisedName = null
            advertisedIp = null
        }
    }

    private lateinit var context: Context
    private lateinit var appIdManager: AppIdManager
    private lateinit var networkMonitor: NetworkMonitor
    private lateinit var shadowConnectivityManager: ShadowConnectivityManager
    private lateinit var nsdManager: NsdManager
    private lateinit var multicastLock: WifiManager.MulticastLock
    private lateinit var responder: FakeHostnameAdvertiser
    private lateinit var advertiser: MdnsAdvertiser
    private lateinit var wifiNetwork: android.net.Network

    private val wifiIp = "192.168.1.42"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        appIdManager = AppIdManager(context)
        networkMonitor = NetworkMonitor(context.getSystemService(ConnectivityManager::class.java))
        shadowConnectivityManager = shadowOf(context.getSystemService(ConnectivityManager::class.java))
        nsdManager = context.getSystemService(NsdManager::class.java)
        multicastLock =
            context
                .getSystemService(WifiManager::class.java)
                .createMulticastLock("test")
                .apply { setReferenceCounted(false) }
        responder = FakeHostnameAdvertiser()
        advertiser = MdnsAdvertiser(nsdManager, multicastLock, appIdManager, networkMonitor, responder)

        wifiNetwork =
            context
                .getSystemService(ConnectivityManager::class.java)
                .allNetworks
                .first {
                    context
                        .getSystemService(ConnectivityManager::class.java)
                        .getNetworkCapabilities(it)
                        ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ==
                        true
                }

        // Monitor first (its initial scan runs), then Wi-Fi up with an address —
        // the same order the system produces them in.
        networkMonitor.start()
        connectWifi(wifiIp)
    }

    @After
    fun tearDown() {
        advertiser.stop()
        networkMonitor.stop()
        appIdManager.resetId()
    }

    /** Simulate the system's Wi-Fi events; every address answer comes from the shadow. */
    private fun connectWifi(ip: String) {
        val linkProperties = linkProperties(ip)
        shadowConnectivityManager.setLinkProperties(wifiNetwork, linkProperties)
        networkMonitor.networkCallback.onAvailable(wifiNetwork)
        networkMonitor.networkCallback.onLinkPropertiesChanged(wifiNetwork, linkProperties)
    }

    private fun loseWifi() {
        networkMonitor.networkCallback.onLost(wifiNetwork)
    }

    /** See NetworkMonitorTest: LinkAddress's constructors are hidden from the SDK stub. */
    private fun linkProperties(ip: String): android.net.LinkProperties {
        val bytes =
            ip
                .split('.')
                .map(String::toInt)
                .map(Int::toByte)
                .toByteArray()
        val linkAddress =
            ReflectionHelpers.callConstructor(
                android.net.LinkAddress::class.java,
                ReflectionHelpers.ClassParameter.from(InetAddress::class.java, Inet4Address.getByAddress(bytes)),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType!!, 24),
            )
        return android.net.LinkProperties().apply { setLinkAddresses(listOf(linkAddress)) }
    }

    /** The service info the advertiser is expected to have registered. */
    private fun expectedServiceInfo(id: String = appIdManager.idValue): NsdServiceInfo =
        NsdServiceInfo().apply {
            serviceName = "flitio-$id"
            serviceType = "_http._tcp"
            port = 17321
        }

    @Test
    fun `start with wifi advertises the hostname, registers the service and holds the lock`() {
        advertiser.start(17321)

        assertEquals("flitio-${appIdManager.idValue}.local", responder.advertisedName)
        assertEquals(wifiIp, responder.advertisedIp)
        assertTrue("MulticastLock must be held while advertising", multicastLock.isHeld)

        val addresses = advertiser.addresses.value
        assertEquals("flitio-${appIdManager.idValue}.local", addresses.localName)
        assertEquals(wifiIp, addresses.ipv4)
        assertEquals(17321, addresses.port)
        assertEquals("$wifiIp:17321", addresses.ipPort)
        assertFalse("issue #79: Wi-Fi is up, so the wifi-off state is off", addresses.wifiOff)

        // FR-2.1: the DNS-SD service is registered with NsdManager (shadowed,
        // confirmed inline by the direct callback executor).
        assertNotNull(
            "the _http._tcp service must be registered",
            shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo()),
        )
    }

    @Test
    fun `stop deregisters, stops the responder and releases the MulticastLock`() {
        advertiser.start(17321)
        assertNotNull(shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo()))

        advertiser.stop()

        // Issue #14 DoD: the lock is released with the server.
        assertFalse("MulticastLock must be released on stop", multicastLock.isHeld)
        assertNull(advertiser.addresses.value.localName)
        assertEquals(1, responder.stopCalls)
        assertNull(
            "the service must be deregistered",
            shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo()),
        )
        // Idempotent: a second stop changes nothing.
        advertiser.stop()
        assertEquals(1, responder.stopCalls)
    }

    @Test
    fun `wifi loss deregisters and wifi return restores the registration (FR-2-2)`() {
        advertiser.start(17321)
        assertEquals(WifiState.WifiConnected(wifiIp), networkMonitor.wifiState.value)

        loseWifi()

        assertEquals(WifiState.NoWifi, networkMonitor.wifiState.value)
        assertNull(advertiser.addresses.value.localName)
        // Issue #79: no address from another network may survive the Wi-Fi
        // loss — `ipv4` must be empty (the lanIpv4 fallback must not fire on
        // NoWifi) and the flag tells the UI to ask for Wi-Fi.
        assertEquals("", advertiser.addresses.value.ipv4)
        assertTrue("issue #79: NoWifi must be flagged for the UI", advertiser.addresses.value.wifiOff)
        assertNull(shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo()))
        assertEquals(1, responder.stopCalls)
        assertTrue("the lock is held while the server runs", multicastLock.isHeld)

        connectWifi(wifiIp)

        assertEquals("flitio-${appIdManager.idValue}.local", responder.advertisedName)
        assertNotNull(
            "the registration must be restored on Wi-Fi return",
            shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo()),
        )
        assertEquals("flitio-${appIdManager.idValue}.local", advertiser.addresses.value.localName)
        assertFalse("issue #79: the flag clears when Wi-Fi returns", advertiser.addresses.value.wifiOff)
        assertEquals(wifiIp, advertiser.addresses.value.ipv4)
    }

    @Test
    fun `an IP change re-registers without changing the name (FR-2-2)`() {
        advertiser.start(17321)
        val name = responder.advertisedName

        connectWifi("192.168.1.77")

        assertEquals("the name must survive a network change", name, responder.advertisedName)
        assertEquals("192.168.1.77", responder.advertisedIp)
        assertEquals("192.168.1.77", advertiser.addresses.value.ipv4)
        // The registration was dropped and made again under the new IP.
        assertNotNull(shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo()))
    }

    @Test
    fun `name conflict regenerates the id exactly once (FR-2-4)`() {
        advertiser.start(17321)
        val originalId = appIdManager.idValue
        val firstListener = shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo(originalId))
        assertNotNull(firstListener)

        firstListener!!.onRegistrationFailed(expectedServiceInfo(originalId), NsdManager.FAILURE_ALREADY_ACTIVE)

        val regeneratedId = appIdManager.idValue
        assertNotEquals("one regeneration is required", originalId, regeneratedId)
        assertTrue(advertiser.nameConflict.value)
        assertEquals("flitio-$regeneratedId.local", responder.advertisedName)
        assertNotNull(
            "the service must be registered under the new name",
            shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo(regeneratedId)),
        )
        assertEquals("flitio-$regeneratedId.local", advertiser.addresses.value.localName)

        // A second conflict must NOT regenerate again — no loop (issue #14).
        val secondListener = shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo(regeneratedId))
        secondListener!!.onRegistrationFailed(expectedServiceInfo(regeneratedId), NsdManager.FAILURE_ALREADY_ACTIVE)

        assertEquals("only one regeneration per session", regeneratedId, appIdManager.idValue)
    }

    @Test
    fun `an auto-renamed registration regenerates the id exactly once (FR-2-4)`() {
        advertiser.start(17321)
        val originalId = appIdManager.idValue
        val listener = shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo(originalId))!!

        // The platform reports the name it actually registered; on a conflict it
        // auto-renames instead of failing (docs: "the name is subject to change
        // based on conflicts") — that renamed answer is FR-2.4's signal.
        val renamed =
            NsdServiceInfo().apply {
                serviceName = "flitio-$originalId (2)"
                serviceType = "_http._tcp"
                port = 17321
            }
        listener.onServiceRegistered(renamed)

        val regeneratedId = appIdManager.idValue
        assertNotEquals(originalId, regeneratedId)
        assertTrue(advertiser.nameConflict.value)
        assertEquals("flitio-$regeneratedId.local", responder.advertisedName)
        assertNotNull(
            "the service must be registered under the regenerated id",
            shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo(regeneratedId)),
        )
    }

    @Test
    fun `a refused registration is non-blocking and keeps the IP fallback (FR-2-3)`() {
        advertiser.start(17321)
        val id = appIdManager.idValue
        val listener = shadowOf(nsdManager).getRegistrationListener(expectedServiceInfo(id))!!

        listener.onRegistrationFailed(expectedServiceInfo(id), NsdManager.FAILURE_INTERNAL_ERROR)

        // No crash, no id regeneration, no conflict flag — and the advertised
        // addresses still carry the working IP:port.
        assertEquals(id, appIdManager.idValue)
        assertFalse(advertiser.nameConflict.value)
        assertEquals("$wifiIp:17321", advertiser.addresses.value.ipPort)
    }

    @Test
    fun `start is idempotent for the same port`() {
        advertiser.start(17321)
        advertiser.start(17321)

        // One listener registration per session: the shadow would throw on a
        // double registration with the same listener, and stop must see one.
        advertiser.stop()
        assertFalse(multicastLock.isHeld)
    }
}

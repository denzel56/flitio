package com.flitio.mdns

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.flitio.network.Addresses
import com.flitio.network.NetworkMonitor
import com.flitio.network.WifiState
import com.flitio.storage.AppIdManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

/**
 * mDNS authority of the app (issue #14, spec FR-2): advertises the `.local`
 * address for as long as the server runs on Wi-Fi and owns the one
 * [Addresses] model that `GET /status`, the UI and the FGS notification read.
 *
 * Two mechanisms, both required (issue #14, variant B):
 * - **[NsdManager]** registers the DNS-SD service `flitio-<id>._http._tcp`
 *   (spec FR-2.1) and detects name conflicts (FR-2.4 → one
 *   [AppIdManager.resetId], never a re-registration loop);
 * - **[HostnameAdvertiser]** (the [MdnsResponder] in production) answers the
 *   A query for `flitio-<id>.local` — a *service* registration alone does
 *   not make the host name resolvable in a browser (see [HostnameAdvertiser]).
 *
 * The `.local` name is exposed in [addresses] (`localName`) only while that
 * A-record responder is up — that is exactly when a browser can open it
 * (FR-1.2 / issue #14 API requirements). Everything else degrades to
 * `IP:port` (FR-2.3) and never crashes: a refused registration, a failed
 * socket bind or a router blocking multicast are all non-blocking.
 *
 * Lifecycle: [start] when the server reaches `Running` and [stop] when it
 * stops (wired by [com.flitio.App] to `ServerLifecycle.status`); the
 * [WifiManager.MulticastLock] is acquired in [start] and **released in [stop]**
 * (issue #14 DoD), even for an idle-timer stop.
 *
 * Threading: [start]/[stop] arrive on the main thread (status listeners) and
 * the Wi-Fi events on the main thread (system callbacks); `NsdManager`
 * callbacks may come from a framework thread — every mutation is under [lock].
 */
class MdnsAdvertiser(
    private val nsdManager: NsdManager,
    private val multicastLock: WifiManager.MulticastLock,
    private val idManager: AppIdManager,
    private val networkMonitor: NetworkMonitor,
    private val responder: HostnameAdvertiser,
) {
    private enum class Phase {
        IDLE,
        REGISTERING,
        REGISTERED,
        UNREGISTERING,
    }

    companion object {
        private const val TAG = "MdnsAdvertiser"

        /** The 3-arg overload is fine everywhere; API 33+ recommends the executor one. */
        private val CALLBACK_EXECUTOR = Executor { command -> command.run() }
    }

    private val lock = Any()

    private var started = false
    private var port: Int = idManager.serverPort
    private var wifiIp: String? = null
    private var phase = Phase.IDLE
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var registeredIp: String? = null

    /** The service name we asked for — a *different* one back means a conflict (FR-2.4). */
    private var requestedServiceName: String? = null
    private var conflictRetried = false
    private var cancelAfterRegister = false

    private val _addresses = MutableStateFlow(Addresses(localName = null, ipv4 = "", port = idManager.serverPort))

    /**
     * The single address model (issue #14): live, updated on every Wi-Fi/IP
     * change, mDNS registration result and id regeneration. `localName` is
     * null until the `.local` name actually resolves.
     *
     * While no server runs (`Idle`/`Error`) the port stays the saved one
     * (issue #49 — the port a start would bind first); in that state
     * `GET /status` is not served at all, and the UI keeps addresses hidden
     * (FR-1.4), so no consumer can see a port nobody listens on. `start(port)`
     * replaces it with the port the engine actually bound.
     */
    val addresses: StateFlow<Addresses> = _addresses.asStateFlow()

    private val _nameConflict = MutableStateFlow(false)

    /**
     * FR-2.4 / issue #14: true after the single forced id regeneration on a
     * name conflict — the UI (#16) shows the warning from this flag; it resets
     * on the next [start].
     */
    val nameConflict: StateFlow<Boolean> = _nameConflict.asStateFlow()

    /** The Wi-Fi listener; registered only between [start] and [stop]. */
    private val wifiListener: (WifiState) -> Unit = { state ->
        synchronized(lock) {
            if (started) {
                wifiIp = (state as? WifiState.WifiConnected)?.ipv4
                reconcile()
            }
        }
    }

    /**
     * Start advertising for a server that just reached `Running` on [port].
     * Idempotent for the same port; a different port restarts the session
     * (the id regeneration budget and the conflict flag reset with it).
     */
    fun start(port: Int) {
        synchronized(lock) {
            if (started && this.port == port) return
            if (started) teardown()
            started = true
            this.port = port
            conflictRetried = false
            _nameConflict.value = false
            acquireMulticastLock()
            networkMonitor.addWifiStateListener(wifiListener)
            wifiIp = (networkMonitor.wifiState.value as? WifiState.WifiConnected)?.ipv4
            reconcile()
        }
    }

    /**
     * Stop advertising: deregister mDNS, stop the A-record responder and
     * **release the MulticastLock** — called on every server stop, explicit
     * or idle-timer (issue #14 DoD). Idempotent.
     */
    fun stop() {
        synchronized(lock) {
            if (!started) return
            teardown()
        }
    }

    /** Runs on [lock]; leaves the session down and publishes the final state. */
    private fun teardown() {
        started = false
        networkMonitor.removeWifiStateListener(wifiListener)
        wifiIp = null
        responder.stop()
        when (phase) {
            Phase.REGISTERED -> unregister()

            // Cannot cancel an in-flight registration; the callback tears it down.
            Phase.REGISTERING -> cancelAfterRegister = true

            Phase.IDLE, Phase.UNREGISTERING -> Unit
        }
        releaseMulticastLock()
        publishAddresses()
    }

    /**
     * The one decision function: what should be advertised *right now* (issue
     * #14). Server off or no Wi-Fi → nothing (FR-2.2: loss ⇒ deregistration);
     * otherwise ensure the A-record responder and the NsdManager registration
     * match the current name and IP — a changed IP re-registers, an unchanged
     * pair is a no-op (no re-registration loop).
     */
    private fun reconcile() {
        val ip = wifiIp
        if (!started || ip == null) {
            // Idempotent: a teardown or an earlier loss already stopped it.
            if (responder.isAdvertising) responder.stop()
            when (phase) {
                Phase.REGISTERED -> unregister()
                Phase.REGISTERING -> cancelAfterRegister = true
                Phase.IDLE, Phase.UNREGISTERING -> Unit
            }
            publishAddresses()
            return
        }

        // The hostname A record first: it is what browsers resolve, and it is
        // independent of the NsdManager outcome (FR-2.3).
        val hostName = hostName()
        if (!responder.isAdvertising || lastAdvertisedName != hostName || lastAdvertisedIp != ip) {
            responder.advertise(hostName, ip)
            lastAdvertisedName = hostName
            lastAdvertisedIp = ip
        }

        when (phase) {
            Phase.IDLE -> register(ip)

            // The IP changed under a live registration: drop it and re-register
            // (FR-2.2); onServiceUnregistered re-runs reconcile() and registers.
            Phase.REGISTERED -> if (registeredIp != ip) unregister()

            Phase.REGISTERING, Phase.UNREGISTERING -> Unit // the callback re-runs reconcile()
        }
        publishAddresses()
    }

    /** Runs on [lock]. FR-2.1: `_http._tcp` named `flitio-<id>`. */
    private fun register(ip: String) {
        phase = Phase.REGISTERING
        registeredIp = ip
        val listener = makeRegistrationListener()
        registrationListener = listener
        try {
            val info = serviceInfo()
            requestedServiceName = info.serviceName
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, CALLBACK_EXECUTOR, listener)
            } else {
                nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            }
        } catch (e: Exception) {
            // Non-blocking (FR-2.3): IP:port keeps working, no crash.
            Log.w(TAG, "registerService failed: ${e.javaClass.simpleName}")
            phase = Phase.IDLE
            registrationListener = null
        }
    }

    /** Runs on [lock]. Safe after a failed registration (docs: may throw). */
    private fun unregister() {
        val listener = registrationListener
        if (listener == null) {
            phase = Phase.IDLE
            return
        }
        phase = Phase.UNREGISTERING
        try {
            nsdManager.unregisterService(listener)
        } catch (e: IllegalArgumentException) {
            // Platform docs: throws on T SDK ext < 22 when the listener was
            // already unregistered or failed to register.
            phase = Phase.IDLE
            registrationListener = null
        }
    }

    private fun makeRegistrationListener(): NsdManager.RegistrationListener =
        object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                synchronized(lock) {
                    phase = Phase.REGISTERED
                    // The framework owns the final name and auto-renames on a
                    // conflict (docs: "The name is subject to change based on
                    // conflicts with other services advertised on the same
                    // network") — a name we did not ask for is FR-2.4's signal.
                    registeredServiceName = serviceInfo.serviceName
                    if (serviceInfo.serviceName != requestedServiceName && !conflictRetried && started) {
                        conflictRetried = true
                        _nameConflict.value = true
                        Log.w(TAG, "service name conflict (registered as ${serviceInfo.serviceName}) — regenerating the app id (FR-2.4)")
                        idManager.resetId()
                        // Drop the renamed registration; onServiceUnregistered
                        // re-runs reconcile(), which registers under the new id.
                        unregister()
                        publishAddresses()
                        return@synchronized
                    }
                    if (cancelAfterRegister) {
                        cancelAfterRegister = false
                        unregister()
                    } else {
                        reconcile()
                    }
                }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                synchronized(lock) {
                    phase = Phase.IDLE
                    registrationListener = null
                    registeredIp = null
                    registeredServiceName = null
                    reconcile() // decides: re-register (IP/return), stay down, …
                }
            }

            override fun onRegistrationFailed(
                serviceInfo: NsdServiceInfo,
                errorCode: Int,
            ) {
                synchronized(lock) {
                    phase = Phase.IDLE
                    registrationListener = null
                    cancelAfterRegister = false
                    if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && !conflictRetried && started) {
                        // FR-2.4, second signal: "the operation failed because it
                        // is already active" (value 3 on API 31+, verified against
                        // android-31/android-37.2 jars) — a fresh listener means
                        // the name/registration is taken. Exactly one id
                        // regeneration per server session, then either it
                        // registers or it fails into the IP fallback — never a
                        // regeneration loop.
                        conflictRetried = true
                        _nameConflict.value = true
                        Log.w(TAG, "service name conflict — regenerating the app id (FR-2.4)")
                        idManager.resetId()
                        reconcile()
                    } else {
                        // FR-2.3: a refused registration is not fatal — the
                        // A-record responder still serves .local, and nothing retries
                        // until the network state actually changes.
                        Log.w(TAG, "mDNS registration failed, code=$errorCode — keeping the IP fallback")
                        publishAddresses()
                    }
                }
            }

            override fun onUnregistrationFailed(
                serviceInfo: NsdServiceInfo,
                errorCode: Int,
            ) {
                synchronized(lock) {
                    phase = Phase.IDLE
                    registrationListener = null
                    reconcile()
                }
            }
        }

    /** `flitio-<id>.local` — one source: [AppIdManager] (re-read after a conflict). */
    private fun hostName(): String = idManager.hostName

    /** `flitio-<id>` — the service name is the host name without `.local` (FR-2.1). */
    private fun serviceInfo(): NsdServiceInfo =
        NsdServiceInfo().apply {
            serviceName = hostName().removeSuffix(".local")
            serviceType = "_http._tcp"
            port = this@MdnsAdvertiser.port
        }

    /**
     * Publishes the model every consumer reads; [localName] only when it
     * resolves. The `lanIpv4()` fallback is deliberately gone (issue #79):
     * on `NoWifi` it could hand back a mobile-network address the computer
     * cannot reach — [WifiState.NoWifi] answers an empty `ipv4` and sets
     * [Addresses.wifiOff], so the UI asks for Wi-Fi instead of showing a
     * useless IP.
     */
    private fun publishAddresses() {
        val wifiState = networkMonitor.wifiState.value
        val ip = (wifiState as? WifiState.WifiConnected)?.ipv4 ?: ""
        val localName = if (responder.isAdvertising) hostName() else null
        _addresses.value =
            Addresses(
                localName = localName,
                ipv4 = ip,
                port = port,
                wifiOff = wifiState == WifiState.NoWifi,
            )
    }

    private fun acquireMulticastLock() {
        try {
            if (!multicastLock.isHeld) multicastLock.acquire()
        } catch (e: SecurityException) {
            // CHANGE_WIFI_MULTICAST_STATE is in the manifest; on T ext 7+ the
            // system manages multicast for foreground apps anyway (docs).
            Log.w(TAG, "multicast lock not acquired: ${e.javaClass.simpleName}")
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock.isHeld) multicastLock.release()
        } catch (e: Exception) {
            Log.w(TAG, "multicast lock not released: ${e.javaClass.simpleName}")
        }
    }

    /** Name/IP the responder was last told — to avoid re-advertising unchanged pairs. */
    private var lastAdvertisedName: String? = null
    private var lastAdvertisedIp: String? = null

    /** The name NsdManager confirmed; kept for logs and future UI details. */
    @Suppress("unused")
    private var registeredServiceName: String? = null
}

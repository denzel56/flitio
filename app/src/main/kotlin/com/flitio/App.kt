package com.flitio

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.wifi.WifiManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.flitio.mdns.MdnsAdvertiser
import com.flitio.mdns.MdnsResponder
import com.flitio.network.NetworkMonitor
import com.flitio.server.ServerEngine
import com.flitio.server.ServerLifecycle
import com.flitio.server.ServerStatus
import com.flitio.server.StaticHandler
import com.flitio.server.TlsIdentity
import com.flitio.storage.AppIdManager
import com.flitio.storage.FileRepository
import com.flitio.ui.MainViewModel
import java.io.File
import kotlin.system.exitProcess

/**
 * Composition root (issue #28 §2): dependency wiring, mDNS lifetime (issue #14)
 * and the FGS notification address; [serverLifecycle] owns start/stop/idle-timer.
 */
class App : Application() {
    /** One instance per process, shared by [serverLifecycle] and the mDNS name. */
    private val appIdManager: AppIdManager by lazy { AppIdManager(this) }

    /**
     * One instance per process (PR #26 review): [FileRepository] owns prefs +
     * a metadata lock — recreating it on stop/start would duplicate locks.
     */
    private val fileRepository: FileRepository by lazy { FileRepository(this, appIdManager) }

    /**
     * Wi-Fi state for mDNS re-registration (issue #14): started once in
     * [onCreate]; the initial scan fills the address before the server starts.
     */
    private val networkMonitor: NetworkMonitor by lazy {
        NetworkMonitor(getSystemService(ConnectivityManager::class.java))
    }

    /** A-record responder for `flitio-<id>.local` (issue #14, variant B). */
    private val mdnsResponder: MdnsResponder by lazy { MdnsResponder() }

    /**
     * The mDNS authority (issue #14): NsdManager service + hostname responder,
     * MulticastLock and the one `Addresses` model every consumer reads.
     */
    private val mdnsAdvertiser: MdnsAdvertiser by lazy {
        MdnsAdvertiser(
            nsdManager = getSystemService(NsdManager::class.java),
            multicastLock =
                getSystemService(WifiManager::class.java)
                    .createMulticastLock(MULTICAST_LOCK_TAG)
                    .apply { setReferenceCounted(false) },
            idManager = appIdManager,
            networkMonitor = networkMonitor,
            responder = mdnsResponder,
        )
    }

    /**
     * TLS identity (issue #45): key in AndroidKeyStore, public cert in filesDir;
     * host read per start — an ID reset forces a fresh pair (exception clears).
     */
    private val tlsIdentity: TlsIdentity by lazy {
        TlsIdentity(File(filesDir, TLS_CERTIFICATE_FILE)) { appIdManager.hostName }
    }

    /**
     * Process-wide server state machine (issue #28 §2) — `App` only passes it
     * on; addresses come from the mDNS model (issue #14), one `Addresses` for all.
     */
    val serverLifecycle: ServerLifecycle by lazy {
        ServerLifecycle(
            createControl = {
                ServerEngine(
                    repository = fileRepository,
                    staticContent = StaticHandler(this),
                    addressSupplier = { mdnsAdvertiser.addresses.value },
                    portStore = appIdManager,
                    tlsIdentity = tlsIdentity,
                )
            },
            addressSource = mdnsAdvertiser.addresses,
        )
    }

    /**
     * Factory of the screen's ViewModel (issue #16): wires the UI to the
     * process-wide dependencies — lifecycle, repository, app id, mDNS conflict flag.
     */
    val mainViewModelFactory: ViewModelProvider.Factory by lazy {
        viewModelFactory {
            initializer {
                MainViewModel(
                    context = applicationContext,
                    lifecycle = serverLifecycle,
                    repository = fileRepository,
                    idManager = appIdManager,
                    nameConflictSource = mdnsAdvertiser.nameConflict,
                    restartApp = { restartProcess() },
                )
            }
        }
    }

    /**
     * «Сбросить ID» (issue #16): id already regenerated in [AppIdManager]; the
     * relaunch intent is scheduled *before* exit, `START_STICKY` (#12) covers the gap.
     */
    private fun restartProcess() {
        val relaunch =
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
        val pending =
            PendingIntent.getActivity(
                this,
                // requestCode
                0,
                relaunch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        // Two relaunch paths (review of #35, item 4): the alarm survives this
        // process dying; startActivity is the fallback when a battery saver
        // (EMUI) drops alarms. If both fire, the second is a no-op (CLEAR_TASK).
        getSystemService(AlarmManager::class.java)
            .set(AlarmManager.RTC, System.currentTimeMillis() + RESTART_DELAY_MILLIS, pending)
        runCatching { startActivity(relaunch) }
        exitProcess(0)
    }

    override fun onCreate() {
        super.onCreate()
        networkMonitor.start()
        // mDNS lives exactly as long as the server (issue #14): `Running` →
        // advertise (acquire the MulticastLock), any other state → deregister
        // and release it — including an idle-timer stop. Delivered on the main
        // thread; both advertiser calls are idempotent.
        serverLifecycle.addStatusListener { status ->
            if (status is ServerStatus.Running) {
                mdnsAdvertiser.start(status.port)
            } else {
                mdnsAdvertiser.stop()
            }
        }
        // Warm the app id off the main thread: the FGS notification reads it in
        // onStartCommand and the first generation commits synchronously (issue #12
        // review, #4). Thread-safe, so losing the race is harmless.
        Thread({ appIdManager.hostName }, "flitio-appid-warmup")
            .apply { isDaemon = true }
            .start()
    }

    /**
     * FGS notification address from the shared [Addresses] model (issue #14):
     * `.local`/`IP:port`/host name, saved port until `Running` (#49), `https` (#45).
     */
    val serverAddress: String
        get() {
            val addresses = mdnsAdvertiser.addresses.value
            val target =
                addresses.localTarget
                    ?: addresses.ipPort.ifEmpty { "${appIdManager.hostName}:${appIdManager.serverPort}" }
            return "https://$target"
        }

    companion object {
        /** Held while mDNS is advertised; released when the server stops (issue #14). */
        private const val MULTICAST_LOCK_TAG = "flitio-mdns"

        /** Let the process die before the scheduled relaunch of [restartProcess]. */
        private const val RESTART_DELAY_MILLIS = 500L

        /** The persisted TLS certificate next to the key (issue #45). */
        private const val TLS_CERTIFICATE_FILE = "tls_cert.pem"
    }
}

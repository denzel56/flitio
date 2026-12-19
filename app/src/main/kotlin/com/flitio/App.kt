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
 * Composition root (issue #28 §2): creates the storage and network
 * dependencies and holds a *reference* to [serverLifecycle] — the single owner
 * of start/stop, the state machine and the idle-timer. All orchestration logic
 * lives elsewhere; what stays is dependency wiring, the mDNS lifetime (issue
 * #14) and the address shown in the FGS notification.
 */
class App : Application() {
    /** One instance per process, shared by [serverLifecycle] and the mDNS name. */
    private val appIdManager: AppIdManager by lazy { AppIdManager(this) }

    /**
     * One instance per process (PR #26 review): [FileRepository] owns a
     * SharedPreferences handle and a metadata lock — recreating it on every
     * stop/start would accumulate duplicate locks over the same prefs. Stateless
     * between calls, so sharing is safe.
     */
    private val fileRepository: FileRepository by lazy { FileRepository(this, appIdManager) }

    /**
     * Wi-Fi state for mDNS re-registration (issue #14): started once in
     * [onCreate] and kept for the process lifetime — cheap (one callback
     * registration) and the initial scan fills the address before the server
     * ever starts.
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
     * The device's TLS identity (issue #45): the AndroidKeyStore key is
     * created by the keystore itself; only the public certificate lives in
     * filesDir, so it can be read back (`run-as`, smoke test) and survives
     * restarts. The host name is read lazily on every server start — an ID
     * reset changes it and forces a fresh pair (expected: the browser's
     * certificate exception then stops applying).
     */
    private val tlsIdentity: TlsIdentity by lazy {
        TlsIdentity(File(filesDir, TLS_CERTIFICATE_FILE)) { appIdManager.hostName }
    }

    /**
     * The process-wide server state machine (issue #28 §2). `App` does not
     * touch it beyond handing it to callers: `ServerService` calls
     * [ServerLifecycle.start]/[stop] and observes [ServerLifecycle.status].
     * The address source is the mDNS model (issue #14) — `GET /status`, the
     * `Running` state and the notification all read the same `Addresses`.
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
     * Factory of the screen's ViewModel (issue #16): the single place that
     * wires the UI to the process-wide dependencies — lifecycle, file
     * repository, app id and the mDNS name-conflict flag. The ViewModel holds
     * no `Application` state itself beyond an application [Context] for
     * `FileProvider`/`ContentResolver`.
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
     * «Сбросить ID» (issue #16): the id is already regenerated in [AppIdManager]
     * when this runs, so the process has to come back under the new
     * `flitio-<id>` name — exactly what the confirmation dialog promises.
     *
     * The relaunch intent is scheduled with [AlarmManager] *before* the
     * process exits: the system delivers it into the fresh process (a direct
     * `startActivity` here could die with us), and `START_STICKY` (issue #12)
     * brings the FGS/server back in between with the new id.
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
        // Two independent relaunch paths (review of #35, item 4): the delayed
        // alarm survives this process dying; the direct startActivity below is
        // the fallback when an aggressive battery saver (EMUI) drops alarms —
        // it hands the intent to system_server *before* we exit. If both fire,
        // the second is a no-op: same task, CLEAR_TASK.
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
        // Warm the app id off the main thread: the FGS notification reads
        // serverAddress in onStartCommand, and the first-ever id generation
        // performs a synchronous SharedPreferences commit (issue #12 review, #4).
        // AppIdManager is thread-safe, so losing the race is harmless — and the
        // id is re-read from it after every conflict regeneration (issue #14),
        // so no cached copy of the name can go stale here.
        Thread({ appIdManager.hostName }, "flitio-appid-warmup")
            .apply { isDaemon = true }
            .start()
    }

    /**
     * The address shown in the FGS notification — built from the same
     * [com.flitio.network.Addresses] model as `GET /status` and the UI
     * (issue #14): the `.local` target only while mDNS advertises it, then
     * `IP:port`, and the host name as a last-resort label when no interface is
     * up (the notification is built before the server reaches `Running`, so it
     * usually shows `IP:port`). The port is the saved one (issue #49) — the
     * same the terminator will bind first; after `Running` the model carries the
     * actually bound port. The scheme is `https` (issue #45): the notification
     * must be tappable/copyable into the address the browser actually opens.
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

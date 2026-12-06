package com.dconnect

import android.app.Application
import android.util.Log
import com.dconnect.network.lanIpv4
import com.dconnect.server.ServerEngine
import com.dconnect.server.ServerLifecycle
import com.dconnect.server.StaticHandler
import com.dconnect.storage.AppIdManager
import com.dconnect.storage.FileRepository

/**
 * Composition root (issue #28 §2): creates the storage dependencies and holds a
 * *reference* to [serverLifecycle] — the single owner of start/stop, the state
 * machine and the idle-timer. All orchestration logic moved out of this class
 * (`App` used to run the lifecycle queue and the engine itself); what stays is
 * dependency wiring and the address shown in the FGS notification.
 */
class App : Application() {
    /** One instance per process, shared by [serverLifecycle] and [serverAddress]. */
    private val appIdManager: AppIdManager by lazy { AppIdManager(this) }

    /**
     * One instance per process (PR #26 review): [FileRepository] owns a
     * SharedPreferences handle and a metadata lock — recreating it on every
     * stop/start would accumulate duplicate locks over the same prefs. Stateless
     * between calls, so sharing is safe.
     */
    private val fileRepository: FileRepository by lazy { FileRepository(this, appIdManager) }

    /**
     * The process-wide server state machine (issue #28 §2). `App` does not
     * touch it beyond handing it to callers: `ServerService` calls
     * [ServerLifecycle.start]/[stop] and observes [ServerLifecycle.status].
     */
    val serverLifecycle: ServerLifecycle by lazy {
        ServerLifecycle(
            createControl = {
                ServerEngine(
                    repository = fileRepository,
                    staticContent = StaticHandler(this),
                    // One source for every consumer: the notification, `GET /status`
                    // and Running.addresses all show the same working address
                    // (LAN IPv4 with fallback to .local) — PR #29 review, blocker 1.
                    addressSupplier = { listOf(serverAddress) },
                )
            },
        )
    }

    @Volatile private var cachedHostName: String? = null

    override fun onCreate() {
        super.onCreate()
        // Warm the host name off the main thread: the FGS notification reads
        // serverAddress in onStartCommand, and the first-ever id generation
        // performs a synchronous SharedPreferences commit (issue #12 review, #4).
        // AppIdManager is thread-safe, so losing the race to onStartCommand is
        // harmless — both callers serialize on its lock.
        Thread({ cachedHostName = appIdManager.hostName }, "dconnect-address-warmup")
            .apply { isDaemon = true }
            .start()
    }

    /**
     * The address shown everywhere: in the FGS notification, in `GET /status`
     * (`addresses[]`) and in [com.dconnect.server.ServerStatus.Running]: the LAN
     * IPv4 that works today, because the mDNS name only resolves after #14
     * registers it (spec FR-1.2 — show `IP:port` until mDNS works; `0.0.0.0`
     * is a bind address and is never shown). Falls back to
     * `dconnect-<id>.local:port` when no interface is up. The IP is re-read on
     * each call (socket metadata only, no I/O); the host name comes from the
     * cache warmed in [onCreate].
     */
    val serverAddress: String
        get() =
            lanIpv4()?.let { "$it:${BuildConfig.SERVER_PORT}" }
                ?: "$hostName:${BuildConfig.SERVER_PORT}"

    private val hostName: String
        get() = cachedHostName ?: appIdManager.hostName.also { cachedHostName = it }
}

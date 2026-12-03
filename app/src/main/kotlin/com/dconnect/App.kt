package com.dconnect

import android.app.Application
import android.util.Log
import com.dconnect.server.ServerEngine
import com.dconnect.server.StaticHandler
import com.dconnect.storage.AppIdManager
import com.dconnect.storage.FileRepository
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors

class App : Application() {
    /**
     * Single thread for every server lifecycle transition (issue #12 review):
     * [startServer] and [stopServer] only enqueue here, and the main thread
     * enqueues them in lifecycle order (`onStartCommand` before `onDestroy`), so
     * FIFO execution keeps start and stop in that order. A bare `stopping` flag
     * would not close both interleavings — a stale start could clear it, and a
     * stale stop could kill the *next* session's server — while the queue makes
     * both impossible by construction. The thread is created on first use and is
     * a daemon, so it never keeps a test JVM alive.
     */
    private val lifecycle =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "dconnect-lifecycle").apply { isDaemon = true }
        }

    /** One instance per process, shared by [startServer] and [serverAddress]. */
    private val appIdManager: AppIdManager by lazy { AppIdManager(this) }

    /**
     * One instance per process (PR #26 review): [FileRepository] owns a
     * SharedPreferences handle and a `metadataLock` — recreating it on every
     * stop/start would accumulate duplicate locks over the same prefs once #13
     * cycles the server on the idle-timer. Stateless between calls, so sharing
     * is safe.
     */
    private val fileRepository: FileRepository by lazy { FileRepository(this, appIdManager) }

    @Volatile private var engine: ServerEngine? = null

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
     * Address for the FGS notification: the LAN IPv4 that works today, because
     * the mDNS name only resolves after #14 registers it (spec FR-1.2 — show
     * `IP:port` until mDNS works; `0.0.0.0` is a bind address and is never
     * shown). Falls back to `dconnect-<id>.local:port` when no interface is up.
     * The IP is re-read on each call (socket metadata only, no I/O); the host
     * name comes from the cache warmed in [onCreate].
     */
    val serverAddress: String
        get() =
            lanIpv4()?.let { "$it:${BuildConfig.SERVER_PORT}" }
                ?: "$hostName:${BuildConfig.SERVER_PORT}"

    private val hostName: String
        get() = cachedHostName ?: appIdManager.hostName.also { cachedHostName = it }

    /**
     * Starts the HTTP server once per process — the call only enqueues on
     * [lifecycle] (NFR: the bind never runs on the main thread), and repeated
     * calls collapse into the is-running check inside the task. A failed start
     * is logged instead of crashing the app (FR-3b.7). Called by
     * `ServerService.onStartCommand` (issue #12); #13 adds the idle-timer.
     */
    fun startServer() {
        lifecycle.execute {
            try {
                startOnLifecycleThread()
            } catch (t: Throwable) {
                // Not only Exception: an Error (e.g. NoClassDefFoundError) must
                // be logged too instead of silently killing the worker (review).
                Log.e(TAG, "server start failed", t)
            }
        }
    }

    /**
     * Stops the HTTP server and releases the port — enqueued behind any pending
     * start, so a "Stop" pressed right after launch always wins the race
     * described in [startServer] (issue #12 review, blocker 1). Idempotent:
     * stopping an already-stopped engine is a no-op. Ktor's shutdown can block,
     * which is why it runs on [lifecycle] and never on the main thread (no ANR).
     * If the process is killed before the task runs, the kernel frees the port
     * anyway — see the `onDestroy` note in `ServerService`.
     */
    fun stopServer() {
        lifecycle.execute {
            try {
                engine?.stop()
            } catch (t: Throwable) {
                Log.e(TAG, "server stop failed", t)
            } finally {
                engine = null
            }
        }
    }

    /** Runs on [lifecycle] only — the single thread replaces the old lock. */
    private fun startOnLifecycleThread() {
        if (engine?.isRunning == true) return
        val candidate =
            ServerEngine(
                appIdManager = appIdManager,
                repository = fileRepository,
                staticContent = StaticHandler(this),
            )
        try {
            candidate.start()
            engine = candidate
        } catch (e: ServerEngine.ServerStartException) {
            Log.e(TAG, "server start failed: ${e.javaClass.simpleName}", e)
        } catch (e: Exception) {
            Log.e(TAG, "server start failed unexpectedly", e)
        }
    }

    /**
     * Addresses of up, non-loopback interfaces — socket metadata only, no disk
     * or network I/O. The picking itself is [pickLanAddress], extracted so it
     * can be unit-tested without faking `NetworkInterface` (PR #26 review #6).
     */
    private fun lanIpv4(): String? =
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

    companion object {
        private const val TAG = "App"
    }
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

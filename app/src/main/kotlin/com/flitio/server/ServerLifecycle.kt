package com.flitio.server

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.flitio.network.Addresses
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Single owner of the HTTP server lifecycle (issue #28 §2, spec #1):
 * start/stop orchestration, the `StateFlow<ServerStatus>` state machine and the
 * idle-timer — everything `App` and `ServerService` used to split between
 * themselves. Both now only call [start]/[stop] and observe [status].
 *
 * Threading: every transition is enqueued on the single [executor] thread
 * (issue #12 review): `ServerService.onStartCommand` and `onDestroy` enqueue in
 * lifecycle order on the main thread, and FIFO execution keeps start and stop
 * in that order — a bare `stopping` flag would not close both interleavings
 * (a stale start could kill the *next* session's server) while the queue makes
 * them impossible by construction. The thread is created on first use and is a
 * daemon, so it never keeps a test JVM alive. Bind and Ktor's blocking shutdown
 * never run on the main thread (no ANR).
 *
 * Idle-timer (spec #1: 10 min): a scheduled check compares
 * [ServerControl.lastActivityAtMillis] — refreshed by the activity interceptor
 * for every accepted request, `GET /status` included — and stops the server
 * after [idleTimeoutMillis] of silence; the state goes `Running → Stopping →
 * Idle`, and [ServerService] drops its FGS on that transition. Activity after
 * the stop simply starts the server again (the activity's open flow).
 *
 * Reopen policy (issue #13): the server must come back when the user reopens
 * the app after an idle-stop, but stay down after an explicit Stop (the
 * notification button) until a *fresh* open of the activity. That distinction
 * lives here as [explicitlyStopped] — only [stop] of a *running* server sets it
 * (the idle-timer and the service teardown that follows an idle-stop never do),
 * [start] and [onFreshOpen] clear it — plus [shouldStartOnOpen], the single
 * decision `MainActivity.onStart` makes.
 *
 * Listeners are delivered on the **main thread** (posted through [mainHandler])
 * so a Service may call `stopForeground`/`stopSelf` from them directly.
 */
class ServerLifecycle(
    private val createControl: () -> ServerControl,
    /**
     * The live address model (issue #14) — required, never optional: while the
     * server is `Running`, every change (mDNS registration, Wi-Fi/IP change)
     * re-emits `Running` with fresh [Addresses] so the UI and `GET /status`
     * read the same truth — no stale start-time snapshot, no second source of
     * addresses. Tests substitute their own flow.
     */
    private val addressSource: StateFlow<Addresses>,
    private val idleTimeoutMillis: Long = IDLE_TIMEOUT_MILLIS,
    private val idleCheckIntervalMillis: Long = IDLE_CHECK_INTERVAL_MILLIS,
) {
    companion object {
        /** Spec #1: stop the server after this long without HTTP requests. */
        const val IDLE_TIMEOUT_MILLIS = 10L * 60 * 1000

        /** How often the idle-timer looks at activity (bounds overshoot). */
        const val IDLE_CHECK_INTERVAL_MILLIS = 5_000L

        private const val TAG = "ServerLifecycle"
    }

    private val _status = MutableStateFlow<ServerStatus>(ServerStatus.Idle)

    /** Observable state (spec #1 / issue #13): `Idle / Starting / Running / Stopping / Error`. */
    val status: StateFlow<ServerStatus> = _status.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())

    private val listeners = CopyOnWriteArrayList<(ServerStatus) -> Unit>()

    private val executor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "flitio-lifecycle").apply { isDaemon = true }
        }

    /** The bound server; only touched on [executor]. */
    @Volatile
    private var control: ServerControl? = null

    /** Re-emits `Running` on address changes; cancelled with the server. */
    private val addressScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var addressesJob: Job? = null

    /**
     * True after an explicit stop (notification "Stop") of a *running* server,
     * until the next [start] or [onFreshOpen] (issue #13). An idle-timer stop
     * never sets it — that is what tells `MainActivity` apart "reopen after
     * idle" (restart) from "reopen after Stop" (stay down). Written on
     * [executor], read from the main thread — `@Volatile` makes the hand-off
     * visible.
     */
    @Volatile
    var explicitlyStopped: Boolean = false
        private set

    /** Scheduled on first successful start; only read/written on [executor]. */
    private var idleWatchScheduled = false

    /** Enqueue a start (idempotent: an already-running server is left alone). */
    fun start() {
        executor.execute {
            try {
                startOnLifecycleThread()
            } catch (t: Throwable) {
                // Not only Exception: an Error (e.g. NoClassDefFoundError) must not
                // kill the worker or leave the state stuck on Starting.
                Log.e(TAG, "server start failed", t)
                setStatus(ServerStatus.Error(ServerErrorCode.UNKNOWN))
            }
        }
    }

    /**
     * Enqueue a stop — behind any pending start, so a "Stop" pressed right after
     * launch always wins the race (issue #12 review, blocker 1). Idempotent, and
     * Ktor's blocking shutdown runs on [executor], never on the main thread.
     * If the process dies before the task runs, the kernel frees the port anyway.
     *
     * A stop of a *running* server marks [explicitlyStopped] (issue #13): the
     * user asked for it, so reopening the app must not restart it. A stop that
     * finds nothing to stop — e.g. the service teardown racing an already
     * completed idle-stop — leaves the flag alone.
     */
    fun stop() {
        executor.execute {
            try {
                stopOnLifecycleThread(explicit = true)
            } catch (t: Throwable) {
                Log.e(TAG, "server stop failed", t)
                control = null
                setStatus(ServerStatus.Idle)
            }
        }
    }

    /**
     * A fresh open of `MainActivity` (`savedInstanceState == null`) clears an
     * explicit stop (issue #13): the notification's Stop button holds the server
     * down only until the user opens the app anew. Backgrounding and returning
     * to the *same* activity instance does not call this, so an explicit stop
     * survives it — see [shouldStartOnOpen].
     */
    fun onFreshOpen() {
        explicitlyStopped = false
    }

    /**
     * Epoch millis of the last accepted HTTP request, or `null` while no
     * server runs — the idle-timer input (FR-5.2: `GET /status` counts) and
     * the `/status` payload. Safe from any thread: [control] is `@Volatile` and only
     * written on [executor]; the engine's counter is `@Volatile` too.
     */
    val lastActivityAtMillis: Long?
        get() = control?.lastActivityAtMillis

    /**
     * Epoch millis of the last *content* request (`/upload`, `/files`,
     * `/files/{id}`), or `null` while no server runs — the source of the
     * screen line «Last activity» (issue #41, variant C: a `GET /status`
     * poll does not refresh it). Same threading as [lastActivityAtMillis].
     */
    val lastContentActivityAtMillis: Long?
        get() = control?.lastContentActivityAtMillis

    /**
     * The one decision behind `MainActivity.onStart` (issue #13): start the
     * server when the activity (re)opens unless it is already running/starting
     * or was stopped explicitly. `Stopping`/`Idle`/`Error` all answer *yes* —
     * a start enqueued behind a stop wins by FIFO, and reopening after a failed
     * bind retries it (the UI keeps offering "Retry" from `Error` on top).
     */
    fun shouldStartOnOpen(): Boolean {
        if (explicitlyStopped) return false
        val current = status.value
        return current !is ServerStatus.Running && current !is ServerStatus.Starting
    }

    /**
     * Observe status transitions on the **main thread** (registered by
     * [ServerService] to drop its FGS when the server stops by itself).
     * State values are also readable via [status]; listeners here exist purely
     * for thread affinity.
     */
    fun addStatusListener(listener: (ServerStatus) -> Unit) {
        listeners.add(listener)
    }

    fun removeStatusListener(listener: (ServerStatus) -> Unit) {
        listeners.remove(listener)
    }

    /** Runs on [executor] only. */
    private fun startOnLifecycleThread() {
        if (control?.isRunning == true) return
        // Any start supersedes an explicit stop (issue #13): the fresh-open gate
        // in MainActivity already cleared it, this covers every other start path.
        explicitlyStopped = false
        setStatus(ServerStatus.Starting)
        val candidate = createControl()
        try {
            candidate.start()
            control = candidate
            setStatus(ServerStatus.Running(candidate.port, candidate.addresses))
            watchAddresses()
            scheduleIdleWatch()
        } catch (e: ServerStartException) {
            Log.e(TAG, "server start failed: ${e.javaClass.simpleName}")
            setStatus(ServerStatus.Error(e.toErrorCode()))
        } catch (t: Throwable) {
            Log.e(TAG, "server start failed", t)
            setStatus(ServerStatus.Error(ServerErrorCode.UNKNOWN))
        }
    }

    /** Runs on [executor] only. */
    private fun stopOnLifecycleThread(explicit: Boolean) {
        val current = control ?: return
        // Only a stop the user asked for marks the server as explicitly stopped
        // (issue #13); the idle-timer passes explicit = false so its stop stays
        // restartable on the next open. Set before Stopping so a concurrent
        // shouldStartOnOpen on the main thread never misses it.
        if (explicit) explicitlyStopped = true
        setStatus(ServerStatus.Stopping)
        addressesJob?.cancel()
        addressesJob = null
        try {
            current.stop(gracePeriodMillis = 0, timeoutMillis = 30_000)
        } finally {
            control = null
            setStatus(ServerStatus.Idle)
        }
    }

    /**
     * Issue #14: while the server runs, mirror every change of [addressSource]
     * into `Running.addresses` — the same value `GET /status` reads per request
     * through the engine's supplier, so the two can never disagree. An
     * identical value (the current state replayed on subscribe) is skipped;
     * [stopOnLifecycleThread] cancels the job before the state leaves `Running`,
     * so a stopped engine is never mirrored.
     */
    private fun watchAddresses() {
        addressesJob?.cancel()
        addressesJob =
            addressSource
                .onEach { addresses ->
                    val current = _status.value
                    if (current is ServerStatus.Running && current.addresses != addresses) {
                        setStatus(current.copy(addresses = addresses))
                    }
                }.launchIn(addressScope)
    }

    /**
     * The idle-timer body (runs on [executor]): stop a Running server whose last
     * accepted request is older than [idleTimeoutMillis]. A background tab
     * polling `/status` keeps `lastActivityAtMillis` fresh, so an open tab never
     * lets the server go idle (FR-5.2).
     */
    private fun checkIdle() {
        val current = control ?: return
        if (_status.value !is ServerStatus.Running) return
        val idleForMillis = System.currentTimeMillis() - current.lastActivityAtMillis
        if (idleForMillis >= idleTimeoutMillis) {
            Log.i(TAG, "idle for ${idleForMillis}ms — stopping the server (spec #1 idle-timer)")
            stopOnLifecycleThread(explicit = false)
        }
    }

    /** Armed once after the first successful start; the check itself is a no-op while Idle. */
    private fun scheduleIdleWatch() {
        if (idleWatchScheduled) return
        idleWatchScheduled = true
        executor.scheduleWithFixedDelay(
            { checkIdle() },
            idleCheckIntervalMillis,
            idleCheckIntervalMillis,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun setStatus(newStatus: ServerStatus) {
        _status.value = newStatus
        if (listeners.isEmpty()) return
        mainHandler.post { listeners.forEach { listener -> listener(newStatus) } }
    }

    private fun ServerStartException.toErrorCode(): ServerErrorCode =
        when (this) {
            is ServerStartException.PortInUse -> ServerErrorCode.PORT_IN_USE
            is ServerStartException.ServerAlreadyRunning -> ServerErrorCode.ALREADY_RUNNING
            is ServerStartException.Unknown -> ServerErrorCode.UNKNOWN
        }
}

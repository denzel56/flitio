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
 * Single owner of the server lifecycle (issue #28 §2, spec #1): start/stop orchestration, the status machine and the idle-timer (10 min,
 * `/status` counts, FR-5.2); FIFO on one [executor] thread, [explicitlyStopped] (#13) tells idle-stop from Stop; listeners on the main thread.
 */
class ServerLifecycle(
    private val createControl: () -> ServerControl,
    /**
     * The live address model (issue #14): while `Running`, every change re-emits `Running` with fresh [Addresses] so the UI and `GET /status`
     * read the same truth — no stale snapshot, no second source. Tests substitute their own flow.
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
     * True after an explicit Stop of a *running* server, until the next [start] or [onFreshOpen] (#13); an idle-timer stop never sets it.
     * Written on [executor], read from the main thread — `@Volatile` makes the hand-off visible.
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
     * Enqueue a stop behind any pending start — a "Stop" right after launch wins (issue #12 review, blocker 1); Ktor's shutdown runs on
     * [executor], never the main thread. A stop of a *running* server marks [explicitlyStopped] (#13); a no-op stop leaves the flag alone.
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
     * A fresh open of `MainActivity` (`savedInstanceState == null`) clears an explicit stop (#13): the Stop button holds the server down
     * only until the app is opened anew; returning to the same instance does not call this — see [shouldStartOnOpen].
     */
    fun onFreshOpen() {
        explicitlyStopped = false
    }

    /**
     * Epoch millis of the last accepted request, `null` while no server — the idle-timer input (FR-5.2: `/status` counts) and the
     * `/status` payload. Any thread: [control] and the engine counter are `@Volatile`.
     */
    val lastActivityAtMillis: Long?
        get() = control?.lastActivityAtMillis

    /**
     * Epoch millis of the last *content* request, `null` while no server — the «Last activity» line (issue #41 variant C: a `/status`
     * poll does not refresh it). Same threading as [lastActivityAtMillis].
     */
    val lastContentActivityAtMillis: Long?
        get() = control?.lastContentActivityAtMillis

    /**
     * The one decision behind `MainActivity.onStart` (#13): start on (re)open unless already running/starting or stopped explicitly;
     * `Stopping`/`Idle`/`Error` all answer *yes* — FIFO puts a start behind a stop, a failed bind retries on reopen.
     */
    fun shouldStartOnOpen(): Boolean {
        if (explicitlyStopped) return false
        val current = status.value
        return current !is ServerStatus.Running && current !is ServerStatus.Starting
    }

    /**
     * Observe status transitions on the **main thread** ([ServerService] drops its FGS here); [status] is the plain readable channel.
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
     * Issue #14: mirror [addressSource] changes into `Running.addresses` — the same value `GET /status` reads, so they can never
     * disagree. Identical values are skipped; the job is cancelled before the state leaves `Running`.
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
     * The idle-timer body (on [executor]): stop a Running server idle longer than [idleTimeoutMillis]; a tab polling `/status` keeps
     * `lastActivityAtMillis` fresh, so an open tab never goes idle (FR-5.2).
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

package com.flitio.server

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import com.flitio.App
import com.flitio.R

/**
 * Foreground service hosting the HTTP server (issue #12, spec FR-5.1).
 *
 * The server must survive the activity being minimized or the screen locked —
 * otherwise the browser tab on the PC loses its connection on Android 12+.
 * The service posts a persistent notification ("flitio is running" + address
 * + a "Stop" action) and holds the FGS type `dataSync`.
 *
 * Since issue #28 §2 the service is *only* FGS bookkeeping: start/stop of the
 * server itself belongs to [ServerLifecycle], which [startHttpServer]/
 * [stopHttpServer] delegate to.
 *
 * Lifecycle:
 * - `MainActivity` starts it via `startForegroundService()` (FR-1.1), and the
 *   screen's «Запустить»/«Повторить» re-request the same session (issue #60);
 * - [onStartCommand] promotes to foreground immediately (the 5 s budget starts
 *   at `startForegroundService()`, so `startForeground()` comes first), then
 *   hands the server start to [startHttpServer] — a seam that only enqueues on
 *   `ServerLifecycle`'s thread, so nothing blocks the main thread;
 * - `ACTION_STOP` (notification button) leaves the foreground state and calls
 *   `stopSelf(startId)` — a newer start request wins over an older Stop;
 * - [onDestroy] unregisters the status listener and stops the server on **every
 *   in-process destroy path** (explicit Stop, system stop, task removal). It is
 *   *not* called when the process is killed: the kernel frees the port then,
 *   and `START_STICKY` restarts the service, which restarts the server;
 * - the idle-timer (§28): `ServerLifecycle` stops the server after 10 minutes
 *   without requests and delivers `Idle` to [onServerStatus] on the main
 *   thread, which drops the FGS — the notification never claims "running"
 *   over a stopped server;
 * - `START_STICKY`: the system restarts the service after the process is
 *   killed, so an open tab reconnects to a live server;
 * - `POST_NOTIFICATIONS` (API 33+) is requested by `MainActivity` but never
 *   blocks startup: on refusal the server runs, only the notification is hidden.
 */
open class ServerService : Service() {
    /** Set once the lifecycle reports `Running`; gates the idle-stop reaction. */
    private var sawRunning = false

    private val statusListener: (ServerStatus) -> Unit = { status -> onServerStatus(status) }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel(this)
        // Main-thread delivery: onServerStatus may call stopForeground/stopSelf.
        serverLifecycle.addStatusListener(statusListener)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            // Notification "Stop" button: drop the FGS and its notification now.
            // stopSelf(startId) instead of stopSelf(): if a newer start request
            // arrived (e.g. a recreated MainActivity), that request wins and the
            // service stays alive — documented Service contract (review #3).
            // START_NOT_STICKY so an explicit stop is never undone by a restart.
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // Promote first: startForegroundService() must reach startForeground()
        // within ~5 s regardless of how long the bind takes.
        startForeground(
            NOTIFICATION_ID,
            buildServerNotification(this, (application as App).serverAddress),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        startHttpServer()
        return START_STICKY
    }

    override fun onDestroy() {
        // Unregister before stopping: the lifecycle reports Stopping/Idle while we
        // tear down, and reacting to our own stop would call stopSelf() again.
        serverLifecycle.removeStatusListener(statusListener)
        // Enqueued, not a detached thread: the lifecycle queue keeps this stop
        // behind any pending start. Ktor's shutdown can block up to its timeout,
        // which would be an ANR on the main thread. See the class KDoc for what
        // happens when the process dies instead of onDestroy running.
        stopHttpServer()
        super.onDestroy()
    }

    /**
     * Reaction to `ServerLifecycle` transitions, delivered on the main thread.
     *
     * Only one transition is the service's business: the server reaching
     * `Idle` *after* it had been `Running` — an idle-timeout stop (issue #28 §2,
     * spec #1) — must drop the FGS so the notification disappears with the
     * server. The re-read of the current value guards the posted runnable
     * against a re-start that was enqueued in the meantime: a newer
     * `startForegroundService()` must win, exactly like the `stopSelf(startId)`
     * contract above. Marked `internal` for [ServerServiceTest].
     */
    internal fun onServerStatus(status: ServerStatus) {
        when {
            status is ServerStatus.Running -> {
                sawRunning = true
                // Issue #49: the notification was built in onStartCommand, before
                // the engine bound its port — a busy saved port means the engine
                // picked and persisted another one, so the address must be
                // refreshed here or the notification would advertise a port
                // nobody listens on. Re-posting the same id updates in place;
                // App's listener (registered first) has already fed the bound
                // port into the mDNS address model this reads.
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, buildServerNotification(this, (application as App).serverAddress))
            }

            status is ServerStatus.Idle && sawRunning && serverLifecycle.status.value is ServerStatus.Idle -> {
                sawRunning = false
                stopForeground(Service.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    /** The lifecycle shared by the whole process (`App` holds the instance). */
    private val serverLifecycle: ServerLifecycle
        get() = (application as App).serverLifecycle

    /**
     * Server lifecycle seams (issue #12 review): unit tests override these to
     * observe start/stop without binding a real port. Production delegates to
     * `App.serverLifecycle`, which enqueues on its single lifecycle thread.
     */
    protected open fun startHttpServer() {
        serverLifecycle.start()
    }

    protected open fun stopHttpServer() {
        serverLifecycle.stop()
    }

    companion object {
        /** Intent action for the notification's "Stop" button. */
        const val ACTION_STOP = "com.flitio.server.action.STOP"

        fun startIntent(context: Context): Intent = Intent(context, ServerService::class.java)
    }
}

private const val CHANNEL_ID = "flitio_server"
private const val NOTIFICATION_ID = 1

/**
 * Notification channel for the FGS notification (issue #12). Idempotent —
 * safe to call on every service creation. `IMPORTANCE_LOW`: the notification is
 * persistent and must not make a sound or heads-up on every start.
 */
internal fun createNotificationChannel(context: Context) {
    val channel =
        NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
    context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
}

/**
 * The persistent FGS notification (issue #12): title from `strings.xml`
 * (RU + EN), [address] as text, and the "Stop" action wired to
 * [ServerService.ACTION_STOP]. `setOngoing(true)` keeps it from being swiped
 * away — the only way out is the Stop button or stopping the app.
 *
 * The address is passed in (`App.serverAddress`) so this builder does no I/O
 * on the main thread (review #4). The tap action is the *launcher activity*
 * resolved by the package manager — the service never names an Activity class
 * itself (issue #28 §3: no `ServerService → MainActivity` import).
 */
internal fun buildServerNotification(
    context: Context,
    address: String,
): Notification {
    val stopIntent =
        PendingIntent.getService(
            context,
            // requestCode =
            0,
            Intent(context, ServerService::class.java).setAction(ServerService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    // Null when the package has no launcher activity (never in production; also
    // keeps the builder usable in tests).
    val contentIntent =
        context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.let { launchIntent ->
                PendingIntent.getActivity(
                    context,
                    // requestCode =
                    1,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
    val icon = Icon.createWithResource(context, R.drawable.ic_stat_notification)
    return Notification
        .Builder(context, CHANNEL_ID)
        .setContentTitle(context.getString(R.string.server_started))
        .setContentText(address)
        .setSmallIcon(R.drawable.ic_stat_notification)
        // issue #48: the accent circle behind the small icon so the entry
        // reads in the shade on both system themes — palette `--accent`
        // (spec #1), kept in sync by PaletteTest.
        .setColor(context.getColor(R.color.accent))
        .setContentIntent(contentIntent)
        .addAction(Notification.Action.Builder(icon, context.getString(R.string.stop_server), stopIntent).build())
        .setOngoing(true)
        .setShowWhen(false)
        .setOnlyAlertOnce(true)
        .build()
}

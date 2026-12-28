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
 * Foreground service hosting the HTTP server (issue #12, FR-5.1): a persistent notification (address + "Stop", type `dataSync`) keeps the server alive while the activity is minimized; only FGS bookkeeping — start/stop delegates to [ServerLifecycle] (#28 §2).
 * `startForeground()` first (5 s budget), `ACTION_STOP` → `stopSelf(startId)` (newer start wins), `onDestroy` stops the server (START_STICKY covers process death), idle-timer `Running → Idle` (#28) drops the FGS.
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
            // Notification "Stop": drop the FGS now. stopSelf(startId) lets a
            // newer start request win (review #3); START_NOT_STICKY so an
            // explicit stop is never undone by a restart.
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
     * Reaction to `ServerLifecycle` transitions, on the main thread. Only the `Idle` *after* `Running` case (idle-timeout, #28 §2)
     * drops the FGS; the re-read guards against an enqueued re-start (newer start must win). `internal` for [ServerServiceTest].
     */
    internal fun onServerStatus(status: ServerStatus) {
        when {
            status is ServerStatus.Running -> {
                sawRunning = true
                // Issue #49: the notification was built before the engine bound
                // its port — a busy saved port means another one was picked and
                // persisted, so re-post with the refreshed address (App's listener
                // already fed the bound port into the mDNS model this reads).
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
     * Server lifecycle seams (issue #12 review): tests override these to observe start/stop without binding a port; production
     * enqueues on the single lifecycle thread.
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
 * Notification channel for the FGS notification (issue #12). Idempotent;
 * `IMPORTANCE_LOW` — persistent, no sound or heads-up on every start.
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
 * The persistent FGS notification (issue #12): title from `strings.xml`, [address] as text, "Stop" action → [ServerService.ACTION_STOP], `setOngoing`. [address] is passed in so this builder does no I/O
 * on the main thread (review #4); the tap action is the launcher activity resolved by the package manager — no ServerService → MainActivity import (#28 §3).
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

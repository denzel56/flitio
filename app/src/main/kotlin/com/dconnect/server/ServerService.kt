package com.dconnect.server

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
import com.dconnect.App
import com.dconnect.BuildConfig
import com.dconnect.MainActivity
import com.dconnect.R
import com.dconnect.storage.AppIdManager

/**
 * Foreground service hosting the HTTP server (issue #12, spec FR-5.1).
 *
 * The server must survive the activity being minimized or the screen locked —
 * otherwise the browser tab on the PC loses its connection on Android 12+.
 * The service posts a persistent notification ("dconnect is running" + address
 * + a "Stop" action) and holds the FGS type `dataSync`.
 *
 * Lifecycle:
 * - `MainActivity` starts it via `startForegroundService()` (FR-1.1);
 * - [onStartCommand] promotes to foreground immediately (the 5 s budget starts
 *   at `startForegroundService()`, so `startForeground()` comes first, the
 *   blocking server bind runs on its own thread afterwards);
 * - `ACTION_STOP` (notification button) leaves the foreground state and stops
 *   the service — [onDestroy] stops the server;
 * - `START_STICKY`: the system restarts the service after the process is killed,
 *   so an open tab reconnects to a live server;
 * - `POST_NOTIFICATIONS` (API 33+) is requested by [MainActivity] but never
 *   blocks startup: on refusal the server runs, only the notification is hidden.
 *
 * Idle-timer and the `ServerLifecycle` state machine are #13.
 */
class ServerService : Service() {
    override fun onCreate() {
        super.onCreate()
        createNotificationChannel(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (intent?.action == ACTION_STOP) {
            // Notification "Stop" button: drop the FGS and its notification now;
            // onDestroy() stops the server. START_NOT_STICKY so an explicit stop
            // is never undone by a system restart.
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        // Promote first: startForegroundService() must reach startForeground()
        // within ~5 s regardless of how long the bind takes.
        startForeground(
            NOTIFICATION_ID,
            buildServerNotification(this),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        // The bind is blocking (NFR: never on the main thread). App.startServer()
        // is idempotent, so repeated start commands just log and return.
        Thread({ (application as App).startServer() }, "dconnect-server-start").start()
        return START_STICKY
    }

    override fun onDestroy() {
        // Ktor stop() can block up to its shutdown timeout — running it on the
        // main thread would be an ANR, so the stop gets its own thread. The
        // engine reference is cleared under App's lock, so no server thread
        // outlives the service once stopServer() returns.
        Thread({ (application as App).stopServer() }, "dconnect-server-stop").start()
        super.onDestroy()
    }

    companion object {
        /** Intent action for the notification's "Stop" button. */
        const val ACTION_STOP = "com.dconnect.server.action.STOP"

        fun startIntent(context: Context): Intent = Intent(context, ServerService::class.java)
    }
}

private const val CHANNEL_ID = "dconnect_server"
private const val NOTIFICATION_ID = 1

/**
 * Notification channel for the FGS notification (issue #12). Idempotent —
 * safe to call on every service creation. `IMPORTANCE_LOW`: the notification
 * is persistent and must not make a sound or heads-up on every start.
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
 * (RU + EN), the address as text, and the "Stop" action wired to
 * [ServerService.ACTION_STOP]. `setOngoing(true)` keeps it from being swiped
 * away — the only way out is the Stop button or stopping the app.
 */
internal fun buildServerNotification(context: Context): Notification {
    val stopIntent =
        PendingIntent.getService(
            context,
            // requestCode =
            0,
            Intent(context, ServerService::class.java).setAction(ServerService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    val contentIntent =
        PendingIntent.getActivity(
            context,
            // requestCode =
            1,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    // Same source as ServerEngine.addresses (FR-1.2): the mDNS host name plus
    // the port; #14 replaces it with the real Addresses model.
    val address = "${AppIdManager(context).hostName}:${BuildConfig.SERVER_PORT}"
    val icon = Icon.createWithResource(context, R.drawable.ic_stat_notification)
    return Notification
        .Builder(context, CHANNEL_ID)
        .setContentTitle(context.getString(R.string.server_started))
        .setContentText(address)
        .setSmallIcon(R.drawable.ic_stat_notification)
        .setContentIntent(contentIntent)
        .addAction(Notification.Action.Builder(icon, context.getString(R.string.stop_server), stopIntent).build())
        .setOngoing(true)
        .setShowWhen(false)
        .setOnlyAlertOnce(true)
        .build()
}

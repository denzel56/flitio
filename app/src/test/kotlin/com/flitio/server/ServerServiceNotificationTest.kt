package com.flitio.server

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import com.flitio.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Issue #12: the FGS notification must carry the localized "flitio is
 * running" title, the address passed in by the caller, and a working Stop
 * action; the channel must be registered with `IMPORTANCE_LOW`.
 */
@RunWith(RobolectricTestRunner::class)
class ServerServiceNotificationTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        createNotificationChannel(context)
    }

    @Test
    fun `channel is registered with low importance`() {
        val channel =
            context
                .getSystemService(NotificationManager::class.java)
                .getNotificationChannel("flitio_server")
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        assertEquals(
            context.getString(R.string.notification_channel_name),
            channel.name,
        )
    }

    @Test
    fun `notification shows title, address and stop action`() {
        val address = "192.168.1.42:17321"
        val notification = buildServerNotification(context, address)

        assertEquals(
            context.getString(R.string.server_started),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE),
        )
        assertEquals(
            address,
            notification.extras.getCharSequence(Notification.EXTRA_TEXT),
        )

        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)

        val action = notification.actions.single()
        assertEquals(context.getString(R.string.stop_server), action.title)
        val sentIntent = shadowOf(action.actionIntent).savedIntent
        assertEquals(ServerService.ACTION_STOP, sentIntent.action)
        assertEquals(
            ServerService::class.java.name,
            sentIntent.component!!.className,
        )
    }

    /** Issue #48: the accent behind the small icon — legible on both themes. */
    @Test
    fun `notification carries the palette accent color`() {
        val notification = buildServerNotification(context, "192.168.1.42:17321")

        assertEquals(
            ContextCompat.getColor(context, R.color.accent),
            notification.color,
        )
    }
}

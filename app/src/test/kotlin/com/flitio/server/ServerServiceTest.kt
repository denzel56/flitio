package com.dconnect.server

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import com.dconnect.network.Addresses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers

/**
 * Issue #12 service behavior (PR #26 review): START_STICKY / START_NOT_STICKY,
 * promotion to foreground before the server starts, `stopSelf(startId)` on the
 * notification's Stop button, and `onDestroy` → server stop.
 *
 * The [ServerService.startHttpServer]/[ServerService.stopHttpServer] seams are
 * overridden so no real port is bound — the tests observe the calls instead.
 */
@RunWith(RobolectricTestRunner::class)
class ServerServiceTest {
    /** Records lifecycle calls instead of touching App's real server. */
    private class RecordingService : ServerService() {
        var startCalls = 0
        var stopCalls = 0
        var foregroundAtStart = false

        override fun startHttpServer() {
            // Capture whether startForeground() already ran when the start is
            // handed off — the 5 s FGS budget depends on that order (review #5).
            foregroundAtStart = shadowOf(this).lastForegroundNotification != null
            startCalls++
        }

        override fun stopHttpServer() {
            stopCalls++
        }
    }

    private fun service() =
        Robolectric
            .buildService(RecordingService::class.java)
            .create()
            .get()

    @Test
    fun `plain start returns START_STICKY, is foreground and starts the server after startForeground`() {
        val service = service()

        val result = service.onStartCommand(Intent(), 0, 1)

        assertEquals(Service.START_STICKY, result)
        val shadow = shadowOf(service)
        assertNotNull(shadow.lastForegroundNotification)
        // ShadowService's getter is protected — read it reflectively.
        val foregroundType =
            ReflectionHelpers.callInstanceMethod<Int>(
                shadow,
                "getForegroundServiceType",
            )
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, foregroundType)
        assertEquals(1, service.startCalls)
        assertTrue(
            "startForeground() must run before the server start",
            service.foregroundAtStart,
        )
    }

    @Test
    fun `stop action returns START_NOT_STICKY, stops self with its startId and never starts`() {
        val service = service()

        val result =
            service.onStartCommand(
                Intent().setAction(ServerService.ACTION_STOP),
                0,
                7,
            )

        assertEquals(Service.START_NOT_STICKY, result)
        val shadow = shadowOf(service)
        assertTrue("stopSelf() must be called", shadow.isStoppedBySelf)
        assertEquals(
            "stopSelf(startId) must receive the current startId",
            7,
            shadow.stopSelfId,
        )
        assertEquals("server must not be started by a stop", 0, service.startCalls)
        assertTrue("foreground must be dropped", shadow.isForegroundStopped)
    }

    @Test
    fun `onDestroy stops the server`() {
        val service = service()

        service.onDestroy()

        assertEquals(1, service.stopCalls)
    }

    @Test
    fun `idle stop after Running drops the foreground and stops self`() {
        val service = service()

        service.onServerStatus(
            ServerStatus.Running(
                port = 17321,
                addresses = Addresses(localName = "dconnect-test.local", ipv4 = "192.168.1.10", port = 17321),
            ),
        )
        service.onServerStatus(ServerStatus.Idle)

        val shadow = shadowOf(service)
        assertTrue("stopSelf() must be called on the idle stop", shadow.isStoppedBySelf)
        assertTrue("foreground must be dropped with the stopped server", shadow.isForegroundStopped)
    }

    @Test
    fun `Idle the service never saw Running for does not stop it`() {
        val service = service()

        // Idle is also the initial state: a service that never observed a running
        // server (e.g. a start that failed) must not react to it.
        service.onServerStatus(ServerStatus.Idle)

        assertFalse("stopSelf() must not be called", shadowOf(service).isStoppedBySelf)
    }
}

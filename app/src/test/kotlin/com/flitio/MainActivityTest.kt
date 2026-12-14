package com.flitio

import android.Manifest
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.flitio.server.ServerService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Issue #13 (FR-1.1): opening `MainActivity` starts the server without a
 * button, and reopening it after an *idle*-stop starts it again.
 *
 * Robolectric only records the `startForegroundService` intent — the service
 * never runs, so no port is bound and `App.serverLifecycle` stays `Idle`
 * (exactly the state an idle-stop leaves behind: restartable, not explicitly
 * stopped). Because `Running` is unreachable here, the "no duplicate start
 * while the server runs" gate lives in `ServerLifecycleTest`
 * (`starting is not requested while the server is running`).
 */
@RunWith(RobolectricTestRunner::class)
class MainActivityTest {
    private val app: App
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `fresh open requests the server start`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start()

        val intent = shadowOf(app).nextStartedService
        assertNotNull("a fresh open must request the server start", intent)
        assertEquals(ServerService::class.java.name, intent.component?.className)

        controller.stop().destroy()
    }

    @Test
    fun `reopen after an idle stop requests the start again`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start()
        // Drain the first request; the lifecycle stays Idle + not explicitly
        // stopped, i.e. the post-idle-stop state (issue #13).
        shadowOf(app).clearStartedServices()

        // The user returns to the same activity instance: onStop → onStart.
        controller.stop().start()

        val intent = shadowOf(app).nextStartedService
        assertNotNull("reopening after an idle-stop must restart the server", intent)
        assertEquals(ServerService::class.java.name, intent.component?.className)

        controller.stop().destroy()
    }

    @Test
    fun `fresh open requests ACCESS_LOCAL_NETWORK on Android 17`() {
        // Issue #32: targetSdk 37 + API 37+ — the runtime request must be
        // launched together with POST_NOTIFICATIONS; below API 37 the gate
        // (SDK_INT >= CINNAMON_BUN) skips it, which is covered by the same
        // code path as the POST_NOTIFICATIONS gate (issue #28 §1).
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start()

        val request = shadowOf(controller.get()).lastRequestedPermission
        assertNotNull("a permission request must have been issued", request)
        assertTrue(
            "ACCESS_LOCAL_NETWORK must be requested at runtime (issue #32)",
            request!!.requestedPermissions.contains(Manifest.permission.ACCESS_LOCAL_NETWORK),
        )

        controller.stop().destroy()
    }

    @Test
    fun `recreation with saved state still requests the start from onStart`() {
        // Rotation/recreation passes a non-null Bundle to onCreate — the old
        // code gated the start on savedInstanceState == null there. The start
        // now lives in onStart, which fires after every onCreate, so an Idle
        // server (e.g. after an idle-stop that raced the recreation) is still
        // requested. The fresh-open gate itself is covered by
        // ServerLifecycleTest (explicit stop survives recreation).
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start()
        shadowOf(app).clearStartedServices()
        controller.stop().destroy()

        val recreated =
            Robolectric
                .buildActivity(MainActivity::class.java)
                .create(Bundle())
                .start()

        val intent = shadowOf(app).nextStartedService
        assertNotNull("onStart must request the start after recreation too", intent)
        assertEquals(ServerService::class.java.name, intent.component?.className)

        recreated.stop().destroy()
    }
}

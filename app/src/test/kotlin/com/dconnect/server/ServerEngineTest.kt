package com.dconnect.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dconnect.storage.AppIdManager
import com.dconnect.storage.FakeFileStorage
import com.dconnect.storage.FileRepository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * `ServerEngine.addresses` contract (PR #23 review): `GET /status` must never
 * advertise the bind address `0.0.0.0` (not connectable) — only the mDNS name,
 * which stays a stub until #14.
 */
@RunWith(RobolectricTestRunner::class)
class ServerEngineTest {
    private lateinit var context: Context
    private lateinit var appIdManager: AppIdManager
    private lateinit var engine: ServerEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        appIdManager = AppIdManager(context)
        engine =
            ServerEngine(
                repository = FileRepository(context, appIdManager, FakeFileStorage()),
                staticContent = StaticHandler(context),
                addressSupplier = { listOf(appIdManager.hostName) },
            )
    }

    @After
    fun tearDown() {
        appIdManager.resetId()
    }

    @Test
    fun `addresses advertise the mDNS name only, never 0_0_0_0`() {
        assertEquals(listOf(appIdManager.hostName), engine.addresses)
        assertTrue(engine.addresses.first().startsWith("dconnect-"))
        assertTrue(engine.addresses.first().endsWith(".local"))
        assertFalse(engine.addresses.any { it.contains("0.0.0.0") })
    }
}

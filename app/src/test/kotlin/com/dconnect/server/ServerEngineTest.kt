package com.dconnect.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dconnect.network.Addresses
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
 * `ServerEngine.addresses` contract (PR #23 review, issue #14): `GET /status`
 * must never advertise the bind address `0.0.0.0` (not connectable) — only the
 * real LAN IP and the `.local` name while mDNS actually advertises it.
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
                addressSupplier = { Addresses(localName = appIdManager.hostName, ipv4 = "192.168.1.10", port = 17321) },
            )
    }

    @After
    fun tearDown() {
        appIdManager.resetId()
    }

    @Test
    fun `addresses carry the model, never 0_0_0_0`() {
        val addresses = engine.addresses

        assertEquals(appIdManager.hostName, addresses.localName)
        assertEquals("192.168.1.10", addresses.ipv4)
        assertEquals(17321, addresses.port)
        assertTrue(addresses.mdnsRegistered)
        assertFalse(addresses.toString().contains("0.0.0.0"))
        assertEquals(
            listOf("${appIdManager.hostName}:17321", "192.168.1.10:17321"),
            addresses.advertised(),
        )
    }

    @Test
    fun `port reports the bound port (configured while stopped)`() {
        // Not running → the configured port; after start() the engine resolves
        // the connector's port (issue #14) — that path needs a real bind and is
        // covered by the smoke test on a device.
        assertEquals(17321, engine.port)
        assertFalse(engine.isRunning)
    }
}

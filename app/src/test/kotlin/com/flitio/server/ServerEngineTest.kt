package com.flitio.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.flitio.network.Addresses
import com.flitio.storage.AppIdManager
import com.flitio.storage.FakeFileStorage
import com.flitio.storage.FileRepository
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import java.io.File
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
 *
 * Also the two activity counters of issue #41 (variant C): `/status` polling
 * and the static page must refresh the idle-timer counter only, never the
 * «Last activity» one.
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
                portStore = appIdManager,
                // Never started in these tests (the bind path is the smoke
                // test's, on a device), so the certificate file is never
                // touched — a temp path only satisfies the constructor.
                tlsIdentity =
                    TlsIdentity(File(System.getProperty("java.io.tmpdir"), "flitio-test-cert.pem")) {
                        appIdManager.hostName
                    },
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
            listOf("https://${appIdManager.hostName}:17321", "https://192.168.1.10:17321"),
            addresses.advertised(),
        )
    }

    @Test
    fun `port reports the bound port (saved while stopped)`() {
        // Not running → the saved port (issue #49); after start() the engine
        // resolves the connector's port (issue #14) — that path needs a real
        // bind and is covered by the smoke test on a device.
        assertEquals(appIdManager.serverPort, engine.port)
        assertFalse(engine.isRunning)
    }

    @Test
    fun `port candidates start with the saved port, carry range randoms and end with the fallback`() {
        val candidates = engine.portCandidates()

        assertEquals("saved port first", appIdManager.serverPort, candidates.first())
        assertEquals(
            "saved + 10 randoms + fallback (issue #49)",
            1 + 10 + 1,
            candidates.size,
        )
        assertEquals("distinct candidates only", candidates.distinct().size, candidates.size)
        assertEquals("17321 fallback is last and never persisted", 17321, candidates.last())
        for (candidate in candidates.dropLast(1)) {
            assertTrue(
                "range candidate out of bounds: $candidate",
                candidate in AppIdManager.PORT_MIN..AppIdManager.PORT_MAX,
            )
        }
    }

    @Test
    fun `only transfer endpoints count as content activity`() {
        // Issue #41 (variant C): a tab polling GET /status or loading the
        // static page must refresh the idle-timer counter only — otherwise
        // the «Last activity» line sits at 0–1 s the whole time it is open.
        var anyRequests = 0
        var contentRequests = 0

        testApplication {
            application {
                installNoStore()
                installRequestGuard()
                installActivityCounters(
                    onAnyRequest = { anyRequests++ },
                    onContentRequest = { contentRequests++ },
                )
            }

            suspend fun get(path: String) =
                client.get(path) { header(HttpHeaders.Host, "localhost:17321") }

            get("/status")
            assertEquals("every accepted request counts for the idle-timer", 1, anyRequests)
            assertEquals("GET /status is not content activity", 0, contentRequests)

            get("/")
            assertEquals("the static page counts for the idle-timer too", 2, anyRequests)
            assertEquals("the static page is not content activity", 0, contentRequests)

            get("/files")
            get("/files/deadbeef12")
            client.post("/upload") { header(HttpHeaders.Host, "localhost:17321") }
            assertEquals(5, anyRequests)
            assertEquals("transfer endpoints are content activity", 3, contentRequests)
        }
    }
}

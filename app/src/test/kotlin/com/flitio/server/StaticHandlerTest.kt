package com.flitio.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Contract tests for the static routes of issue #11: `GET /` serves
 * `assets/index.html`, the `/assets/...` subtree serves static files, traversal
 * and missing files answer `404 not_found`, every answer carries
 * `Cache-Control: no-store`.
 */
@RunWith(RobolectricTestRunner::class)
class StaticHandlerTest {
    private lateinit var context: Context
    private lateinit var assets: StaticHandler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        assets = StaticHandler(context)
    }

    @After
    fun tearDown() = Unit

    private fun startServer(block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                installNoStore()
                installRequestGuard()
                routing { staticHandler(assets) }
            }
            block()
        }

    private suspend fun HttpClient.getOk(path: String): HttpResponse = get(path) { header(HttpHeaders.Host, "localhost:17321") }

    private suspend fun HttpClient.headOk(path: String): HttpResponse = head(path) { header(HttpHeaders.Host, "localhost:17321") }

    @Test
    fun `GET serves index html from assets`() =
        startServer {
            val response = client.getOk("/")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/html"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val body = response.bodyAsText()
            // Issue #58: the brand shown to a human is capitalised —
            // `<title>Flitio</title>` (was `flitio` before the redesign).
            assertTrue(body.contains("<title>Flitio</title>"))
        }

    @Test
    fun `GET assets subtree serves a file`() =
        startServer {
            val response = client.getOk("/assets/index.html")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/html"))
            assertTrue(response.bodyAsText().contains("<title>Flitio</title>"))
        }

    @Test
    fun `GET missing asset returns 404 not_found`() =
        startServer {
            val response = client.getOk("/assets/no-such.js")
            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals("not_found", JSONObject(response.bodyAsText()).getString("error"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        }

    @Test
    fun `asset paths with traversal segments are rejected`() {
        assertNull(assets.asset(""))
        assertNull(assets.asset("../index.html"))
        assertNull(assets.asset("a/../../b"))
        assertNull(assets.asset("sub/./x"))
        assertNull(assets.asset("sub//x"))
        // double-encoded %2e%2e stays literal after one decode → opens nothing → null
        assertNull(assets.asset("%2e%2e/index.html"))
        // the real file is still reachable
        assertNotNull(assets.asset("index.html"))
    }

    @Test
    fun `GET root-relative page files are served from assets`() =
        startServer {
            val stylesheet = client.getOk("/styles.css")
            assertEquals(HttpStatusCode.OK, stylesheet.status)
            assertTrue(stylesheet.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/css"))
            assertTrue(stylesheet.bodyAsText().contains("--bg"))

            val module = client.getOk("/js/app.js")
            assertEquals(HttpStatusCode.OK, module.status)
            assertTrue(module.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/javascript"))
            assertTrue(module.bodyAsText().contains("initialize"))
        }

    @Test
    fun `GET unknown root path returns 404 not_found`() =
        startServer {
            val response = client.getOk("/no-such-file.css")
            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals("not_found", JSONObject(response.bodyAsText()).getString("error"))
        }

    @Test
    fun `root tailcard does not shadow literal API routes`() =
        testApplication {
            application {
                installNoStore()
                installRequestGuard()
                routing {
                    staticHandler(assets)
                    get("/status") { call.respondText("status-route") }
                    get("/files/{id}") { call.respondText("file-route") }
                }
            }
            // Ktor quality: constant 1.0 > tailcard 0.1 — API routes win.
            val statusResponse = client.getOk("/status")
            assertEquals(HttpStatusCode.OK, statusResponse.status)
            assertEquals("status-route", statusResponse.bodyAsText())

            val fileResponse = client.getOk("/files/abcdef1234")
            assertEquals(HttpStatusCode.OK, fileResponse.status)
            assertEquals("file-route", fileResponse.bodyAsText())
        }

    @Test
    fun `static routes are behind the request guard`() =
        startServer {
            val response = client.get("/") { header(HttpHeaders.Host, "evil.com") }
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals("forbidden_host", JSONObject(response.bodyAsText()).getString("error"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        }

    // ------------------------------------------------------------------ HEAD

    @Test
    fun `HEAD serves index headers without a body`() =
        startServer {
            val response = client.headOk("/")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/html"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            // RFC 9110: HEAD mirrors GET headers (incl. the real Content-Length)
            // with no body — the engine sends the original length, not zero.
            assertTrue((response.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0L) > 0L)
            assertEquals("", response.bodyAsText())
        }

    @Test
    fun `HEAD root-relative page file carries its content type and no body`() =
        startServer {
            val response = client.headOk("/styles.css")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/css"))
            assertEquals("", response.bodyAsText())
        }

    @Test
    fun `HEAD assets subtree carries headers without a body`() =
        startServer {
            val response = client.headOk("/assets/index.html")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/html"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            assertEquals("", response.bodyAsText())
        }

    @Test
    fun `HEAD unknown path returns 404 without a body`() =
        startServer {
            val response = client.headOk("/no-such-file.css")
            assertEquals(HttpStatusCode.NotFound, response.status)
            // The not_found JSON must not leak into a HEAD answer either.
            assertEquals("", response.bodyAsText())
        }
}

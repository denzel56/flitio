package com.dconnect.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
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

    @Test
    fun `GET serves index html from assets`() =
        startServer {
            val response = client.getOk("/")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/html"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val body = response.bodyAsText()
            assertTrue(body.contains("<title>dconnect</title>"))
        }

    @Test
    fun `GET assets subtree serves a file`() =
        startServer {
            val response = client.getOk("/assets/index.html")
            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("text/html"))
            assertTrue(response.bodyAsText().contains("<title>dconnect</title>"))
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
    fun `static routes are behind the request guard`() =
        startServer {
            val response = client.get("/") { header(HttpHeaders.Host, "evil.com") }
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals("forbidden_host", JSONObject(response.bodyAsText()).getString("error"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        }
}

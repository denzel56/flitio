package com.flitio.server

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.flitio.network.Addresses
import com.flitio.storage.AppIdManager
import com.flitio.storage.FakeFileStorage
import com.flitio.storage.FileRepository
import com.flitio.storage.FileStore
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream

/**
 * Contract tests for issue #11 endpoints: `GET /files` (empty and populated),
 * `GET/HEAD /files/{id}` headers and body, `DELETE` hide semantics, id regex,
 * `403 forbidden_host` and `Cache-Control: no-store` on every answer.
 *
 * The test client sends no `Host` header by default and [installRequestGuard]
 * rejects a missing one, so plain requests go through the *Ok helpers that pin
 * `Host: localhost`; the Host/Origin-specific tests override it explicitly.
 */
@RunWith(RobolectricTestRunner::class)
class FilesHandlerTest {
    private lateinit var context: Context
    private lateinit var storage: FakeFileStorage
    private lateinit var repository: FileRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        storage = FakeFileStorage()
        repository = FileRepository(context, AppIdManager(context), storage)
        clearFileMetadata()
    }

    @After
    fun tearDown() {
        clearFileMetadata()
        AppIdManager(context).resetId()
    }

    private fun clearFileMetadata() {
        context
            .getSharedPreferences("file_metadata", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    /** Stage an outgoing copy through the repository (spec #4 → `outgoing[]`). */
    private fun stageOutgoing(
        name: String,
        content: String,
    ): String {
        val source = Uri.parse("content://media/external/file/77")
        storage.registerInput(source) { ByteArrayInputStream(content.toByteArray()) }
        val staged = repository.stageOutgoing(source, name)
        return repository.getVisibleFiles().single { it.cachePath == staged.absolutePath }.id
    }

    private fun save(
        name: String,
        content: String,
        dir: String = "",
    ): String {
        val bytes = content.toByteArray()
        return repository.saveFile(
            fileName = name,
            contentLength = bytes.size.toLong(),
            inputStream = { ByteArrayInputStream(bytes) },
            dir = dir,
        )
    }

    /** Boots the in-process server with the full #11 plugin/route set. */
    private fun startServer(block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                installNoStore()
                installRequestGuard()
                routing {
                    filesHandler(repository)
                    statusHandler(
                        repository = repository,
                        status =
                            object : StatusProvider {
                                override val port = 17321
                                override val addresses =
                                    Addresses(localName = "flitio-test.local", ipv4 = "192.168.1.42", port = 17321)
                                override val serverStartedAtMillis = 1_000L
                                override val lastActivityAtMillis = 2_000L
                            },
                    )
                }
            }
            block()
        }

    // Requests with an explicit allowed Host (see class KDoc).
    private suspend fun HttpClient.getOk(path: String): HttpResponse = get(path) { header(HttpHeaders.Host, "localhost:17321") }

    private suspend fun HttpClient.headOk(path: String): HttpResponse = head(path) { header(HttpHeaders.Host, "localhost:17321") }

    private suspend fun HttpClient.deleteOk(path: String): HttpResponse = delete(path) { header(HttpHeaders.Host, "localhost:17321") }

    // ------------------------------------------------------------------- lists

    @Test
    fun `GET files with empty list returns 200 with empty arrays`() =
        startServer {
            val response = client.getOk("/files")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])

            val json = JSONObject(response.bodyAsText())
            assertEquals(0, json.getJSONArray("incoming").length())
            assertEquals(0, json.getJSONArray("outgoing").length())
        }

    @Test
    fun `GET files lists saved file with all spec fields`() =
        startServer {
            val id = save("отчёт.pdf", "hello")

            val response = client.getOk("/files")
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val json = JSONObject(response.bodyAsText())
            val incoming = json.getJSONArray("incoming")
            assertEquals(1, incoming.length())

            val item = incoming.getJSONObject(0)
            assertEquals(id, item.getString("id"))
            assertEquals("отчёт.pdf", item.getString("name"))
            assertEquals("", item.getString("dir"))
            assertEquals(5L, item.getLong("size"))
            assertEquals("application/pdf", item.getString("mime"))
            assertTrue(item.getLong("createdAt") > 0L)
            assertEquals("/files/$id", item.getString("url"))
            assertEquals("incoming", item.getString("direction"))
            assertEquals(0, json.getJSONArray("outgoing").length())
        }

    @Test
    fun `GET files reports the folder of a file uploaded into a subfolder`() =
        startServer {
            val id = save("01.mp3", "audio", dir = "Аудиокниги/Книга 1")

            val response = client.getOk("/files")
            val json = JSONObject(response.bodyAsText())
            val item = json.getJSONArray("incoming").getJSONObject(0)
            assertEquals(id, item.getString("id"))
            assertEquals("01.mp3", item.getString("name"))
            assertEquals("Аудиокниги/Книга 1", item.getString("dir"))
        }

    // --------------------------------------------------------------- outgoing

    @Test
    fun `GET files lists staged outgoing files`() =
        startServer {
            val id = stageOutgoing("report.pdf", "outgoing-bytes")

            val response = client.getOk("/files")
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val json = JSONObject(response.bodyAsText())
            assertEquals(0, json.getJSONArray("incoming").length())

            val outgoing = json.getJSONArray("outgoing")
            assertEquals(1, outgoing.length())
            val item = outgoing.getJSONObject(0)
            assertEquals(id, item.getString("id"))
            assertEquals("report.pdf", item.getString("name"))
            assertEquals(14L, item.getLong("size"))
            assertEquals("application/pdf", item.getString("mime"))
            assertTrue(item.getLong("createdAt") > 0L)
            assertEquals("/files/$id", item.getString("url"))
            assertEquals("outgoing", item.getString("direction"))
        }

    @Test
    fun `GET files by id serves the outgoing cache copy`() =
        startServer {
            val id = stageOutgoing("out.txt", "cached-bytes")

            val response = client.getOk("/files/$id")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            assertEquals("12", response.headers[HttpHeaders.ContentLength])
            assertEquals("none", response.headers[HttpHeaders.AcceptRanges])
            assertEquals("text/plain", response.headers[HttpHeaders.ContentType]?.substringBefore(';'))
            assertEquals("cached-bytes", response.bodyAsText())
        }

    // ---------------------------------------------------------------- download

    @Test
    fun `GET files by id streams bytes with mandatory headers`() =
        startServer {
            val id = save("data.txt", "payload-123")

            val response = client.getOk("/files/$id")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            assertEquals("11", response.headers[HttpHeaders.ContentLength])
            assertEquals("none", response.headers[HttpHeaders.AcceptRanges])
            assertEquals("text/plain", response.headers[HttpHeaders.ContentType]?.substringBefore(';'))
            val disposition = response.headers[HttpHeaders.ContentDisposition]
            assertNotNull(disposition)
            assertTrue(disposition!!.startsWith("attachment;"))
            assertTrue(disposition.contains("filename=\"data.txt\""))
            assertTrue(disposition.contains("filename*=UTF-8''data.txt"))
            assertEquals("payload-123", response.bodyAsText())
        }

    @Test
    fun `Content-Disposition percent-encodes cyrillic and emoji`() {
        val header = contentDisposition("отчёт 😀.txt")
        assertTrue(header.startsWith("attachment; filename=\""))
        // ASCII fallback replaces every non-ASCII char with underscore, keeps ASCII:
        // «отчёт» = 5 chars → "_____", space kept, emoji = 2 surrogate chars → "__"
        assertTrue(header.contains("filename=\"_____ __.txt\""))
        // RFC 5987 value carries the exact UTF-8 bytes
        assertTrue(header.contains("filename*=UTF-8''"))
        assertTrue(header.contains("%D0%BE%D1%82%D1%87%D1%91%D1%82")) // отчёт
        assertTrue(header.contains("%F0%9F%98%80")) // 😀
        assertFalse(header.contains("😀"))
    }

    @Test
    fun `GET files by id with invalid id returns 404 not_found`() =
        startServer {
            for (bad in listOf("ABC", "xyz123", "no-dashes-allowed", "a".repeat(33), "12345678-1234-1234-1234-123456789012")) {
                val response = client.getOk("/files/$bad")
                assertEquals("id=$bad", HttpStatusCode.NotFound, response.status)
                assertEquals("not_found", JSONObject(response.bodyAsText()).getString("error"))
            }
        }

    @Test
    fun `GET files by unknown but valid id returns 404 not_found`() =
        startServer {
            val response = client.getOk("/files/a1b2c3d4e5")
            assertEquals(HttpStatusCode.NotFound, response.status)
            assertEquals("not_found", JSONObject(response.bodyAsText()).getString("error"))
        }

    // -------------------------------------------------------------------- HEAD

    @Test
    fun `HEAD files by id returns headers without body`() =
        startServer {
            val id = save("head.txt", "head-body-content")

            val response = client.headOk("/files/$id")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("17", response.headers[HttpHeaders.ContentLength])
            assertEquals("none", response.headers[HttpHeaders.AcceptRanges])
            assertNotNull(response.headers[HttpHeaders.ContentDisposition])
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            assertEquals("", response.bodyAsText())
        }

    @Test
    fun `HEAD files for missing id returns 404`() =
        startServer {
            val response = client.headOk("/files/ffffffff")
            assertEquals(HttpStatusCode.NotFound, response.status)
        }

    // ------------------------------------------------------------------ DELETE

    @Test
    fun `DELETE hides file from list but keeps bytes on disk`() =
        startServer {
            val id = save("keep.txt", "stays-on-disk")

            val delete = client.deleteOk("/files/$id")
            assertEquals(HttpStatusCode.NoContent, delete.status)
            assertEquals("no-store", delete.headers[HttpHeaders.CacheControl])

            // Gone from the list…
            val json = JSONObject(client.getOk("/files").bodyAsText())
            assertEquals(0, json.getJSONArray("incoming").length())

            // …but the bytes remain on disk (FR-3b.4) and the download 404s (hidden).
            val uri = repository.getFileUri(id)
            assertNotNull(uri)
            assertTrue(storage.exists(uri!!))
            assertEquals(HttpStatusCode.NotFound, client.getOk("/files/$id").status)

            // Repeated delete of a hidden-but-existing record is idempotent 204.
            assertEquals(HttpStatusCode.NoContent, client.deleteOk("/files/$id").status)
        }

    @Test
    fun `DELETE with invalid or unknown id returns 404 not_found`() =
        startServer {
            val bad = client.deleteOk("/files/not-hex!")
            assertEquals(HttpStatusCode.NotFound, bad.status)
            assertEquals("not_found", JSONObject(bad.bodyAsText()).getString("error"))

            val unknown = client.deleteOk("/files/abcdef1234")
            assertEquals(HttpStatusCode.NotFound, unknown.status)
        }

    // ---------------------------------------------------------- cross-origin

    @Test
    fun `cross-site Origin gets 403 forbidden_origin`() =
        startServer {
            val response =
                client.get("/files") {
                    header(HttpHeaders.Host, "localhost:17321")
                    header(HttpHeaders.Origin, "http://evil.com")
                }
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals("forbidden_origin", JSONObject(response.bodyAsText()).getString("error"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        }

    @Test
    fun `Origin on another port than Host gets 403 forbidden_origin`() =
        startServer {
            val response =
                client.get("/files") {
                    header(HttpHeaders.Host, "localhost:17321")
                    header(HttpHeaders.Origin, "http://localhost:8080")
                }
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals("forbidden_origin", JSONObject(response.bodyAsText()).getString("error"))
        }

    @Test
    fun `same-origin Origin passes validation`() =
        startServer {
            val cases =
                listOf(
                    "localhost:17321" to "http://localhost:17321",
                    "192.168.1.42:17321" to "http://192.168.1.42:17321",
                    "flitio-ab12.local:17321" to "http://flitio-ab12.local:17321",
                )
            for ((host, origin) in cases) {
                val response =
                    client.get("/status") {
                        header(HttpHeaders.Host, host)
                        header(HttpHeaders.Origin, origin)
                    }
                assertEquals("origin=$origin", HttpStatusCode.OK, response.status)
            }
        }

    @Test
    fun `cross-site non-GET is rejected even with a matching Origin`() =
        startServer {
            val response =
                client.delete("/files/abcdef1234") {
                    header(HttpHeaders.Host, "localhost:17321")
                    header(HttpHeaders.Origin, "http://localhost:17321")
                    header("Sec-Fetch-Site", "cross-site")
                }
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals("forbidden_origin", JSONObject(response.bodyAsText()).getString("error"))
            // The guard ran before routing: no file was hidden.
            assertEquals(HttpStatusCode.NotFound, client.deleteOk("/files/abcdef1234").status)
        }

    @Test
    fun `cross-site GET navigation without Origin still reaches the app`() =
        startServer {
            // Top-level navigation carries no Origin — the saved-tab and
            // link-open flows must keep working (spec #1 FR-1.x).
            val response =
                client.get("/files") {
                    header(HttpHeaders.Host, "localhost:17321")
                    header("Sec-Fetch-Site", "cross-site")
                }
            assertEquals(HttpStatusCode.OK, response.status)
        }

    // ------------------------------------------------------------------ status

    @Test
    fun `GET status returns all spec fields`() =
        startServer {
            save("one.txt", "1")
            val response = client.getOk("/status")
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val json = JSONObject(response.bodyAsText())

            assertEquals("running", json.getString("status"))
            assertTrue(json.getString("device").isNotEmpty())
            assertEquals(17321, json.getInt("port"))
            val addresses = json.getJSONArray("addresses")
            // The advertised list is built from the Addresses model (issue #14):
            // the .local target first, the IP fallback second, never 0.0.0.0.
            // Both carry the https scheme — issue #45, TLS is all there is.
            assertEquals(2, addresses.length())
            assertEquals("https://flitio-test.local:17321", addresses.getString(0))
            assertEquals("https://192.168.1.42:17321", addresses.getString(1))
            assertFalse(addresses.toString().contains("0.0.0.0"))
            assertEquals(1_000L, json.getLong("serverStartedAt"))
            assertEquals(2_000L, json.getLong("lastActivityAt"))
            assertEquals(1, json.getJSONObject("files").getInt("incoming"))
            assertEquals(0, json.getJSONObject("files").getInt("outgoing"))
            assertTrue(json.getString("version").isNotEmpty())
            // Issue #42: the page pre-checks file.size against this before sending
            assertEquals(FileStore.MAX_FILE_SIZE, json.getLong("maxFileSize"))
        }

    // -------------------------------------------------------------------- Host

    @Test
    fun `requests with evil Host get 403 forbidden_host`() =
        startServer {
            val response = client.get("/files") { header(HttpHeaders.Host, "evil.com") }
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals("forbidden_host", JSONObject(response.bodyAsText()).getString("error"))
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        }

    @Test
    fun `requests with allowed Hosts pass validation`() =
        startServer {
            for (host in listOf("flitio-ab12.local:17321", "192.168.1.42:17321", "localhost:17321")) {
                val response = client.get("/status") { header(HttpHeaders.Host, host) }
                assertEquals("host=$host", HttpStatusCode.OK, response.status)
            }
        }

    @Test
    fun `Host with a missing or foreign port gets 403 forbidden_host`() =
        startServer {
            // The guard pins Host's port to BuildConfig.SERVER_PORT: an implied
            // :80 or a foreign port can never pair up with a matching Origin
            // (PR #23 iteration-2 review, item 2).
            for (host in listOf("localhost", "192.168.1.42:9999", "flitio-ab12.local:8080")) {
                val response = client.get("/status") { header(HttpHeaders.Host, host) }
                assertEquals("host=$host", HttpStatusCode.Forbidden, response.status)
                assertEquals("forbidden_host", JSONObject(response.bodyAsText()).getString("error"))
            }
        }

    @Test
    fun `requests without Host get 403 forbidden_host`() =
        startServer {
            // The test client sends no Host header by default — rejected per FR-6.2.
            val response = client.get("/files")
            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals("forbidden_host", JSONObject(response.bodyAsText()).getString("error"))
        }

    // ------------------------------------------------- streamed roundtrip sanity

    @Test
    fun `download roundtrip preserves binary bytes`() =
        startServer {
            val bytes = ByteArray(256) { it.toByte() }
            val id =
                repository.saveFile(
                    fileName = "binary.bin",
                    contentLength = bytes.size.toLong(),
                    inputStream = { ByteArrayInputStream(bytes) },
                )

            val response = client.getOk("/files/$id")
            assertEquals(HttpStatusCode.OK, response.status)
            assertArrayEquals(bytes, response.bodyAsBytes())
        }
}

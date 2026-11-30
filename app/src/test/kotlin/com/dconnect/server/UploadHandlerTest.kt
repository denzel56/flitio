package com.dconnect.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.dconnect.storage.AppIdManager
import com.dconnect.storage.FakeFileStorage
import com.dconnect.storage.FileRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.ByteArrayContent
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Contract tests for `POST /upload` (issue #10) on Ktor's in-process test engine:
 * success, missing `file`, both 413 paths, 507, and repeated uploads.
 */
@RunWith(RobolectricTestRunner::class)
class UploadHandlerTest {
    private lateinit var context: Context
    private lateinit var storage: FakeFileStorage
    private lateinit var repository: FileRepository

    /** Plenty of free space unless a test injects a shortage. */
    private var available = Long.MAX_VALUE / 4

    /** Small on purpose: the 413 paths must not need a 2 GiB body. */
    private var maxFileSize = FileRepository.MAX_FILE_SIZE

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

    /** A single-file multipart body built by hand — full control over framing bytes. */
    private fun fileBody(
        fileName: String?,
        content: ByteArray,
    ): Pair<String, ByteArray> {
        val boundary = "dconnectTestBoundary"
        val head =
            if (fileName != null) {
                "--$boundary\r\n" +
                    "Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n" +
                    "Content-Type: application/octet-stream\r\n\r\n"
            } else {
                "--$boundary\r\n" +
                    "Content-Disposition: form-data; name=\"file\"\r\n\r\n"
            }
        val tail = "\r\n--$boundary--\r\n"
        val body = ByteArray(head.encodeToByteArray().size + content.size + tail.encodeToByteArray().size)
        head.encodeToByteArray().copyInto(body, 0)
        content.copyInto(body, head.encodeToByteArray().size)
        tail.encodeToByteArray().copyInto(body, head.encodeToByteArray().size + content.size)
        return boundary to body
    }

    /** A request with no file part at all (a plain text field). */
    private fun noteBody(): Pair<String, ByteArray> {
        val boundary = "dconnectTestBoundary"
        val body = "--$boundary\r\nContent-Disposition: form-data; name=\"note\"\r\n\r\nhello\r\n--$boundary--\r\n"
        return boundary to body.encodeToByteArray()
    }

    private suspend fun HttpClient.upload(
        boundary: String,
        body: ByteArray,
    ): HttpResponse =
        post("/upload") {
            setBody(ByteArrayContent(body, ContentType.parse("multipart/form-data; boundary=$boundary")))
        }

    /** Boots the in-process server with the upload route, then runs [block]. */
    private fun startServer(block: suspend ApplicationTestBuilder.() -> Unit) =
        testApplication {
            application {
                routing {
                    uploadHandler(
                        repository = repository,
                        availableBytes = { available },
                        maxFileSize = maxFileSize,
                    )
                }
            }
            block()
        }

    @Test
    fun `upload streams the file and answers 200 with id name size url`() =
        startServer {
            val content = "Привет, мир! 🚀".toByteArray()
            val (boundary, body) = fileBody("отчёт 🚀 2024.txt", content)

            val response = client.upload(boundary, body)

            assertEquals(200, response.status.value)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            assertTrue(response.headers[HttpHeaders.ContentType]!!.startsWith("application/json"))

            val json = JSONObject(response.bodyAsText())
            val id = json.getString("id")
            assertTrue(id.isNotEmpty())
            assertEquals("отчёт 🚀 2024.txt", json.getString("name"))
            // The size is the actual byte count, not the multipart body length
            assertEquals(content.size.toLong(), json.getLong("size"))
            assertEquals("/files/$id", json.getString("url"))

            // Bytes on disk are exactly what was uploaded (sha256 criterion, unit level)
            val uri = repository.getFileUri(id)!!
            assertArrayEquals(content, storage.contentOf(uri))
            assertEquals(content.size.toLong(), storage.size(uri))
            assertTrue(repository.getVisibleFiles().any { it.id == id })
        }

    @Test
    fun `request without a file field answers 400 bad_request`() =
        startServer {
            val (boundary, body) = noteBody()

            val response = client.upload(boundary, body)

            assertEquals(400, response.status.value)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val json = JSONObject(response.bodyAsText())
            assertEquals("bad_request", json.getString("error"))
            assertEquals("file", json.getString("name"))
            assertTrue(storage.allIds().isEmpty())
        }

    @Test
    fun `body larger than the limit answers 413 before reading it`() =
        startServer {
            maxFileSize = 100
            val (boundary, body) = fileBody("big.bin", ByteArray(70_000))

            val response = client.upload(boundary, body)

            assertEquals(413, response.status.value)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val json = JSONObject(response.bodyAsText())
            assertEquals("file_too_large", json.getString("error"))
            assertEquals(100L, json.getLong("limit_bytes"))
            assertTrue(storage.allIds().isEmpty())
        }

    @Test
    fun `file exceeding the limit while streaming answers 413 and leaves no file`() =
        startServer {
            maxFileSize = 100
            // Body stays under limit + slack, so the repository's streaming counter is what rejects it
            val (boundary, body) = fileBody("streamed.bin", ByteArray(5_000))

            val response = client.upload(boundary, body)

            assertEquals(413, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("file_too_large", json.getString("error"))
            assertEquals(100L, json.getLong("limit_bytes"))
            // The partial pending file was cleaned up, metadata was never recorded
            assertTrue(storage.allIds().isEmpty())
            assertTrue(repository.getActiveFilesList().isEmpty())
        }

    @Test
    fun `not enough free space answers 507 no_space`() =
        startServer {
            available = 10L
            val content = "hello".toByteArray()
            val (boundary, body) = fileBody("small.txt", content)

            val response = client.upload(boundary, body)

            assertEquals(507, response.status.value)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val json = JSONObject(response.bodyAsText())
            assertEquals("no_space", json.getString("error"))
            assertEquals(10L, json.getLong("available_bytes"))
            assertTrue(storage.allIds().isEmpty())
        }

    @Test
    fun `request that is not multipart answers 400 bad_request`() =
        startServer {
            val response = client.post("/upload") { setBody("plain text, no multipart") }

            assertEquals(400, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("bad_request", json.getString("error"))
        }

    @Test
    fun `three uploads of the same name produce three distinct valid files`() =
        startServer {
            val contents = listOf("first", "second", "third").map { it.toByteArray() }
            val names = mutableListOf<String>()
            val ids = mutableListOf<String>()

            for (content in contents) {
                val (boundary, body) = fileBody("report.txt", content)
                val response = client.upload(boundary, body)
                assertEquals(200, response.status.value)
                val json = JSONObject(response.bodyAsText())
                ids.add(json.getString("id"))
                names.add(json.getString("name"))
            }

            // No silent overwrite: unique ids, collision suffixes, intact bytes (FR-3b.3)
            assertEquals(3, ids.toSet().size)
            assertEquals(listOf("report.txt", "report (1).txt", "report (2).txt"), names)
            contents.forEachIndexed { index, content ->
                val uri = repository.getFileUri(ids[index])!!
                assertArrayEquals(content, storage.contentOf(uri))
            }
        }
}

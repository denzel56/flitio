package com.flitio.server

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.flitio.storage.AppIdManager
import com.flitio.storage.FakeFileStorage
import com.flitio.storage.FileRepository
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * Contract tests for `POST /upload` (issue #10) on Ktor's in-process test engine:
 * success, missing `file`, both 413 paths, both 507 paths, chunked, RFC 5987,
 * a real 100 MB upload, ENOSPC mapping and parallel uploads.
 */
@RunWith(RobolectricTestRunner::class)
class UploadHandlerTest {
    private lateinit var context: Context
    private lateinit var storage: FakeFileStorage
    private lateinit var repository: FileRepository

    /** Plenty of free space unless a test injects a shortage. */
    private var available = Long.MAX_VALUE / 4

    /** Small on purpose: the 413 paths must not need a 5 GiB body. */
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

    // ------------------------------------------------------------------ builders

    private fun fileBody(
        fileName: String?,
        content: ByteArray,
    ): Pair<String, ByteArray> {
        val head =
            if (fileName != null) {
                "--$BOUNDARY\r\n" +
                    "Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n" +
                    "Content-Type: application/octet-stream\r\n\r\n"
            } else {
                "--$BOUNDARY\r\n" +
                    "Content-Disposition: form-data; name=\"file\"\r\n\r\n"
            }
        return BOUNDARY to concat(head.encodeToByteArray(), content, "\r\n--$BOUNDARY--\r\n".encodeToByteArray())
    }

    /** Raw multipart body: sections are full `--boundary` blocks written by hand. */
    private fun rawBody(
        vararg sections: String,
        content: ByteArray? = null,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        sections.forEach { out.write(it.encodeToByteArray()) }
        content?.let { out.write(it) }
        return out.toByteArray()
    }

    private fun fileSection(disposition: String): String =
        "--$BOUNDARY\r\nContent-Disposition: form-data; $disposition\r\nContent-Type: application/octet-stream\r\n\r\n"

    private fun noteSection(
        name: String,
        value: String,
    ): String = "--$BOUNDARY\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"

    private fun endBoundary(): String = "--$BOUNDARY--\r\n"

    /** Closing boundary preceded by the CRLF that terminates the file content. */
    private fun endBoundaryWithCrlf(): String = "\r\n" + endBoundary()

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    /**
     * Multipart body streamed from a generator instead of a byte array: lets a
     * test push 100 MB through the pipeline (and declare no Content-Length at all)
     * without allocating the whole payload on the client side.
     */
    private class MultipartStreamContent(
        private val head: ByteArray,
        private val contentSize: Long,
        private val tail: ByteArray,
        override val contentLength: Long?,
        private val fill: Byte,
    ) : OutgoingContent.WriteChannelContent() {
        override val contentType: ContentType = ContentType.parse("multipart/form-data; boundary=$BOUNDARY")

        override suspend fun writeTo(channel: ByteWriteChannel) {
            channel.writeFully(head)
            val chunk = ByteArray(CHUNK) { fill }
            var remaining = contentSize
            while (remaining > 0) {
                val n = minOf(remaining, chunk.size.toLong()).toInt()
                channel.writeFully(chunk, 0, n)
                remaining -= n
            }
            channel.writeFully(tail)
        }

        companion object {
            private const val CHUNK = 64 * 1024
        }
    }

    // ------------------------------------------------------------------ helpers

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

    private fun sha256(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun sha256OfPattern(
        size: Long,
        fill: Byte,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val chunk = ByteArray(64 * 1024) { fill }
        var remaining = size
        while (remaining > 0) {
            val n = minOf(remaining, chunk.size.toLong()).toInt()
            digest.update(chunk, 0, n)
            remaining -= n
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------------------------- tests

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
            // a note field alone is not a file
            val body = rawBody(noteSection("note", "hello"), endBoundary())

            val response = client.upload(BOUNDARY, body)

            assertEquals(400, response.status.value)
            assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
            val json = JSONObject(response.bodyAsText())
            assertEquals("bad_request", json.getString("error"))
            assertEquals("file", json.getString("name"))
            assertTrue(storage.allIds().isEmpty())
        }

    @Test
    fun `file part under a different field name answers 400 with name file`() =
        startServer {
            // `curl -F upload=@x` is not the contract: the spec requires the `file` field
            val body = rawBody(fileSection("name=\"upload\"; filename=\"x.bin\""), endBoundary())

            val response = client.upload(BOUNDARY, body)

            assertEquals(400, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("bad_request", json.getString("error"))
            assertEquals("file", json.getString("name"))
            assertTrue(storage.allIds().isEmpty())
        }

    @Test
    fun `dir field before file saves into the subfolder`() =
        startServer {
            // Issue #44: `dir` precedes `file` — the page appends it first
            val body =
                concat(
                    noteSection("dir", "Аудиокниги/Книга 1").encodeToByteArray(),
                    fileSection("name=\"file\"; filename=\"01.mp3\"").encodeToByteArray(),
                    "audio".toByteArray(),
                    endBoundaryWithCrlf().encodeToByteArray(),
                )

            val response = client.upload(BOUNDARY, body)

            assertEquals(200, response.status.value)
            val json = JSONObject(response.bodyAsText())
            val id = json.getString("id")
            assertEquals("01.mp3", json.getString("name"))
            val uri = repository.getFileUri(id)!!
            assertEquals("Download/flitio/Аудиокниги/Книга 1", storage.relativePath(uri))
            assertEquals("Аудиокниги/Книга 1", repository.getFileMetadata(id)!!.dir)
            assertTrue(repository.getVisibleFiles().any { it.id == id })
        }

    @Test
    fun `size field matching the file answers 200`() =
        startServer {
            // Issue #67: the page always declares the exact file size
            val content = "hello".toByteArray()
            val body =
                concat(
                    noteSection("size", content.size.toString()).encodeToByteArray(),
                    fileSection("name=\"file\"; filename=\"ok.txt\"").encodeToByteArray(),
                    content,
                    endBoundaryWithCrlf().encodeToByteArray(),
                )

            val response = client.upload(BOUNDARY, body)

            assertEquals(200, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals(content.size.toLong(), json.getLong("size"))
            val uri = repository.getFileUri(json.getString("id"))!!
            assertArrayEquals(content, storage.contentOf(uri))
        }

    @Test
    fun `declared size larger than the file answers 500 and cleans up`() =
        startServer {
            // What the server sees when the connection aborts mid-upload: the
            // stream ends short of the declared size. Detected before
            // markComplete — the same cleanup as 413/507: pending row deleted,
            // metadata never recorded (issue #67).
            val body =
                concat(
                    noteSection("size", "1000").encodeToByteArray(),
                    fileSection("name=\"file\"; filename=\"cut.bin\"").encodeToByteArray(),
                    "abc".toByteArray(),
                    endBoundaryWithCrlf().encodeToByteArray(),
                )

            val response = client.upload(BOUNDARY, body)

            assertEquals(500, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("storage_unavailable", json.getString("error"))
            assertTrue(storage.allIds().isEmpty())
            assertTrue(repository.getActiveFilesList().isEmpty())
        }

    @Test
    fun `unsafe dir answers 400 invalid_path without reading the file`() =
        startServer {
            val body =
                concat(
                    noteSection("dir", "../outside").encodeToByteArray(),
                    fileSection("name=\"file\"; filename=\"evil.txt\"").encodeToByteArray(),
                    "payload".toByteArray(),
                    endBoundaryWithCrlf().encodeToByteArray(),
                )

            val response = client.upload(BOUNDARY, body)

            assertEquals(400, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("invalid_path", json.getString("error"))
            // Nothing was created and no file bytes were needed
            assertTrue(storage.allIds().isEmpty())
            assertTrue(repository.getActiveFilesList().isEmpty())
        }

    @Test
    fun `over-deep dir answers 400 path_too_long`() =
        startServer {
            val body =
                concat(
                    noteSection("dir", (1..9).joinToString("/") { "d$it" }).encodeToByteArray(),
                    fileSection("name=\"file\"; filename=\"deep.txt\"").encodeToByteArray(),
                    "payload".toByteArray(),
                    endBoundaryWithCrlf().encodeToByteArray(),
                )

            val response = client.upload(BOUNDARY, body)

            assertEquals(400, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("path_too_long", json.getString("error"))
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
    fun `content length beyond limit plus slack answers 413 without reading the body`() =
        startServer {
            // Declared length far past MAX_FILE_SIZE + 64 KB framing slack: the fast path
            // rejects on the header alone. (A length of exactly MAX + 1 is NOT enough —
            // multipart framing may legitimately push a valid file past the raw limit.)
            val (boundary, body) = fileBody("tiny.txt", "x".toByteArray())
            val declaredLength = FileRepository.MAX_FILE_SIZE + 128 * 1024L
            val content =
                object : OutgoingContent.ByteArrayContent() {
                    override val contentType: ContentType = ContentType.parse("multipart/form-data; boundary=$boundary")
                    override val contentLength: Long = declaredLength

                    override fun bytes(): ByteArray = body
                }

            val response = client.post("/upload") { setBody(content) }

            assertEquals(413, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("file_too_large", json.getString("error"))
            assertEquals(FileRepository.MAX_FILE_SIZE, json.getLong("limit_bytes"))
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
    fun `upload without content length skips the pre-check and still saves`() =
        startServer {
            // No Content-Length → the pre-check has nothing to measure and is skipped;
            // a Content-Length here would make this answer 507 (available = 10).
            available = 10L
            val size = 15L // the generator streams zeros — content integrity is covered elsewhere
            val head = fileSection("name=\"file\"; filename=\"chunked.txt\"").encodeToByteArray()
            val tail = endBoundaryWithCrlf().encodeToByteArray()
            val body =
                MultipartStreamContent(
                    head = head,
                    contentSize = size,
                    tail = tail,
                    contentLength = null,
                    fill = 0,
                )

            val response = client.post("/upload") { setBody(body) }

            assertEquals(200, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals(size, json.getLong("size"))
            assertEquals("chunked.txt", json.getString("name"))
            val uri = repository.getFileUri(json.getString("id"))!!
            assertArrayEquals(ByteArray(size.toInt()), storage.contentOf(uri))
        }

    @Test
    fun `a100 MB file streams through with matching sha256`() =
        startServer {
            val size = 100L * 1024 * 1024
            val fill: Byte = 0x5A
            val head = fileSection("name=\"file\"; filename=\"big.bin\"").encodeToByteArray()
            val tail = endBoundaryWithCrlf().encodeToByteArray()
            val body =
                MultipartStreamContent(
                    head = head,
                    contentSize = size,
                    tail = tail,
                    contentLength = head.size + size + tail.size,
                    fill = fill,
                )

            val response = client.post("/upload") { setBody(body) }

            assertEquals(200, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals(size, json.getLong("size"))

            // The exact criterion: bytes on disk hash to the same sha256 as the source
            val uri = repository.getFileUri(json.getString("id"))!!
            assertEquals(sha256OfPattern(size, fill), sha256(storage.contentOf(uri)!!))
        }

    @Test
    fun `rfc 5987 filename star is decoded into the saved name`() =
        startServer {
            // RFC 6266 clients send a plain filename fallback alongside filename*.
            // Ktor 3.0.3 classifies a part by the plain `filename` only and does not
            // decode the extended value — the handler prefers and decodes it (RFC 5987).
            val content = "data".toByteArray()
            val body =
                concat(
                    fileSection(
                        "name=\"file\"; filename=\"fallback.txt\"; " +
                            "filename*=UTF-8''%D0%BE%D1%82%D1%87%D1%91%D1%82.txt",
                    ).encodeToByteArray(),
                    content,
                    "\r\n".encodeToByteArray(),
                    endBoundary().encodeToByteArray(),
                )

            val response = client.upload(BOUNDARY, body)

            assertEquals(200, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("отчёт.txt", json.getString("name"))
            assertEquals(content.size.toLong(), json.getLong("size"))
        }

    @Test
    fun `streaming guard aborts a chunked upload when space runs out`() =
        startServer {
            // No Content-Length → the pre-check never runs; the guard's first look
            // happens after FREE_SPACE_CHECK_INTERVAL (16 MiB) of file content,
            // where `free(10) < bytesRead / 10` already holds → 507 no_space.
            available = 10L
            val size = 17L * 1024 * 1024
            val head = fileSection("name=\"file\"; filename=\"huge.bin\"").encodeToByteArray()
            val tail = endBoundaryWithCrlf().encodeToByteArray()
            val body = MultipartStreamContent(head, size, tail, contentLength = null, fill = 0)

            val response = client.post("/upload") { setBody(body) }

            assertEquals(507, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("no_space", json.getString("error"))
            // The partial pending file was cleaned up, metadata was never recorded
            assertTrue(storage.allIds().isEmpty())
            assertTrue(repository.getActiveFilesList().isEmpty())
        }

    @Test
    fun `filename star without a plain filename answers 400`() =
        startServer {
            // Ktor 3.0.3 classifies a part as a file only by the plain `filename`
            // parameter; without it the part is read as TEXT (FormItem) and the
            // bytes cannot be recovered safely — RFC 6266 clients send both
            // parameters, which is covered by the decoding test above.
            // If a future Ktor classifies such a part as FileItem, this test will
            // turn red on purpose — prefer switching it to 200 + decoded name then.
            val body =
                concat(
                    fileSection("name=\"file\"; filename*=UTF-8''%D0%BE%D1%82.txt").encodeToByteArray(),
                    "data".toByteArray(),
                    "\r\n".encodeToByteArray(),
                    endBoundary().encodeToByteArray(),
                )

            val response = client.upload(BOUNDARY, body)

            assertEquals(400, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("bad_request", json.getString("error"))
            assertTrue(storage.allIds().isEmpty())
        }

    @Test
    fun `empty file is accepted with size zero`() =
        startServer {
            val (boundary, body) = fileBody("empty.txt", ByteArray(0))

            val response = client.upload(boundary, body)

            assertEquals(200, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals(0L, json.getLong("size"))
            val uri = repository.getFileUri(json.getString("id"))!!
            assertArrayEquals(ByteArray(0), storage.contentOf(uri))
        }

    @Test
    fun `trailing form field after the file does not break the upload`() =
        startServer {
            val content = "payload".toByteArray()
            val body =
                concat(
                    fileSection("name=\"file\"; filename=\"a.txt\"").encodeToByteArray(),
                    content,
                    "\r\n".encodeToByteArray(),
                    noteSection("note", "ignored").encodeToByteArray(),
                    endBoundary().encodeToByteArray(),
                )

            val response = client.upload(BOUNDARY, body)

            assertEquals(200, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("a.txt", json.getString("name"))
            assertEquals(content.size.toLong(), json.getLong("size"))
            val uri = repository.getFileUri(json.getString("id"))!!
            assertArrayEquals(content, storage.contentOf(uri))
        }

    @Test
    fun `write failure without space answers 507 no_space`() =
        startServer {
            storage.writeException = IOException("No space left on device (ENOSPC)")
            val (boundary, body) = fileBody("doomed.bin", "data".toByteArray())

            val response = client.upload(boundary, body)

            assertEquals(507, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("no_space", json.getString("error"))
            assertTrue(json.has("available_bytes"))
            // The partial pending file was cleaned up
            assertTrue(storage.allIds().isEmpty())
            assertTrue(repository.getActiveFilesList().isEmpty())
        }

    @Test
    fun `other write failures answer 500 storage_unavailable`() =
        startServer {
            storage.writeException = IOException("disk I/O error")
            val (boundary, body) = fileBody("broken.bin", "data".toByteArray())

            val response = client.upload(boundary, body)

            assertEquals(500, response.status.value)
            val json = JSONObject(response.bodyAsText())
            assertEquals("storage_unavailable", json.getString("error"))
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
    fun `sequential uploads of the same name get collision suffixes`() =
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
            assertEquals(listOf("report.txt", "report(1).txt", "report(2).txt"), names)
            contents.forEachIndexed { index, content ->
                val uri = repository.getFileUri(ids[index])!!
                assertArrayEquals(content, storage.contentOf(uri))
            }
        }

    @Test
    fun `three parallel uploads produce three distinct valid files`() =
        startServer {
            // Distinct names: same-name collision suffixes are repository-level and
            // covered sequentially above (see PR note on the metadata race).
            val files = listOf("alpha.txt" to "first", "beta.txt" to "second", "gamma.txt" to "third")

            val results =
                coroutineScope {
                    files
                        .map { (name, text) ->
                            async {
                                val content = text.toByteArray()
                                val (boundary, body) = fileBody(name, content)
                                val response = client.upload(boundary, body)
                                Triple(response.status.value, response.bodyAsText(), content)
                            }
                        }.awaitAll()
                }

            val ids = mutableListOf<String>()
            results.forEach { (status, bodyText, content) ->
                assertEquals(200, status)
                val json = JSONObject(bodyText)
                val id = json.getString("id")
                ids.add(id)
                val uri = repository.getFileUri(id)!!
                assertArrayEquals(content, storage.contentOf(uri))
            }
            assertEquals(3, ids.toSet().size)
            assertEquals(3, repository.getVisibleFiles().size)
        }

    companion object {
        private const val BOUNDARY = "flitioTestBoundary"
    }
}

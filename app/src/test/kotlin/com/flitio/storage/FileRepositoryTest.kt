package com.flitio.storage

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class FileRepositoryTest {
    private lateinit var context: Context
    private lateinit var storage: FakeFileStorage
    private lateinit var fileRepository: FileRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        storage = FakeFileStorage()
        fileRepository = FileRepository(context, AppIdManager(context), storage)
        clearFileMetadata()
    }

    @After
    fun tearDown() {
        clearFileMetadata()
        AppIdManager(context).resetId()
    }

    private fun clearFileMetadata() {
        val prefs = context.getSharedPreferences("file_metadata", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    private fun inputStreamOf(content: String): () -> java.io.InputStream = { ByteArrayInputStream(content.toByteArray()) }

    @Test
    fun `FileRepository saveFile should store file with correct metadata`() {
        val fileContent = "Test content"

        val savedId =
            fileRepository.saveFile(
                fileName = "test_file.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        assertNotNull(savedId)
        assertTrue(savedId.isNotEmpty())

        // Get metadata and verify
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        assertEquals(savedId, metadata!!.id)
        assertEquals("test_file.txt", metadata!!.name)
        assertEquals(fileContent.length.toLong(), metadata!!.size)
        assertFalse(metadata!!.hidden) // New files are not hidden by default

        // Verify file is in visible files list
        val visibleFiles = fileRepository.getVisibleFiles()
        assertTrue(visibleFiles.any { it.id == savedId })

        // The bytes in the store are exactly what was streamed in (PR #21 review)
        val storedUri = fileRepository.getFileUri(savedId)!!
        assertArrayEquals(fileContent.toByteArray(), storage.contentOf(storedUri))
    }

    @Test
    fun `name of manually deleted file is reused without suffix`() {
        val id1 =
            fileRepository.saveFile(
                fileName = "free.txt",
                contentLength = 3L,
                inputStream = inputStreamOf("one"),
            )
        val uri1 = fileRepository.getFileUri(id1)!!

        // The user deletes the file in the file manager — its row is gone
        storage.deleteExternally(uri1)

        val id2 =
            fileRepository.saveFile(
                fileName = "free.txt",
                contentLength = 3L,
                inputStream = inputStreamOf("two"),
            )

        // The freed name is reused as-is — no accumulating "(1)" ghosts (PR #21 review)
        assertEquals("free.txt", fileRepository.getFileMetadata(id2)!!.name)
    }

    @Test
    fun `existence query failure does not empty the visible list`() {
        val savedId =
            fileRepository.saveFile(
                fileName = "keep.txt",
                contentLength = 3L,
                inputStream = inputStreamOf("abc"),
            )

        storage.failQueries = true
        val visible = fileRepository.getVisibleFiles()
        assertTrue(visible.any { it.id == savedId })
    }

    @Test
    fun `getFileUri returns null for legacy metadata without mediaStoreId`() {
        // Records written before mediaStoreId existed parse as -1 (PR #21 review):
        // no row to point at, so the URI must be null instead of content://…/-1
        val prefs = context.getSharedPreferences("file_metadata", Context.MODE_PRIVATE)
        prefs
            .edit()
            .putString("files_list", "legacy")
            .putString("file_legacy", "{\"id\":\"legacy\",\"name\":\"old.txt\",\"size\":1}")
            .commit()

        assertNotNull(fileRepository.getFileMetadata("legacy"))
        assertNull(fileRepository.getFileUri("legacy"))
    }

    @Test
    fun `FileRepository should handle empty filename`() {
        val fileContent = "Test content"

        val savedId =
            fileRepository.saveFile(
                fileName = "",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        assertTrue(metadata!!.name.isNotBlank())
        assertEquals("unnamed_file", metadata!!.name)
    }

    @Test
    fun `FileRepository should handle file with special characters in name`() {
        val fileContent = "Test content with special chars"

        // Test with Unicode characters (should not be URL encoded)
        val savedId =
            fileRepository.saveFile(
                fileName = "отчёт за 2024.pdf",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Unicode should be preserved, not URL encoded
        assertEquals("отчёт за 2024.pdf", metadata!!.name)
    }

    @Test
    fun `FileRepository should handle file path traversal attempts`() {
        val fileContent = "Test content"

        val savedId =
            fileRepository.saveFile(
                fileName = "../../etc/passwd",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Should sanitize path separators
        assertTrue(metadata!!.name.contains('_'))
        assertFalse(metadata!!.name.contains('/'))
    }

    @Test
    fun `FileRepository should reject file names with forbidden characters`() {
        val fileContent = "Test content"

        val savedId =
            fileRepository.saveFile(
                fileName = "file?.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Should replace forbidden character
        assertEquals("file_.txt", metadata!!.name)
    }

    @Test
    fun `FileRepository should reject file names that are too long`() {
        val fileContent = "Test content"

        // Create a very long filename
        val longName = "a".repeat(300) + ".txt"

        val savedId =
            fileRepository.saveFile(
                fileName = longName,
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Should be truncated but keep extension
        assertTrue(metadata!!.name.length <= 255)
        assertTrue(metadata!!.name.endsWith(".txt"))
        // The disk name has to fit the filesystem limit by itself (issue #99: no id prefix
        // to hide behind) — room is reserved for a possible "(N)" suffix too.
        assertTrue(storage.displayName(fileRepository.getFileUri(savedId)!!)!!.length <= 255)
    }

    @Test
    fun `FileRepository should reject file size exceeding the per-file limit`() {
        val fileContent = "Test content"

        // One byte past the hard limit (issue #42: 5 GiB)
        val tooLargeSize = FileStore.MAX_FILE_SIZE + 1

        // The early check must fire before any insert reaches the store
        assertThrows(FileRepository.FileSaveException.FileTooLarge::class.java) {
            fileRepository.saveFile(
                fileName = "large_file.bin",
                contentLength = tooLargeSize,
                inputStream = inputStreamOf(fileContent),
            )
        }
        assertTrue(storage.callLog.isEmpty())
    }

    @Test
    fun `declared size larger than the written bytes fails as a truncated upload`() {
        // Issue #67: the client declares the exact file size; a stream that
        // ends early (the connection aborted mid-upload) must not become a
        // visible file — the same cleanup as 413/507.
        assertThrows(FileRepository.FileSaveException.WriteFailed::class.java) {
            fileRepository.saveFile(
                fileName = "streamed.bin",
                contentLength = 1000L,
                inputStream = inputStreamOf("abc"),
            )
        }

        // The pending row is deleted; markComplete and metadata never happen
        assertEquals(listOf("insert", "write", "delete"), storage.callLog)
        assertTrue(storage.allIds().isEmpty())
        assertTrue(fileRepository.getActiveFilesList().isEmpty())
        assertTrue(fileRepository.getVisibleFiles().isEmpty())
    }

    @Test
    fun `unknown declared size (null) still streams and records actual bytes`() {
        val savedId =
            fileRepository.saveFile(
                fileName = "chunked.bin",
                contentLength = null,
                inputStream = inputStreamOf("1234567890"),
            )

        val metadata = fileRepository.getFileMetadata(savedId)
        assertEquals(10L, metadata!!.size)
        assertEquals(10L, storage.size(fileRepository.getFileUri(savedId)!!))
        assertEquals(listOf("insert", "write", "markComplete"), storage.callLog)
    }

    @Test
    fun `duplicate file names get (1) suffix and the first file is kept`() {
        val id1 =
            fileRepository.saveFile(
                fileName = "duplicate.txt",
                contentLength = 5L,
                inputStream = inputStreamOf("first"),
            )
        val id2 =
            fileRepository.saveFile(
                fileName = "duplicate.txt",
                contentLength = 6L,
                inputStream = inputStreamOf("second"),
            )

        // Different unique ids — the second upload never rewrites the first one
        assertNotEquals(id1, id2)

        val meta1 = fileRepository.getFileMetadata(id1)
        val meta2 = fileRepository.getFileMetadata(id2)
        assertNotNull(meta1)
        assertNotNull(meta2)
        assertEquals("duplicate.txt", meta1!!.name)
        // No space before the suffix — owner decision (issue #44)
        assertEquals("duplicate(1).txt", meta2!!.name)

        // Both files are listed
        val visible = fileRepository.getVisibleFiles()
        assertTrue(visible.any { it.id == id1 })
        assertTrue(visible.any { it.id == id2 })

        // Distinct disk names: the display name itself, no id prefix (issue #99)
        val uri1 = fileRepository.getFileUri(id1)!!
        val uri2 = fileRepository.getFileUri(id2)!!
        assertEquals("duplicate.txt", storage.displayName(uri1))
        assertEquals("duplicate(1).txt", storage.displayName(uri2))

        // The first upload's content is intact — no silent overwrite
        assertArrayEquals("first".toByteArray(), storage.contentOf(uri1))
        assertArrayEquals("second".toByteArray(), storage.contentOf(uri2))
        assertNotEquals(meta1.mediaStoreId, meta2.mediaStoreId)
    }

    @Test
    fun `disk file name passed to the store is the sanitized name without an id prefix`() {
        val fileContent = "content"

        val savedId =
            fileRepository.saveFile(
                fileName = "prefixed.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        val uri = fileRepository.getFileUri(savedId)!!
        // Issue #99 (option a): on disk the file is exactly the display name from the
        // app's list — the id↔file link lives in metadata (mediaStoreId), not in the name.
        assertEquals("prefixed.txt", storage.displayName(uri))
        assertEquals("Download/flitio", storage.relativePath(uri))
    }

    @Test
    fun `a foreign file in the folder is never overwritten - the upload earns a suffix`() {
        // A file the app has no metadata record for: dropped into Download/flitio from a PC
        // (issue #99). Without the id prefix it shares its name with what the app writes.
        val foreignUri = storage.addForeignFile("report.txt", "Download/flitio", "foreign".toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "report.txt",
                contentLength = 3L,
                inputStream = inputStreamOf("own"),
            )

        // Metadata sees no collision (no record for the foreign file) — the store does
        assertEquals("report(1).txt", fileRepository.getFileMetadata(savedId)!!.name)
        assertEquals("report(1).txt", storage.displayName(fileRepository.getFileUri(savedId)!!))

        // The foreign file stays untouched: bytes intact and it never enters the app's list
        // (no metadata record is written for a row we did not create)
        assertArrayEquals("foreign".toByteArray(), storage.contentOf(foreignUri))
        assertEquals(listOf(savedId), fileRepository.getVisibleFiles().map { it.id })
    }

    @Test
    fun `a name query failure falls back to metadata and the upload still lands`() {
        // Both store queries fail (device edge): uniqueness is decided by metadata alone —
        // the upload is never blocked by an unavailable query.
        storage.failQueries = true

        val savedId =
            fileRepository.saveFile(
                fileName = "keep.txt",
                contentLength = 3L,
                inputStream = inputStreamOf("abc"),
            )

        assertEquals("keep.txt", fileRepository.getFileMetadata(savedId)!!.name)
        assertArrayEquals("abc".toByteArray(), storage.contentOf(fileRepository.getFileUri(savedId)!!))
    }

    @Test
    fun `upload into a subfolder keeps the structure on disk and in metadata`() {
        val savedId =
            fileRepository.saveFile(
                fileName = "01.mp3",
                contentLength = 5L,
                inputStream = inputStreamOf("audio"),
                dir = "Аудиокниги/Книга 1",
            )

        val uri = fileRepository.getFileUri(savedId)!!
        assertEquals("Download/flitio/Аудиокниги/Книга 1", storage.relativePath(uri))
        assertEquals("Аудиокниги/Книга 1", fileRepository.getFileMetadata(savedId)!!.dir)
        assertTrue(fileRepository.getVisibleFiles().any { it.id == savedId })
    }

    @Test
    fun `same file name in different folders does not get a suffix`() {
        val rootId =
            fileRepository.saveFile(
                fileName = "01.mp3",
                contentLength = 1L,
                inputStream = inputStreamOf("a"),
            )
        val nestedId =
            fileRepository.saveFile(
                fileName = "01.mp3",
                contentLength = 1L,
                inputStream = inputStreamOf("b"),
                dir = "Книга 2",
            )

        // Uniqueness is per folder (issue #44): no suffix across folders…
        assertEquals("01.mp3", fileRepository.getFileMetadata(rootId)!!.name)
        assertEquals("01.mp3", fileRepository.getFileMetadata(nestedId)!!.name)
        assertEquals("", fileRepository.getFileMetadata(rootId)!!.dir)
        assertEquals("Книга 2", fileRepository.getFileMetadata(nestedId)!!.dir)

        // …but a real collision inside one folder still earns "(1)"
        val secondNestedId =
            fileRepository.saveFile(
                fileName = "01.mp3",
                contentLength = 1L,
                inputStream = inputStreamOf("c"),
                dir = "Книга 2",
            )
        assertEquals("01(1).mp3", fileRepository.getFileMetadata(secondNestedId)!!.name)
    }

    @Test
    fun `unsafe dir is rejected before the store is touched`() {
        val exception =
            assertThrows(FileRepository.FileSaveException.InvalidPath::class.java) {
                fileRepository.saveFile(
                    fileName = "evil.txt",
                    contentLength = 1L,
                    inputStream = inputStreamOf("x"),
                    dir = "../outside",
                )
            }
        assertEquals(FileErrorCode.INVALID_PATH, exception.code)
        assertTrue(storage.callLog.isEmpty())
        assertTrue(fileRepository.getActiveFilesList().isEmpty())
    }

    @Test
    fun `over-deep dir is rejected before the store is touched`() {
        val exception =
            assertThrows(FileRepository.FileSaveException.PathTooLong::class.java) {
                fileRepository.saveFile(
                    fileName = "deep.txt",
                    contentLength = 1L,
                    inputStream = inputStreamOf("x"),
                    dir = (1..9).joinToString("/") { "d$it" },
                )
            }
        assertEquals(FileErrorCode.PATH_TOO_LONG, exception.code)
        assertTrue(storage.callLog.isEmpty())
    }

    @Test
    fun `saveFile marks pending on insert and completes only after the write`() {
        val fileContent = "content"

        val savedId =
            fileRepository.saveFile(
                fileName = "pending.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        val uri = fileRepository.getFileUri(savedId)!!
        // Journal: insert (pending) → write → markComplete; the row is no longer pending
        assertEquals(listOf("insert", "write", "markComplete"), storage.callLog)
        assertFalse(storage.isPending(uri))
    }

    @Test
    fun `failed write removes the pending file and leaves no metadata`() {
        val exception =
            assertThrows(FileRepository.FileSaveException.WriteFailed::class.java) {
                fileRepository.saveFile(
                    fileName = "broken.txt",
                    contentLength = 10L,
                    inputStream = { throw IOException("boom") },
                )
            }
        assertEquals("boom", exception.message)

        // The pending row is deleted; markComplete (IS_PENDING=0) never happens
        assertEquals(listOf("insert", "delete"), storage.callLog)
        assertTrue(storage.allIds().isEmpty())

        // No metadata recorded, nothing appears in the list
        assertTrue(fileRepository.getActiveFilesList().isEmpty())
        assertTrue(fileRepository.getVisibleFiles().isEmpty())
    }

    @Test
    fun `file deleted by user in file manager disappears from list without crash`() {
        val fileContent = "gone"
        val savedId =
            fileRepository.saveFile(
                fileName = "gone.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )
        val uri = fileRepository.getFileUri(savedId)!!

        // The file is present in Download/flitio…
        assertTrue(fileRepository.getVisibleFiles().any { it.id == savedId })

        // …then the user deletes it in the file manager: the row is gone
        storage.deleteExternally(uri)
        val visibleAfterDelete = fileRepository.getVisibleFiles() // must not throw
        assertFalse(visibleAfterDelete.any { it.id == savedId })

        // Metadata survives (no crash), only the list filters it out
        assertNotNull(fileRepository.getFileMetadata(savedId))
    }

    @Test
    fun `FileRepository hideFile should mark file as hidden but keep on disk`() {
        val fileContent = "Test content"

        val savedId =
            fileRepository.saveFile(
                fileName = "visible.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )
        val uri = fileRepository.getFileUri(savedId)!!

        // File should be visible initially
        assertTrue(fileRepository.getVisibleFiles().any { it.id == savedId })
        assertFalse(fileRepository.isFileHidden(savedId))

        // Get metadata to verify hidden flag is false initially
        val metadata = fileRepository.getFileMetadata(savedId)
        assertFalse(metadata!!.hidden)

        // Hide the file
        val hideResult = fileRepository.hideFile(savedId)
        assertTrue(hideResult)

        // File should no longer be in visible list
        assertTrue(fileRepository.getVisibleFiles().none { it.id == savedId })
        // File should be marked as hidden
        assertTrue(fileRepository.isFileHidden(savedId))

        // Verify hidden flag in metadata
        val hiddenMetadata = fileRepository.getFileMetadata(savedId)
        assertTrue(hiddenMetadata!!.hidden)

        // Hide never touches the store: no delete calls, the file stays on disk
        assertFalse(storage.callLog.contains("delete"))
        assertTrue(storage.exists(uri))
        assertNotNull(fileRepository.getFileUri(savedId))

        // Clean up - show the file again
        fileRepository.showFile(savedId)
        assertFalse(fileRepository.isFileHidden(savedId))
        assertTrue(fileRepository.getVisibleFiles().any { it.id == savedId })
    }

    @Test
    fun `FileRepository hideFile of unknown ID should return false`() {
        val result = fileRepository.hideFile("non_existent_id")
        assertFalse(result)
    }

    @Test
    fun `FileRepository showFile should make hidden file visible again`() {
        val fileContent = "Test content"

        val savedId =
            fileRepository.saveFile(
                fileName = "hidden.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        // Hide the file first
        assertTrue(fileRepository.hideFile(savedId))
        assertTrue(fileRepository.isFileHidden(savedId))
        assertTrue(fileRepository.getVisibleFiles().none { it.id == savedId })

        // Show the file
        assertTrue(fileRepository.showFile(savedId))
        assertFalse(fileRepository.isFileHidden(savedId))
        assertTrue(fileRepository.getVisibleFiles().any { it.id == savedId })
    }

    @Test
    fun `FileRepository hideFile of already hidden file should be idempotent`() {
        val fileContent = "Test content"

        val savedId =
            fileRepository.saveFile(
                fileName = "already_hidden.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        // Hide the file twice
        assertTrue(fileRepository.hideFile(savedId))
        assertTrue(fileRepository.hideFile(savedId)) // Second hide should still succeed
        assertTrue(fileRepository.isFileHidden(savedId))
        assertTrue(fileRepository.getVisibleFiles().none { it.id == savedId })

        // Clean up
        fileRepository.showFile(savedId)
    }

    @Test
    fun `FileRepository should handle metadata with special characters`() {
        val fileContent = "Test content with quotes: \"hello\" and backslash \\"

        val savedId =
            fileRepository.saveFile(
                fileName = "weird\"name.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // The sanitizer replaces " (not allowed in file names) — and the JSON
        // round-trip of the sanitized name must survive it
        assertEquals("weird_name.txt", metadata!!.name)

        // JSON round-trip with a quote in the name (PR #21 review: metadata must not
        // break on special characters)
        val json = "{\"id\":\"abc\",\"name\":\"weird\\\"name.txt\",\"size\":42,\"mediaStoreId\":7}"
        val parsed = FileMetadata.fromJson(json)
        assertNotNull(parsed)
        assertEquals("weird\"name.txt", parsed!!.name)
        assertEquals(7L, parsed.mediaStoreId)
    }

    @Test
    fun `stageOutgoing copies a content URI into cacheDir outgoing`() {
        val source = Uri.parse("content://media/external/file/42")
        storage.registerInput(source) { ByteArrayInputStream("payload".toByteArray()) }

        val staged = fileRepository.stageOutgoing(source, "outgoing.txt")

        assertTrue(staged.exists())
        assertEquals("payload", staged.readText())
        assertEquals("outgoing", staged.parentFile?.name)
        assertTrue(staged.name.endsWith("__outgoing.txt"))

        // Q2 (issue #11): the staged copy IS registered, so GET /files can list it
        // under outgoing[]. It is visible while its cache file exists on disk.
        val visible = fileRepository.getVisibleFiles()
        assertEquals(1, visible.size)
        val metadata = visible.single()
        assertEquals(FileRepository.DIRECTION_OUTGOING, metadata.direction)
        assertEquals(staged.absolutePath, metadata.cachePath)
        assertEquals("outgoing.txt", metadata.name)
        assertEquals("payload".length.toLong(), metadata.size)
        assertTrue(metadata.createdAt > 0L)
        assertTrue(fileRepository.openFile(metadata.id) != null)

        staged.delete()
        // Cache copy evicted → drops out of the list, mirroring FR-3b.5 for incoming.
        assertTrue(fileRepository.getVisibleFiles().isEmpty())
    }

    @Test
    fun `legacy dashed-uuid records never appear in the visible list`() {
        // Records written before #11 stored a dashed UUID: it can never pass
        // FILE_ID_PATTERN, so a `url` handed out for it would answer 404 — the
        // record must be dropped from the list instead (PR #23 review).
        val legacyId = "12345678-1234-1234-1234-123456789012"
        val cacheDir = File(context.cacheDir, "outgoing").apply { mkdirs() }
        val legacyFile = File(cacheDir, "${legacyId}__old.txt").apply { writeText("legacy") }

        val prefs = context.getSharedPreferences("file_metadata", Context.MODE_PRIVATE)
        prefs
            .edit()
            .putString("files_list", legacyId)
            .putString(
                "file_$legacyId",
                org.json
                    .JSONObject()
                    .put("id", legacyId)
                    .put("name", "old.txt")
                    .put("size", 6L)
                    .put("direction", FileRepository.DIRECTION_OUTGOING)
                    .put("cachePath", legacyFile.absolutePath)
                    .toString(),
            ).commit()

        // Without the id filter this record is fully visible (outgoing + cache file exists)
        assertTrue(legacyFile.isFile)
        assertTrue(fileRepository.getVisibleFiles().isEmpty())

        legacyFile.delete()
    }

    @Test
    fun `sanitizeFileName strips traversal, keeps unicode and preserves extension`() {
        assertEquals("отчёт за 2024.pdf", FileRepository.sanitizeFileName("отчёт за 2024.pdf"))
        assertEquals(".._.._etc_passwd", FileRepository.sanitizeFileName("../../etc/passwd"))
        assertEquals("a_b_c.txt", FileRepository.sanitizeFileName("a/b\\c.txt"))
        assertEquals("file_.txt", FileRepository.sanitizeFileName("file?.txt"))
        assertEquals("unnamed_file", FileRepository.sanitizeFileName(""))
        assertEquals("unnamed_file", FileRepository.sanitizeFileName("   "))

        val sanitized = FileRepository.sanitizeFileName("a".repeat(300) + ".txt", 217)
        assertTrue(sanitized.length <= 217)
        assertTrue(sanitized.endsWith(".txt"))
    }

    @Test
    fun `withSuffix inserts the counter before the extension`() {
        // No space before the suffix — owner decision (issue #44)
        assertEquals("report(1).pdf", FileRepository.withSuffix("report.pdf", 1))
        // Extension = the part after the LAST dot (same rule as sanitizeFileName),
        // so the counter goes before ".gz", not before ".tar.gz"
        assertEquals("archive.tar(2).gz", FileRepository.withSuffix("archive.tar.gz", 2))
        assertEquals("README(3)", FileRepository.withSuffix("README", 3))
    }
}

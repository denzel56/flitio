package com.dconnect.storage

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.fakes.RoboCursor
import java.io.ByteArrayInputStream
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class FileRepositoryTest {
    private lateinit var context: Context
    private lateinit var fileRepository: FileRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>()
        fileRepository = FileRepository(context, AppIdManager(context))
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
    }

    @Test
    fun `FileRepository should reject file size exceeding 2 GiB limit`() {
        val fileContent = "Test content"

        // Try to save a file that's larger than 2 GiB
        val tooLargeSize = 2L * 1024 * 1024 * 1024 + 1 // 2 GiB + 1 byte

        // The early check must fire before any MediaStore insert
        assertThrows(FileRepository.FileSaveException.FileTooLarge::class.java) {
            fileRepository.saveFile(
                fileName = "large_file.bin",
                contentLength = tooLargeSize,
                inputStream = inputStreamOf(fileContent),
            )
        }
        assertTrue(shadowOf(context.contentResolver).insertStatements.isEmpty())
    }

    @Test
    fun `duplicate file names get (1) suffix and the first file is kept`() {
        val shadowResolver = shadowOf(context.contentResolver)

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
        assertEquals("duplicate (1).txt", meta2!!.name)

        // Both files are listed
        val visible = fileRepository.getVisibleFiles()
        assertTrue(visible.any { it.id == id1 })
        assertTrue(visible.any { it.id == id2 })

        // Two distinct MediaStore rows with distinct disk names: <id>__<name>
        assertEquals(2, shadowResolver.insertStatements.size)
        assertEquals(
            "${id1}__duplicate.txt",
            shadowResolver.insertStatements[0].contentValues.getAsString(MediaStore.Downloads.DISPLAY_NAME),
        )
        assertEquals(
            "${id2}__duplicate (1).txt",
            shadowResolver.insertStatements[1].contentValues.getAsString(MediaStore.Downloads.DISPLAY_NAME),
        )
        assertNotEquals(meta1!!.mediaStoreId, meta2!!.mediaStoreId)
    }

    @Test
    fun `disk file name passed to MediaStore is id__sanitized-name`() {
        val fileContent = "content"
        val shadowResolver = shadowOf(context.contentResolver)

        val savedId =
            fileRepository.saveFile(
                fileName = "prefixed.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        assertEquals(1, shadowResolver.insertStatements.size)
        val values = shadowResolver.insertStatements[0].contentValues
        assertEquals("${savedId}__prefixed.txt", values.getAsString(MediaStore.Downloads.DISPLAY_NAME))
        assertEquals("Downloads/dconnect", values.getAsString(MediaStore.Downloads.RELATIVE_PATH))
    }

    @Test
    fun `saveFile marks pending on insert and completes only after the write`() {
        val fileContent = "content"
        val shadowResolver = shadowOf(context.contentResolver)

        val savedId =
            fileRepository.saveFile(
                fileName = "pending.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

        // insert with IS_PENDING = 1
        assertEquals(1, shadowResolver.insertStatements.size)
        assertEquals(1, shadowResolver.insertStatements[0].contentValues.getAsInteger(MediaStore.Downloads.IS_PENDING))

        // exactly one update clearing IS_PENDING, on the inserted uri, after the write
        assertEquals(1, shadowResolver.updateStatements.size)
        val update = shadowResolver.updateStatements[0]
        assertEquals(0, update.contentValues.getAsInteger(MediaStore.Downloads.IS_PENDING))
        val metadata = fileRepository.getFileMetadata(savedId)
        val expectedUri =
            android.content.ContentUris.withAppendedId(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                metadata!!.mediaStoreId,
            )
        assertEquals(expectedUri, update.uri)
    }

    @Test
    fun `failed write removes the pending file and leaves no metadata`() {
        val shadowResolver = shadowOf(context.contentResolver)

        val exception =
            assertThrows(FileRepository.FileSaveException.WriteFailed::class.java) {
                fileRepository.saveFile(
                    fileName = "broken.txt",
                    contentLength = 10L,
                    inputStream = { throw IOException("boom") },
                )
            }
        assertEquals("boom", exception.message)

        // The pending MediaStore row is deleted; IS_PENDING is never cleared
        assertEquals(1, shadowResolver.deleteStatements.size)
        assertTrue(shadowResolver.updateStatements.isEmpty())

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
        val mediaStoreId = fileRepository.getFileMetadata(savedId)!!.mediaStoreId
        val shadowResolver = shadowOf(context.contentResolver)

        // The file is present in Downloads/dconnect…
        shadowResolver.setCursor(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursorWithIds(mediaStoreId))
        assertTrue(fileRepository.getVisibleFiles().any { it.id == savedId })

        // …then the user deletes it in the file manager: the MediaStore row is gone
        shadowResolver.setCursor(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursorWithIds())
        val visibleAfterDelete = fileRepository.getVisibleFiles() // must not throw
        assertFalse(visibleAfterDelete.any { it.id == savedId })
    }

    @Test
    fun `FileRepository hideFile should mark file as hidden but keep on disk`() {
        val fileContent = "Test content"
        val shadowResolver = shadowOf(context.contentResolver)

        val savedId =
            fileRepository.saveFile(
                fileName = "visible.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = inputStreamOf(fileContent),
            )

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

        // Hide never touches MediaStore: no delete calls at all, so the file stays on disk
        assertTrue(shadowResolver.deleteStatements.isEmpty())
        // and its URI is still resolvable for the browser download endpoint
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
        // Should preserve quotes and backslashes in metadata
        assertEquals("weird\"name.txt", metadata!!.name)
    }

    @Test
    fun `stageOutgoing copies a content URI into cacheDir outgoing`() {
        val source = Uri.parse("content://media/external/file/42")
        shadowOf(context.contentResolver)
            .registerInputStream(source, ByteArrayInputStream("payload".toByteArray()))

        val staged = fileRepository.stageOutgoing(source, "outgoing.txt")

        assertTrue(staged.exists())
        assertEquals("payload", staged.readText())
        assertEquals("outgoing", staged.parentFile?.name)
        assertTrue(staged.name.endsWith("__outgoing.txt"))

        // Outgoing copies never appear in the visible files list
        assertTrue(fileRepository.getVisibleFiles().isEmpty())

        staged.delete()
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
        assertEquals("report (1).pdf", FileRepository.withSuffix("report.pdf", 1))
        assertEquals("archive (2).tar.gz", FileRepository.withSuffix("archive.tar.gz", 2))
        assertEquals("README (3)", FileRepository.withSuffix("README", 3))
    }

    private fun cursorWithIds(vararg ids: Long): RoboCursor =
        RoboCursor().apply {
            setColumnNames(listOf(MediaStore.Downloads._ID))
            setResults(ids.map { arrayOf<Any?>(it) }.toTypedArray())
        }
}

package com.dconnect.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream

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

    @Test
    fun `FileRepository saveFile should store file with correct metadata`() {
        val fileContent = "Test content"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "test_file.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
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

        // Clean up
        fileRepository.hideFile(savedId)
    }

    @Test
    fun `FileRepository should handle empty filename`() {
        val fileContent = "Test content"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        assertTrue(metadata!!.name.isNotBlank())
        assertEquals("unnamed_file", metadata!!.name)

        // Clean up
        fileRepository.hideFile(savedId)
    }

    @Test
    fun `FileRepository should handle file with special characters in name`() {
        val fileContent = "Test content with special chars"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        // Test with Unicode characters (should not be URL encoded)
        val savedId =
            fileRepository.saveFile(
                fileName = "отчёт за 2024.pdf",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Unicode should be preserved, not URL encoded
        assertEquals("отчёт за 2024.pdf", metadata!!.name)

        // Clean up
        fileRepository.hideFile(savedId)
    }

    @Test
    fun `FileRepository should handle file path traversal attempts`() {
        val fileContent = "Test content"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "../../etc/passwd",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Should sanitize path separators
        assertTrue(metadata!!.name.contains('_'))

        // Clean up
        fileRepository.hideFile(savedId)
    }

    @Test
    fun `FileRepository should reject file names with forbidden characters`() {
        val fileContent = "Test content"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "file?.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Should replace forbidden character
        assertEquals("file_.txt", metadata!!.name)

        // Clean up
        fileRepository.hideFile(savedId)
    }

    @Test
    fun `FileRepository should reject file names that are too long`() {
        val fileContent = "Test content"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        // Create a very long filename
        val longName = "a".repeat(300) + ".txt"

        val savedId =
            fileRepository.saveFile(
                fileName = longName,
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Should be truncated but keep extension
        assertTrue(metadata!!.name.length <= 255)
        assertTrue(metadata!!.name.endsWith(".txt"))

        // Clean up
        fileRepository.hideFile(savedId)
    }

    @Test
    fun `FileRepository should reject file size exceeding 2 GiB limit`() {
        val fileContent = "Test content"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        // Try to save a file that's larger than 2 GiB
        val tooLargeSize = 2L * 1024 * 1024 * 1024 + 1 // 2 GiB + 1 byte

        val exception =
            assertThrows(FileRepository.FileSaveException.FileTooLarge::class.java) {
                fileRepository.saveFile(
                    fileName = "large_file.bin",
                    contentLength = tooLargeSize,
                    inputStream = { inputStream },
                )
            }

        assertTrue(exception is FileRepository.FileSaveException.FileTooLarge)
    }

    @Test
    fun `FileRepository should prevent duplicate file names in directory`() {
        val fileContent = "Test content"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        // Save first file
        val id1 =
            fileRepository.saveFile(
                fileName = "duplicate.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
            )

        assertNotNull(id1)

        // Try to save second file with same name
        val exception =
            assertThrows(FileRepository.FileSaveException.InvalidFileName::class.java) {
                fileRepository.saveFile(
                    fileName = "duplicate.txt",
                    contentLength = fileContent.length.toLong(),
                    inputStream = { inputStream },
                )
            }

        // Should reject duplicate name
        assertTrue(exception is FileRepository.FileSaveException.InvalidFileName)

        // Clean up
        fileRepository.hideFile(id1)
    }

    @Test
    fun `FileRepository hideFile should mark file as hidden but keep on disk`() {
        val fileContent = "Test content"
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "visible.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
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
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "hidden.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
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
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "already_hidden.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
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
        val inputStream = ByteArrayInputStream(fileContent.toByteArray())

        val savedId =
            fileRepository.saveFile(
                fileName = "weird\"name.txt",
                contentLength = fileContent.length.toLong(),
                inputStream = { inputStream },
            )

        assertNotNull(savedId)
        val metadata = fileRepository.getFileMetadata(savedId)
        assertNotNull(metadata)
        // Should preserve quotes and backslashes in metadata
        assertEquals("weird\"name.txt", metadata!!.name)

        // Clean up
        fileRepository.hideFile(savedId)
    }

    // Helper function to assertThrows for Java compatibility
    private fun <T : Exception> assertThrows(
        exceptionClass: Class<T>,
        block: () -> Unit,
    ): T {
        try {
            block()
            throw AssertionError("Expected exception ${exceptionClass.simpleName} was not thrown")
        } catch (e: Exception) {
            if (exceptionClass.isInstance(e)) {
                @Suppress("UNCHECKED_CAST")
                return e as T
            } else {
                throw AssertionError("Expected exception ${exceptionClass.simpleName} but got ${e::class.simpleName}: ${e.message}")
            }
        }
    }
}

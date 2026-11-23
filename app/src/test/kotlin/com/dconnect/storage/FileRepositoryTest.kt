package com.dconnect.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream

@RunWith(RobolectricTestRunner::class)
class FileRepositoryTest {
    @Test
    fun `FileRepository saveFile should store file with correct metadata`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appIdManager = AppIdManager(context)
        val fileRepository = FileRepository(context, appIdManager)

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

        // Verify file is in visible files list
        val visibleFiles = fileRepository.getVisibleFiles()
        assertTrue(visibleFiles.any { it.id == savedId })

        // Clean up
        fileRepository.hideFile(savedId)
    }

    @Test
    fun `FileRepository should handle empty filename`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appIdManager = AppIdManager(context)
        val fileRepository = FileRepository(context, appIdManager)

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
        assertTrue({ metadata!!.name.isNotBlank() }, "Empty filename should be sanitized to non-empty name")

        // Clean up
        fileRepository.hideFile(savedId)

        appIdManager.resetId()
    }
}

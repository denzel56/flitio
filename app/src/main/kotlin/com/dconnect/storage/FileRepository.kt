package com.dconnect.storage

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

class FileRepository(
    private val context: Context,
    private val appIdManager: AppIdManager,
) {
    companion object {
        private const val PREFS_NAME = "file_metadata"
        private const val KEY_FILES_LIST = "files_list"
        private const val FILES_SEPARATOR = ","
        private const val MAX_FILENAME_LENGTH = 255
        private const val DISK_NAME_PREFIX = "__"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val contentResolver: ContentResolver = context.contentResolver

    /**
     * Save a file to the device's Downloads/dconnect directory.
     * Returns the unique file ID.
     */
    fun saveFile(
        fileName: String,
        contentLength: Long,
        inputStream: () -> java.io.InputStream,
    ): String {
        val sanitizedName = sanitizeFileName(fileName)
        val id = generateUniqueId()
        val diskFileName = "$id$DISK_NAME_PREFIX$sanitizedName"
        val fileUri =
            insertFileToMediaStore(
                displayName = sanitizedName,
                diskFileName = diskFileName,
                size = contentLength,
            ) ?: throw FileSaveException.FileInsertFailed("Failed to insert file into MediaStore")

        try {
            writeFileContent(fileUri, contentLength, inputStream)
            addFileToMetadata(id, sanitizedName, contentLength)
            return id
        } catch (e: Exception) {
            deleteFileFromMetadata(id)
            deleteFileFromMediaStore(fileUri)
            throw when (e) {
                is FileSaveException -> e
                else -> FileSaveException.WriteFailed(e.message ?: "Unknown write error", e)
            }
        }
    }

    /**
     * Get file metadata by ID.
     */
    fun getFileMetadata(id: String): FileMetadata? {
        val metadataJson = prefs.getString(buildFileKey(id), null) ?: return null
        return try {
            FileMetadata.fromJson(metadataJson)
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Get list of all active (not hidden) file IDs.
     */
    fun getActiveFilesList(): List<String> {
        val filesString = prefs.getString(KEY_FILES_LIST, null) ?: return emptyList()
        return filesString.split(FILES_SEPARATOR).filter { it.isNotEmpty() }
    }

    /**
     * Get file URI by ID for reading.
     */
    fun getFileUri(id: String): Uri? {
        val metadata = getFileMetadata(id) ?: return null
        return getFileUri(metadata)
    }

    /**
     * Hide file from list (mark as deleted without deleting from disk).
     */
    fun hideFile(id: String): Boolean {
        return synchronized(metadataLock) {
            val metadata = getFileMetadata(id) ?: return false
            deleteFileFromMetadata(id)
            true
        }
    }

    /**
     * Check if file is hidden (marked as deleted).
     */
    fun isFileHidden(id: String): Boolean = getFileMetadata(id) == null && getActiveFilesList().contains(id)

    /**
     * Get all files that are visible (not hidden) with their metadata.
     */
    fun getVisibleFiles(): List<FileMetadata> =
        getActiveFilesList().mapNotNull { id ->
            getFileMetadata(id).takeIf { it != null && !isFileHidden(id) }
        }

    /**
     * Sanitize filename: remove invalid characters, limit length, prevent directory traversal.
     */
    private fun sanitizeFileName(originalName: String): String {
        if (originalName.isBlank()) {
            return "unnamed_file"
        }

        // Remove path separators
        var sanitized = originalName.replace("[/\\\\]".toRegex(), "_")

        // Remove or replace invalid characters for Android filesystem
        val invalidChars = listOf('<', '>', ':', '"', '|', '?', '*', '\n', '\r', '\t')
        for (ch in invalidChars) {
            sanitized = sanitized.replace(ch, '_')
        }

        // URL encode to handle special characters safely
        var encoded = URLEncoder.encode(sanitized, StandardCharsets.UTF_8.toString())
        encoded = encoded.replace("+", "_")
        encoded = encoded.replace("%", "_")

        // Ensure filename is not empty and has reasonable length
        val trimmed = encoded.trim()
        return if (trimmed.isEmpty()) "file" else trimmed.take(MAX_FILENAME_LENGTH)
    }

    /**
     * Generate a unique file ID.
     */
    private fun generateUniqueId(): String = appIdManager.idValue

    /**
     * Insert file into MediaStore Downloads directory.
     */
    private fun insertFileToMediaStore(
        displayName: String,
        diskFileName: String,
        size: Long,
    ): Uri? {
        val values =
            android.content.ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.DATA, getFilePath(diskFileName))
                put(MediaStore.Downloads.SIZE, size)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, "Downloads/dconnect")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

        return try {
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.update(uri, values.apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
            uri
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Write file content to MediaStore.
     */
    private fun writeFileContent(
        uri: Uri,
        contentLength: Long,
        inputStream: () -> java.io.InputStream,
    ) {
        contentResolver.openOutputStream(uri).use { outputStream ->
            if (outputStream == null) {
                throw FileSaveException.WriteFailed("Failed to open output stream")
            }

            inputStream().use { inputStream ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                var totalBytesRead = 0L

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    outputStream.write(buffer, 0, bytesRead)
                    totalBytesRead += bytesRead

                    // Enforce 2 GiB limit
                    if (totalBytesRead > 2L * 1024 * 1024 * 1024) {
                        throw FileSaveException.FileTooLarge("File exceeds 2 GiB limit")
                    }
                }

                outputStream.flush()
            }
        }
    }

    /**
     * Get full file path for a disk filename.
     */
    private fun getFilePath(diskFileName: String): String =
        Environment.getExternalStorageDirectory().absolutePath + "/Downloads/dconnect/" + diskFileName

    /**
     * Get file URI from metadata.
     */
    private fun getFileUri(metadata: FileMetadata): Uri {
        val contentUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val selection = "${MediaStore.Downloads._ID} = ?"
        val selectionArgs = arrayOf(metadata.id)

        return contentResolver
            .query(
                contentUri,
                arrayOf(MediaStore.Downloads._ID),
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID))
                    android.content.ContentUris.withAppendedId(contentUri, id)
                } else {
                    throw FileNotFoundException("File not found in MediaStore")
                }
            } ?: throw FileNotFoundException("Failed to query file URI")
    }

    /**
     * Add file to metadata storage.
     */
    private fun addFileToMetadata(
        id: String,
        name: String,
        size: Long,
    ) {
        synchronized(metadataLock) {
            val filesString = prefs.getString(KEY_FILES_LIST, "") ?: ""
            val updatedFilesList =
                if (filesString.isEmpty()) {
                    id
                } else {
                    "$filesString$FILES_SEPARATOR$id"
                }

            prefs
                .edit()
                .apply {
                    putString(KEY_FILES_LIST, updatedFilesList)
                    putString(buildFileKey(id), buildFileMetadataJsonSimple(id, name, size))
                }.apply()
        }
    }

    /**
     * Delete file from metadata storage (for hiding).
     */
    private fun deleteFileFromMetadata(id: String) {
        synchronized(metadataLock) {
            val filesString = prefs.getString(KEY_FILES_LIST, "") ?: ""
            val updatedFilesList =
                filesString
                    .split(FILES_SEPARATOR)
                    .filter { it.isNotEmpty() && it != id }
                    .joinToString(FILES_SEPARATOR)

            prefs
                .edit()
                .apply {
                    putString(KEY_FILES_LIST, updatedFilesList)
                    remove(buildFileKey(id))
                }.apply()
        }
    }

    /**
     * Delete file from MediaStore (for cleanup on failure).
     */
    private fun deleteFileFromMediaStore(uri: Uri) {
        try {
            contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
        }
    }

    /**
     * Build file key for SharedPreferences.
     */
    private fun buildFileKey(id: String): String = "file_$id"

    /**
     * Build file metadata JSON string - simpler version.
     */
    private fun buildFileMetadataJsonSimple(
        id: String,
        name: String,
        size: Long,
    ): String {
        val json = """{"id":"$id","name":"$name","size":$size}"""
        return json
    }

    /**
     * Exception hierarchy for file repository operations.
     */
    sealed class FileSaveException(
        message: String,
        cause: Throwable? = null,
    ) : RuntimeException(message, cause) {
        class FileInsertFailed(
            message: String,
            cause: Throwable? = null,
        ) : FileSaveException(message, cause)

        class WriteFailed(
            message: String,
            cause: Throwable? = null,
        ) : FileSaveException(message, cause)

        class FileTooLarge(
            message: String,
            cause: Throwable? = null,
        ) : FileSaveException(message, cause)
    }

    /**
     * Data class for file metadata.
     */
    data class FileMetadata(
        val id: String,
        val name: String,
        val size: Long,
    ) {
        companion object {
            fun fromJson(json: String): FileMetadata? {
                try {
                    val idStart = json.indexOf("\"id\":\"") + 6
                    val idEnd = json.indexOf('"', idStart)
                    val nameStart = json.indexOf("\"name\":\"") + 7
                    val nameEnd = json.indexOf('"', nameStart)
                    val sizeStart = json.indexOf("\"size\":") + 7

                    if (idStart == -1 || nameStart == -1 || sizeStart == -1) {
                        return null
                    }

                    val id = json.substring(idStart, idEnd)
                    val name = json.substring(nameStart, nameEnd)
                    val size = json.substring(sizeStart).toLong()

                    return FileMetadata(id, name, size)
                } catch (e: Exception) {
                    return null
                }
            }
        }
    }

    private val metadataLock = Any()
}

/**
 * Exception hierarchy for server operations.
 */
sealed class ServerException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause) {
    class FileNotFound(
        message: String,
    ) : ServerException(message)

    class FileTooLarge(
        message: String,
    ) : ServerException(message)

    class InvalidFileName(
        message: String,
    ) : ServerException(message)
}

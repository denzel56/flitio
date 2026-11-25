package com.dconnect.storage

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.FileNotFoundException
import java.util.UUID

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
        private const val MAX_FILE_SIZE = 2L * 1024 * 1024 * 1024 // 2 GiB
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
        // Validate file size before any operations
        if (contentLength > MAX_FILE_SIZE) {
            throw FileSaveException.FileTooLarge("File exceeds $MAX_FILE_SIZE bytes limit")
        }

        val sanitizedName = sanitizeFileName(fileName)
        val id = generateUniqueId()
        val diskFileName = "$id$DISK_NAME_PREFIX$sanitizedName"

        // Check for name collision before inserting
        if (isDisplayNameExistsInDirectory(sanitizedName)) {
            throw FileSaveException.InvalidFileName("File with name '$sanitizedName' already exists in directory")
        }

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
            deleteFileFromMediaStore(fileUri)
            deleteFileFromMetadata(id)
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
     * Check if a display name already exists in the Downloads/dconnect directory.
     */
    private fun isDisplayNameExistsInDirectory(displayName: String): Boolean {
        val contentUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val selection = "${MediaStore.Downloads.RELATIVE_PATH} LIKE ? AND ${MediaStore.Downloads.DISPLAY_NAME} = ?"
        val selectionArgs = arrayOf("Downloads/dconnect%", displayName)

        return contentResolver
            .query(
                contentUri,
                arrayOf(MediaStore.Downloads._ID),
                selection,
                selectionArgs,
                null,
            )?.use { cursor ->
                cursor.count > 0
            } ?: false
    }

    /**
     * Generate a unique file ID.
     */
    private fun generateUniqueId(): String = UUID.randomUUID().toString()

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
                put(MediaStore.Downloads.RELATIVE_PATH, "Downloads/dconnect")
                put(MediaStore.Downloads.SIZE, size)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

        return try {
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                // Mark as complete after writing content
                contentResolver.update(uri, values.apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            }
            uri
        } catch (e: Exception) {
            android.util.Log.w("FileRepository", "Failed to insert file into MediaStore", e)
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

                    // Enforce 2 GiB limit (redundant but safe)
                    if (totalBytesRead > MAX_FILE_SIZE) {
                        throw FileSaveException.FileTooLarge("File exceeds $MAX_FILE_SIZE bytes limit")
                    }
                }

                outputStream.flush()
            }
        }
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
            updateFileHiddenFlag(id, true)
            true
        }
    }

    /**
     * Show file (make visible).
     */
    fun showFile(id: String): Boolean {
        return synchronized(metadataLock) {
            val metadata = getFileMetadata(id) ?: return false
            updateFileHiddenFlag(id, false)
            true
        }
    }

    /**
     * Check if file is hidden (marked as deleted).
     */
    fun isFileHidden(id: String): Boolean = getFileMetadata(id)?.hidden == true

    /**
     * Get all files that are visible (not hidden) with their metadata.
     */
    fun getVisibleFiles(): List<FileMetadata> {
        synchronized(metadataLock) {
            return getActiveFilesList().mapNotNull { id ->
                getFileMetadata(id).takeIf { it != null && !it.hidden }
            }
        }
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

        // Ensure filename is not empty and has reasonable length
        val trimmed = sanitized.trim()
        if (trimmed.isEmpty()) {
            return "file"
        }

        // Preserve extension and limit total length
        val nameWithExtension =
            if (trimmed.contains('.')) {
                val (name, extension) = trimmed.split('.', limit = 2)
                val namePart = name.take(MAX_FILENAME_LENGTH - extension.length - 1)
                "$namePart.$extension"
            } else {
                trimmed.take(MAX_FILENAME_LENGTH)
            }

        return nameWithExtension
    }

    /**
     * Update hidden flag for a file in metadata.
     */
    private fun updateFileHiddenFlag(
        id: String,
        hidden: Boolean,
    ) {
        val metadataJson = prefs.getString(buildFileKey(id), null) ?: return
        val jsonObject = org.json.JSONObject(metadataJson)
        jsonObject.put("hidden", hidden)

        prefs
            .edit()
            .putString(buildFileKey(id), jsonObject.toString())
            .commit()
    }

    /**
     * Get file URI from metadata.
     */
    private fun getFileUri(metadata: FileMetadata): Uri {
        val contentUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.SIZE} = ?"
        val selectionArgs = arrayOf(metadata.name, metadata.size.toString())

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
                .putString(KEY_FILES_LIST, updatedFilesList)
                .putString(buildFileKey(id), buildFileMetadataJsonSimple(id, name, size))
                .commit()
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
                .putString(KEY_FILES_LIST, updatedFilesList)
                .remove(buildFileKey(id))
                .commit()
        }
    }

    /**
     * Delete file from MediaStore (for cleanup on failure).
     */
    private fun deleteFileFromMediaStore(uri: Uri) {
        try {
            contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
            android.util.Log.w("FileRepository", "Failed to delete file from MediaStore", e)
        }
    }

    /**
     * Build file key for SharedPreferences.
     */
    private fun buildFileKey(id: String): String = "file_$id"

    /**
     * Build file metadata JSON string.
     */
    private fun buildFileMetadataJsonSimple(
        id: String,
        name: String,
        size: Long,
    ): String {
        val jsonObject =
            JSONObject().apply {
                put("id", id)
                put("name", name)
                put("size", size)
            }
        return jsonObject.toString()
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

        class InvalidFileName(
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
        val hidden: Boolean = false,
    ) {
        companion object {
            fun fromJson(json: String): FileMetadata? {
                try {
                    val jsonObject = org.json.JSONObject(json)
                    val id = jsonObject.getString("id")
                    val name = jsonObject.getString("name")
                    val size = jsonObject.getLong("size")
                    val hidden = jsonObject.optBoolean("hidden", false)

                    return FileMetadata(id, name, size, hidden)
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
 * Note: FileSaveException hierarchy should be used instead for file-related errors.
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

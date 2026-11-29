package com.dconnect.storage

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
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
        private const val SUFFIX_RESERVE = 8 // room for the " (999)" collision suffix
        private const val DIRECTORY_LIKE_PATTERN = "Downloads/dconnect%"

        /**
         * Sanitize filename: remove invalid characters, limit length, prevent directory traversal.
         * The result is the user-visible part of the disk name, so the caller passes a maxLength
         * that already accounts for the "<id>__" prefix and a possible collision suffix.
         */
        internal fun sanitizeFileName(
            originalName: String,
            maxLength: Int = MAX_FILENAME_LENGTH,
        ): String {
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
                    val lastDotIndex = trimmed.lastIndexOf('.')
                    val name = trimmed.substring(0, lastDotIndex)
                    val extension = trimmed.substring(lastDotIndex + 1)
                    val maxNameLength = maxLength - extension.length - 1
                    val namePart = if (maxNameLength > 0) name.take(maxNameLength) else ""
                    if (namePart.isNotEmpty() && extension.isNotEmpty()) {
                        "$namePart.$extension"
                    } else {
                        "unnamed_file"
                    }
                } else {
                    trimmed.take(maxLength)
                }

            return nameWithExtension
        }

        /**
         * Insert " (n)" before the file extension: "report.pdf" → "report (1).pdf".
         */
        internal fun withSuffix(
            name: String,
            n: Int,
        ): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) {
                "${name.substring(0, dot)} ($n)${name.substring(dot)}"
            } else {
                "$name ($n)"
            }
        }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val contentResolver: ContentResolver = context.contentResolver

    private val metadataLock = Any()

    /**
     * Save a file to the device's Downloads/dconnect directory.
     * Returns the unique file ID.
     */
    fun saveFile(
        fileName: String,
        contentLength: Long,
        inputStream: () -> java.io.InputStream,
    ): String {
        // Validate file size before any operations — the caller can answer 413
        // without touching MediaStore at all.
        if (contentLength > MAX_FILE_SIZE) {
            throw FileSaveException.FileTooLarge("File exceeds $MAX_FILE_SIZE bytes limit")
        }

        val id = generateUniqueId()

        // Disk name is "<id>__<sanitized-name>" (spec #4): reserve room for the id prefix,
        // the separator and a possible " (N)" collision suffix so the total stays ≤ 255.
        val nameLimit = MAX_FILENAME_LENGTH - id.length - DISK_NAME_PREFIX.length - SUFFIX_RESERVE
        val sanitizedName = sanitizeFileName(fileName, nameLimit)

        // On collision add (1), (2)… instead of silently overwriting (spec #4)
        val displayName = findUniqueDisplayName(sanitizedName)
        val diskName = "$id$DISK_NAME_PREFIX$displayName"

        // Insert as IS_PENDING=1, write the content, then clear the flag (Android docs:
        // only the owner sees a pending file, the flag must be cleared after writing).
        val (fileUri, mediaStoreId) = insertPending(diskName = diskName, size = contentLength)
        if (fileUri == null) {
            throw FileSaveException.FileInsertFailed("Failed to insert file into MediaStore")
        }

        try {
            writeFileContent(fileUri, contentLength, inputStream)
            markComplete(fileUri)
            addFileToMetadata(id, displayName, contentLength, mediaStoreId)
            return id
        } catch (e: Exception) {
            // Clean up the partially written pending file; no metadata is recorded.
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
     * Check if a display name is already taken by a file known to the repository
     * (hidden files count: their file still exists on disk).
     *
     * MediaStore cannot be queried by the user-visible name here: on disk every file is
     * stored as "<id>__<name>", so DISPLAY_NAME never equals the display name. The
     * repository's own metadata is the authoritative list of names in use.
     */
    private fun isDisplayNameTaken(displayName: String): Boolean =
        getActiveFilesList().any { id ->
            getFileMetadata(id)?.name == displayName
        }

    /**
     * Find a unique display name by appending a " (1)", " (2)"… suffix on collision.
     */
    private fun findUniqueDisplayName(baseName: String): String {
        if (!isDisplayNameTaken(baseName)) {
            return baseName
        }

        for (n in 1..999) {
            val candidate = withSuffix(baseName, n)
            if (!isDisplayNameTaken(candidate)) {
                return candidate
            }
        }

        throw FileSaveException.InvalidFileName("Unable to generate unique name for '$baseName' after 999 attempts")
    }

    /**
     * Generate a unique file ID.
     */
    private fun generateUniqueId(): String = UUID.randomUUID().toString()

    /**
     * Insert file into MediaStore Downloads directory in pending state (IS_PENDING=1).
     * Returns the content URI and the MediaStore _ID parsed from it.
     */
    private fun insertPending(
        diskName: String,
        size: Long,
    ): Pair<Uri?, Long> {
        val values =
            android.content.ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, diskName)
                put(MediaStore.Downloads.RELATIVE_PATH, "Downloads/dconnect")
                put(MediaStore.Downloads.SIZE, size)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

        return try {
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            val mediaStoreId =
                if (uri != null) {
                    ContentUris.parseId(uri)
                } else {
                    -1L
                }
            Pair(uri, mediaStoreId)
        } catch (e: Exception) {
            android.util.Log.w("FileRepository", "Failed to insert pending file into MediaStore", e)
            Pair(null, -1L)
        }
    }

    /**
     * Mark file as complete in MediaStore (IS_PENDING=0). Only call after the content
     * has been fully written, otherwise other apps can see an empty file.
     */
    private fun markComplete(uri: Uri) {
        val values =
            android.content.ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }

        try {
            contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            android.util.Log.w("FileRepository", "Failed to mark file as complete", e)
        }
    }

    /**
     * Write file content to MediaStore. Streams in 8 KB chunks and enforces the 2 GiB
     * limit before the bytes reach the disk.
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
                    // Enforce 2 GiB limit before the chunk is written
                    if (totalBytesRead + bytesRead > MAX_FILE_SIZE) {
                        throw FileSaveException.FileTooLarge("File exceeds $MAX_FILE_SIZE bytes limit")
                    }

                    outputStream.write(buffer, 0, bytesRead)
                    totalBytesRead += bytesRead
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
        return getFileUriById(metadata)
    }

    /**
     * Get file URI using the stored MediaStore _ID (never by name+size: after repeated
     * uploads of equal-sized files that query can return a foreign file).
     */
    private fun getFileUriById(metadata: FileMetadata): Uri {
        val contentUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        return ContentUris.withAppendedId(contentUri, metadata.mediaStoreId)
    }

    /**
     * Hide file from list (mark as deleted without deleting from disk).
     */
    fun hideFile(id: String): Boolean {
        return synchronized(metadataLock) {
            if (getFileMetadata(id) == null) {
                return false
            }
            updateFileHiddenFlag(id, true)
            true
        }
    }

    /**
     * Show file (make visible).
     */
    fun showFile(id: String): Boolean {
        return synchronized(metadataLock) {
            if (getFileMetadata(id) == null) {
                return false
            }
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
     *
     * Files deleted by the user in a file manager disappear from the list without
     * crashes (FR-3b.5): their MediaStore row is gone, so they are filtered out here.
     */
    fun getVisibleFiles(): List<FileMetadata> {
        synchronized(metadataLock) {
            val existingIds = queryExistingIdsInDirectory()
            return getActiveFilesList().mapNotNull { id ->
                getFileMetadata(id)?.takeIf { metadata ->
                    !metadata.hidden && (existingIds == null || metadata.mediaStoreId in existingIds)
                }
            }
        }
    }

    /**
     * Query MediaStore for _IDs of the files currently present in Downloads/dconnect.
     * Returns null when the query itself fails, so callers skip the existence filter
     * instead of dropping the whole list on a transient error.
     */
    private fun queryExistingIdsInDirectory(): Set<Long>? =
        try {
            contentResolver
                .query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID),
                    "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                    arrayOf(DIRECTORY_LIKE_PATTERN),
                    null,
                )?.use { cursor ->
                    val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                    val ids = mutableSetOf<Long>()
                    while (cursor.moveToNext()) {
                        ids.add(cursor.getLong(idColumn))
                    }
                    ids
                }
        } catch (e: Exception) {
            android.util.Log.w("FileRepository", "Failed to list Downloads/dconnect contents", e)
            null
        }

    /**
     * Stage a file for sending to the browser (spec #4: outgoing = a copy from an
     * OpenDocument URI into cacheDir/outgoing/). Streaming copy with the same 2 GiB limit.
     * Returns the staged copy; it lives in the app cache only and is never added to the
     * visible files list.
     */
    fun stageOutgoing(
        source: Uri,
        displayName: String,
    ): File {
        val id = generateUniqueId()
        val nameLimit = MAX_FILENAME_LENGTH - id.length - DISK_NAME_PREFIX.length
        val name = sanitizeFileName(displayName, nameLimit)
        val dir = File(context.cacheDir, "outgoing").apply { mkdirs() }
        val target = File(dir, "$id$DISK_NAME_PREFIX$name")

        val input =
            contentResolver.openInputStream(source)
                ?: throw FileSaveException.WriteFailed("Cannot open source URI: $source")

        try {
            input.use { src ->
                target.outputStream().use { dst ->
                    val buffer = ByteArray(8192)
                    var totalBytesRead = 0L
                    var bytesRead: Int

                    while (src.read(buffer).also { bytesRead = it } != -1) {
                        if (totalBytesRead + bytesRead > MAX_FILE_SIZE) {
                            throw FileSaveException.FileTooLarge("File exceeds $MAX_FILE_SIZE bytes limit")
                        }
                        dst.write(buffer, 0, bytesRead)
                        totalBytesRead += bytesRead
                    }

                    dst.flush()
                }
            }
        } catch (e: Exception) {
            // Remove our own partial cache copy — not a user file.
            target.delete()
            throw when (e) {
                is FileSaveException -> e
                else -> FileSaveException.WriteFailed(e.message ?: "Unknown write error", e)
            }
        }

        return target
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
     * Add file to metadata storage.
     */
    private fun addFileToMetadata(
        id: String,
        name: String,
        size: Long,
        mediaStoreId: Long,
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
                .putString(buildFileKey(id), buildFileMetadataJsonSimple(id, name, size, mediaStoreId))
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
     * Delete the pending MediaStore row of a file that failed to write.
     * Only used for cleanup of our own incomplete insert — there is no API for
     * deleting user files (FR-3b.4/3b.6).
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
        mediaStoreId: Long,
    ): String {
        val jsonObject =
            JSONObject().apply {
                put("id", id)
                put("name", name)
                put("size", size)
                put("mediaStoreId", mediaStoreId)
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
        val mediaStoreId: Long = -1L,
    ) {
        companion object {
            fun fromJson(json: String): FileMetadata? {
                try {
                    val jsonObject = org.json.JSONObject(json)
                    val id = jsonObject.getString("id")
                    val name = jsonObject.getString("name")
                    val size = jsonObject.getLong("size")
                    val hidden = jsonObject.optBoolean("hidden", false)
                    val mediaStoreId = jsonObject.optLong("mediaStoreId", -1L)

                    return FileMetadata(id, name, size, hidden, mediaStoreId)
                } catch (e: Exception) {
                    return null
                }
            }
        }
    }
}

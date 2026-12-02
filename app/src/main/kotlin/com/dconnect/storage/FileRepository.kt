package com.dconnect.storage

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
    private val storage: FileStorage = MediaStoreFileStorage(context),
) {
    companion object {
        private const val PREFS_NAME = "file_metadata"
        private const val KEY_FILES_LIST = "files_list"
        private const val FILES_SEPARATOR = ","
        private const val MAX_FILENAME_LENGTH = 255
        private const val DISK_NAME_PREFIX = "__"

        /** Hard per-file limit (spec #1): 2 GiB. */
        internal const val MAX_FILE_SIZE = 2L * 1024 * 1024 * 1024 // 2 GiB
        private const val SUFFIX_RESERVE = 8 // room for the " (999)" collision suffix
        private const val COPY_BUFFER_SIZE = 8192
        private const val NO_MEDIA_STORE_ID = -1L
        private const val DIRECTORY_RELATIVE_PATH = "Downloads/dconnect"
        private const val DIRECTORY_LIKE_PATTERN = "Downloads/dconnect%"

        /** [FileMetadata.direction] for files received from the browser (spec #1, incoming[]). */
        const val DIRECTION_INCOMING = "incoming"

        /** [FileMetadata.direction] for files staged for the browser (spec #1, outgoing[]). */
        const val DIRECTION_OUTGOING = "outgoing"

        /** Fallback MIME type when the extension is unknown (spec #1). */
        const val DEFAULT_MIME = "application/octet-stream"

        /**
         * Spec #1 id contract: 6–32 lowercase hex chars, enforced by
         * `GET/DELETE /files/{id}`. Also applied in [getVisibleFiles]: records
         * written before #11 stored a dashed UUID (36 chars with `-`), which can
         * never pass the regex — such ids are dropped from the list instead of
         * being handed out with a `url` that 404s (PR #23 review).
         */
        internal val FILE_ID_PATTERN = Regex("^[a-f0-9]{6,32}$")

        /** Extension → MIME map used when saving; responses read the stored value. */
        private val MIME_BY_EXTENSION =
            mapOf(
                "txt" to "text/plain",
                "md" to "text/markdown",
                "html" to "text/html",
                "htm" to "text/html",
                "css" to "text/css",
                "js" to "text/javascript",
                "json" to "application/json",
                "xml" to "application/xml",
                "pdf" to "application/pdf",
                "csv" to "text/csv",
                "png" to "image/png",
                "jpg" to "image/jpeg",
                "jpeg" to "image/jpeg",
                "gif" to "image/gif",
                "webp" to "image/webp",
                "svg" to "image/svg+xml",
                "ico" to "image/x-icon",
                "bmp" to "image/bmp",
                "heic" to "image/heic",
                "mp3" to "audio/mpeg",
                "wav" to "audio/wav",
                "ogg" to "audio/ogg",
                "m4a" to "audio/mp4",
                "mp4" to "video/mp4",
                "mkv" to "video/x-matroska",
                "mov" to "video/quicktime",
                "avi" to "video/x-msvideo",
                "zip" to "application/zip",
                "gz" to "application/gzip",
                "tar" to "application/x-tar",
                "7z" to "application/x-7z-compressed",
                "rar" to "application/vnd.rar",
                "apk" to "application/vnd.android.package-archive",
                "doc" to "application/msword",
                "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "xls" to "application/vnd.ms-excel",
                "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "ppt" to "application/vnd.ms-powerpoint",
                "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "woff" to "font/woff",
                "woff2" to "font/woff2",
                "ttf" to "font/ttf",
                "wasm" to "application/wasm",
            )

        /**
         * Best-effort MIME type from the file extension, [DEFAULT_MIME] when unknown.
         * Stored in metadata at save time so `GET /files` and `GET /files/{id}`
         * answer from metadata (spec #1: "Content-Type из метаданных"), not by
         * re-guessing at response time.
         */
        internal fun guessMime(fileName: String): String {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return MIME_BY_EXTENSION[ext] ?: DEFAULT_MIME
        }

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

    private val metadataLock = Any()

    /**
     * Save a file to the device's Downloads/dconnect directory.
     * Returns the unique file ID.
     *
     * @param contentLength declared size of the file in bytes, or null when the caller
     *   cannot know it upfront (a streamed HTTP upload only learns the exact size while
     *   writing). A declared size above [maxBytes] is rejected before any store access.
     * @param maxBytes per-file limit; the streaming copy enforces it on the actual bytes.
     */
    fun saveFile(
        fileName: String,
        contentLength: Long?,
        inputStream: () -> java.io.InputStream,
        maxBytes: Long = MAX_FILE_SIZE,
        mime: String? = null,
    ): String {
        // Validate the declared size before any operations — the caller can answer 413
        // without touching MediaStore at all. Unknown size (null) is enforced while streaming.
        if (contentLength != null && contentLength > maxBytes) {
            throw FileSaveException.FileTooLarge("File exceeds $maxBytes bytes limit")
        }

        val id = generateUniqueId()

        // Disk name is "<id>__<sanitized-name>" (spec #4): reserve room for the id prefix,
        // the separator and a possible " (N)" collision suffix so the total stays ≤ 255.
        val nameLimit = MAX_FILENAME_LENGTH - id.length - DISK_NAME_PREFIX.length - SUFFIX_RESERVE
        val sanitizedName = sanitizeFileName(fileName, nameLimit)

        // On collision add (1), (2)… instead of silently overwriting (spec #4).
        // liveIds: one existence query per saveFile — only rows that still exist
        // reserve their names, so a file deleted by the user in a file manager
        // frees its name again (PR #21 review).
        val liveIds = storage.existingIdsInDirectory(DIRECTORY_LIKE_PATTERN)
        val displayName = findUniqueDisplayName(sanitizedName, liveIds)
        val diskName = "$id$DISK_NAME_PREFIX$displayName"

        // Insert as IS_PENDING=1, write the content, then clear the flag (Android docs:
        // only the owner sees a pending file, the flag must be cleared after writing).
        // SIZE can only be an estimate here — the real size arrives with the streaming
        // write and is published in markComplete below.
        val stored =
            storage.insertPending(
                displayName = diskName,
                relativePath = DIRECTORY_RELATIVE_PATH,
                size = contentLength ?: 0L,
            ) ?: throw FileSaveException.FileInsertFailed("Failed to insert file into MediaStore")

        try {
            val actualSize = writeFileContent(stored.uri, inputStream, maxBytes)
            storage.markComplete(stored.uri, actualSize)
            addFileToMetadata(
                id = id,
                name = displayName,
                size = actualSize,
                mediaStoreId = stored.mediaStoreId,
                direction = DIRECTION_INCOMING,
                mime = mime?.takeIf { it.isNotBlank() } ?: guessMime(displayName),
                createdAt = System.currentTimeMillis(),
                cachePath = null,
            )
            return id
        } catch (e: Exception) {
            // Clean up the partially written pending file; no metadata is recorded.
            // The only delete call in the codebase: the row was inserted by us seconds
            // ago and is still incomplete — never a user file (FR-3b.4/FR-3b.6).
            storage.delete(stored.uri)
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
     * Check if a display name is already taken by a file whose MediaStore row still
     * exists (hidden files count: their file is still on disk; manually deleted ones
     * free their name). [liveIds] == null (existence query failed) conservatively
     * treats every known name as taken.
     *
     * MediaStore cannot be queried by the user-visible name here: on disk every file is
     * stored as "<id>__<name>", so DISPLAY_NAME never equals the display name. The
     * repository's own metadata is the authoritative list of names in use.
     */
    private fun isDisplayNameTaken(
        displayName: String,
        liveIds: Set<Long>?,
    ): Boolean =
        getActiveFilesList().any { id ->
            val meta = getFileMetadata(id) ?: return@any false
            meta.name == displayName && (liveIds == null || meta.mediaStoreId in liveIds)
        }

    /**
     * Find a unique display name by appending a " (1)", " (2)"… suffix on collision.
     */
    private fun findUniqueDisplayName(
        baseName: String,
        liveIds: Set<Long>?,
    ): String {
        if (!isDisplayNameTaken(baseName, liveIds)) {
            return baseName
        }

        for (n in 1..999) {
            val candidate = withSuffix(baseName, n)
            if (!isDisplayNameTaken(candidate, liveIds)) {
                return candidate
            }
        }

        throw FileSaveException.InvalidFileName("Unable to generate unique name for '$baseName' after 999 attempts")
    }

    /**
     * Generate a unique file ID: UUID without dashes — 32 lowercase hex chars.
     * Matches the spec #1 validation regex [FILE_ID_PATTERN] enforced by
     * `GET/DELETE /files/{id}` (issue #11), so every `url` handed out by
     * `POST /upload` stays fetchable. Dashed legacy UUIDs no longer validate and
     * are filtered out of [getVisibleFiles] (pre-release data only).
     */
    private fun generateUniqueId(): String = UUID.randomUUID().toString().replace("-", "")

    /**
     * Write file content to the store. Streams in 8 KB chunks and enforces [maxBytes]
     * before the bytes reach the disk. Returns the number of bytes actually written —
     * the authoritative size for metadata and MediaStore.
     */
    private fun writeFileContent(
        uri: Uri,
        inputStream: () -> java.io.InputStream,
        maxBytes: Long,
    ): Long =
        storage.openOutput(uri)?.use { outputStream ->
            inputStream().use { input ->
                copyWithLimit(input, outputStream, maxBytes)
            }
        } ?: throw FileSaveException.WriteFailed("Failed to open output stream")

    /**
     * Stream copy in 8 KB chunks, enforcing [maxBytes] before the bytes reach
     * the destination; flushes the output on success and returns the total copied.
     */
    private fun copyWithLimit(
        src: java.io.InputStream,
        dst: java.io.OutputStream,
        maxBytes: Long = MAX_FILE_SIZE,
    ): Long {
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var totalBytesRead = 0L
        var bytesRead: Int

        while (src.read(buffer).also { bytesRead = it } != -1) {
            // Enforce the limit before the chunk is written
            if (totalBytesRead + bytesRead > maxBytes) {
                throw FileSaveException.FileTooLarge("File exceeds $maxBytes bytes limit")
            }

            dst.write(buffer, 0, bytesRead)
            totalBytesRead += bytesRead
        }

        dst.flush()
        return totalBytesRead
    }

    /**
     * Get file URI by ID for reading.
     */
    fun getFileUri(id: String): Uri? {
        val metadata = getFileMetadata(id) ?: return null
        // Legacy records written before mediaStoreId existed store -1: there is no row
        // to point at, so report "not found" instead of handing out content://…/-1.
        if (metadata.mediaStoreId == NO_MEDIA_STORE_ID) return null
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
     * Incoming files deleted by the user in a file manager disappear from the list
     * without crashes (FR-3b.5): their MediaStore row is gone, so they are filtered
     * out here. Outgoing files are filtered by the existence of their cache copy —
     * a system cache cleanup drops them from the list the same way.
     */
    fun getVisibleFiles(): List<FileMetadata> {
        synchronized(metadataLock) {
            val existingIds = storage.existingIdsInDirectory(DIRECTORY_LIKE_PATTERN)
            return getActiveFilesList().mapNotNull { id ->
                // Legacy dashed UUIDs can never be fetched (FILE_ID_PATTERN) —
                // keeping them here would publish a `url` that answers 404.
                if (!FILE_ID_PATTERN.matches(id)) return@mapNotNull null
                val metadata = getFileMetadata(id) ?: return@mapNotNull null
                if (metadata.hidden) return@mapNotNull null
                val visible =
                    when (metadata.direction) {
                        DIRECTION_OUTGOING -> metadata.cachePath?.let { File(it).isFile } == true
                        else -> existingIds == null || metadata.mediaStoreId in existingIds
                    }
                metadata.takeIf { visible }
            }
        }
    }

    /**
     * Open a file for download (issue #11, `GET /files/{id}`): null when the id is
     * unknown, the file was hidden, or its bytes are gone (incoming row deleted in a
     * file manager, outgoing cache copy evicted). The stream itself is opened lazily
     * by [OpenedFile.openStream] so callers can validate existence before committing
     * response headers.
     */
    fun openFile(id: String): OpenedFile? {
        val metadata = getFileMetadata(id) ?: return null
        if (metadata.hidden) return null
        return when (metadata.direction) {
            DIRECTION_OUTGOING -> {
                val path = metadata.cachePath ?: return null
                val file = File(path)
                if (!file.isFile) return null
                OpenedFile(metadata, file.length(), { file.inputStream() })
            }

            else -> {
                if (metadata.mediaStoreId == NO_MEDIA_STORE_ID) return null
                val uri = getFileUriById(metadata)
                OpenedFile(metadata, metadata.size, { storage.openInput(uri) })
            }
        }
    }

    /** A resolvable download source: metadata + declared size + lazy stream opener. */
    class OpenedFile(
        val metadata: FileMetadata,
        val size: Long,
        private val streamOpener: () -> java.io.InputStream?,
    ) {
        /** Opens the content stream; null when the underlying file is gone. */
        fun openStream(): java.io.InputStream? =
            try {
                streamOpener()
            } catch (e: Exception) {
                null
            }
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
            storage.openInput(source)
                ?: throw FileSaveException.WriteFailed("Cannot open source URI: $source")

        try {
            input.use { src ->
                target.outputStream().use { dst ->
                    copyWithLimit(src, dst)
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

        // Register the staged copy so it appears in `GET /files` outgoing[]
        // (spec #1, FR-4.4). The cache file is the source of truth: if the
        // system clears the cache, the file drops out of the list on the next
        // visibility check, mirroring FR-3b.5 for incoming files.
        addFileToMetadata(
            id = id,
            name = name,
            size = target.length(),
            mediaStoreId = NO_MEDIA_STORE_ID,
            direction = DIRECTION_OUTGOING,
            mime = guessMime(name),
            createdAt = System.currentTimeMillis(),
            cachePath = target.absolutePath,
        )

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
        direction: String,
        mime: String,
        createdAt: Long,
        cachePath: String?,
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
                .putString(
                    buildFileKey(id),
                    buildFileMetadataJson(id, name, size, mediaStoreId, direction, mime, createdAt, cachePath),
                ).commit()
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
     * Build file key for SharedPreferences.
     */
    private fun buildFileKey(id: String): String = "file_$id"

    /**
     * Build file metadata JSON string. `cachePath` is omitted for incoming files.
     */
    private fun buildFileMetadataJson(
        id: String,
        name: String,
        size: Long,
        mediaStoreId: Long,
        direction: String,
        mime: String,
        createdAt: Long,
        cachePath: String?,
    ): String {
        val jsonObject =
            JSONObject().apply {
                put("id", id)
                put("name", name)
                put("size", size)
                put("mediaStoreId", mediaStoreId)
                put("direction", direction)
                put("mime", mime)
                put("createdAt", createdAt)
                if (cachePath != null) put("cachePath", cachePath)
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
        /** [DIRECTION_INCOMING] or [DIRECTION_OUTGOING]; defaults for pre-existing records. */
        val direction: String = DIRECTION_INCOMING,
        /** Epoch millis when the file was saved/staged; 0 for pre-existing records. */
        val createdAt: Long = 0L,
        /** Stored MIME type (spec #1); empty for pre-existing records → [DEFAULT_MIME]. */
        val mime: String = "",
        /** Absolute path of the staged cache copy; null for incoming files. */
        val cachePath: String? = null,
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
                    val direction = jsonObject.optString("direction", DIRECTION_INCOMING)
                    val createdAt = jsonObject.optLong("createdAt", 0L)
                    val mime = jsonObject.optString("mime", "")
                    val cachePath = jsonObject.optString("cachePath", "").ifEmpty { null }

                    return FileMetadata(id, name, size, hidden, mediaStoreId, direction, createdAt, mime, cachePath)
                } catch (e: Exception) {
                    return null
                }
            }
        }
    }
}

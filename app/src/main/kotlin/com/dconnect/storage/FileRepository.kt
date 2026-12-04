package com.dconnect.storage

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.File
import java.io.InputStream

/**
 * Facade over the file storage layer (issue #28 §4): the pre-split 705-line
 * class reduced to orchestration — mechanics live in [FileSaver] (save flows),
 * [MetadataStore] (records), [FileNames] (names), [MimeTypes], [StreamCopy]; the
 * nested types stay here so the public API and the tests are unchanged.
 * Invariants (spec #1): files in `Downloads/dconnect/` as `<id>__<sanitized-name>`;
 * `DELETE` only hides; the disk path never comes from a raw user name.
 */
class FileRepository(
    private val context: Context,
    private val appIdManager: AppIdManager,
    private val storage: FileStorage = MediaStoreFileStorage(context),
) : FileStore {
    companion object {
        internal const val MAX_FILE_SIZE = FileStore.MAX_FILE_SIZE
        const val DIRECTION_INCOMING = FileStore.DIRECTION_INCOMING
        const val DIRECTION_OUTGOING = FileStore.DIRECTION_OUTGOING
        const val DEFAULT_MIME = FileStore.DEFAULT_MIME

        /** See [FileStore.FILE_ID_PATTERN] (kept under the old name for callers). */
        internal val FILE_ID_PATTERN = FileStore.FILE_ID_PATTERN

        internal fun sanitizeFileName(
            originalName: String,
            maxLength: Int = FileNames.MAX_FILENAME_LENGTH,
        ): String = FileNames.sanitize(originalName, maxLength)

        internal fun withSuffix(
            name: String,
            n: Int,
        ): String = FileNames.withSuffix(name, n)
    }

    private val metadata = MetadataStore(context)

    private val saver = FileSaver(context, storage, metadata)

    /** Stream a file into `Downloads/dconnect/` — rules in [FileSaver.saveFile]. */
    override fun saveFile(
        fileName: String,
        contentLength: Long?,
        inputStream: () -> InputStream,
        maxBytes: Long,
        mime: String?,
    ): String = saver.saveFile(fileName, contentLength, inputStream, maxBytes, mime)

    /** Get file metadata by ID. */
    override fun getFileMetadata(id: String): FileMetadata? = metadata.get(id)

    /** Get list of all active (not hidden) file IDs. */
    fun getActiveFilesList(): List<String> = metadata.activeIds()

    /** Hide file from list (mark as deleted without deleting from disk, FR-3b.4). */
    override fun hideFile(id: String): Boolean = setHidden(id, hidden = true)

    /** Show file (make visible). */
    fun showFile(id: String): Boolean = setHidden(id, hidden = false)

    /** Check if file is hidden (marked as deleted). */
    fun isFileHidden(id: String): Boolean = getFileMetadata(id)?.hidden == true

    private fun setHidden(
        id: String,
        hidden: Boolean,
    ): Boolean =
        synchronized(metadata.lock) {
            if (metadata.get(id) == null) {
                return false
            }
            metadata.setHidden(id, hidden)
            true
        }

    /**
     * Visible (not hidden) files: incoming rows deleted in a file manager drop
     * out (FR-3b.5), outgoing ones when their cache copy is evicted; legacy dashed
     * UUIDs drop because they can never be fetched (FILE_ID_PATTERN).
     */
    override fun getVisibleFiles(): List<FileMetadata> {
        synchronized(metadata.lock) {
            val existingIds = storage.existingIdsInDirectory(DIRECTORY_LIKE_PATTERN)
            return metadata.activeIds().mapNotNull { id ->
                if (!FILE_ID_PATTERN.matches(id)) return@mapNotNull null
                val meta = metadata.get(id) ?: return@mapNotNull null
                if (meta.hidden) return@mapNotNull null
                val visible =
                    when (meta.direction) {
                        FileStore.DIRECTION_OUTGOING -> meta.cachePath?.let { File(it).isFile } == true
                        else -> existingIds == null || meta.mediaStoreId in existingIds
                    }
                meta.takeIf { visible }
            }
        }
    }

    /**
     * Open for download (`GET /files/{id}`): null for an unknown id, a hidden
     * file or gone bytes; the stream opens lazily via [OpenedFile.openStream].
     */
    override fun openFile(id: String): OpenedFile? {
        val meta = getFileMetadata(id) ?: return null
        if (meta.hidden) return null
        return when (meta.direction) {
            FileStore.DIRECTION_OUTGOING -> {
                val path = meta.cachePath ?: return null
                val file = File(path)
                if (!file.isFile) return null
                OpenedFile(meta, file.length(), { file.inputStream() })
            }

            else -> {
                if (meta.mediaStoreId == NO_MEDIA_STORE_ID) return null
                val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, meta.mediaStoreId)
                OpenedFile(meta, meta.size, { storage.openInput(uri) })
            }
        }
    }

    /** URI for reading: null for unknown ids and legacy records without a store
     *  row (`mediaStoreId` -1). Resolved by the stored MediaStore _ID — never by
     *  name+size: equal-sized uploads would otherwise resolve to a foreign file. */
    fun getFileUri(id: String): Uri? {
        val meta = getFileMetadata(id) ?: return null
        if (meta.mediaStoreId == NO_MEDIA_STORE_ID) return null
        return ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, meta.mediaStoreId)
    }

    /** Stage an outgoing copy for the browser (spec #4) — see [FileSaver.stageOutgoing]. */
    fun stageOutgoing(
        source: Uri,
        displayName: String,
    ): File = saver.stageOutgoing(source, displayName)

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
     * Repository failure: a [FileErrorCode] plus the cause — no text of its own
     * (issue #28 §4); [FileStoreException.code] feeds the single code → HTTP
     * mapping in `server/ApiResponses.kt`.
     */
    sealed class FileSaveException(
        code: FileErrorCode,
        cause: Throwable? = null,
    ) : FileStoreException(code, cause) {
        class FileInsertFailed : FileSaveException(FileErrorCode.FILE_INSERT_FAILED)

        class WriteFailed(
            cause: Throwable? = null,
        ) : FileSaveException(FileErrorCode.WRITE_FAILED, cause)

        class FileTooLarge(
            val limitBytes: Long,
        ) : FileSaveException(FileErrorCode.FILE_TOO_LARGE)

        class InvalidFileName : FileSaveException(FileErrorCode.INVALID_FILE_NAME)
    }

    /** Data class for file metadata (serialization in [FileMetadataJson]). */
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
            fun fromJson(json: String): FileMetadata? = FileMetadataJson.parse(json)
        }
    }
}

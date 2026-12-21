package com.flitio.storage

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Save flows of [FileRepository] (issue #28 §4): an incoming upload into
 * `MediaStore.Downloads` at `RELATIVE_PATH=Download/flitio/` (with an optional
 * subfolder, issue #44) and an outgoing copy into `cacheDir/outgoing/`.
 *
 * Both allocate the id, allocate the display name (collision-free), stream the
 * bytes with the [FileStore.MAX_FILE_SIZE] limit and record metadata — logic that does not belong
 * to the repository facade itself. Behavior is unchanged from the pre-split
 * `FileRepository.saveFile` / `stageOutgoing`.
 */
internal class FileSaver(
    private val context: Context,
    private val storage: FileStorage,
    private val metadata: MetadataStore,
) {
    /**
     * Save a file to the device's `Download/flitio` directory (optionally into
     * a subfolder, issue #44); returns the unique file id.
     *
     * @param contentLength exact file size declared by the client (the `size`
     *   field of `POST /upload`, issue #67), or null when unknown; a stream
     *   that ends at a different size is a truncated upload (the connection
     *   aborted mid-request) → [FileRepository.FileSaveException.WriteFailed]
     *   and the pending file is cleaned up. Above [maxBytes] it is rejected
     *   before any store access, unknown size is enforced while streaming.
     * @param maxBytes per-file limit; the streaming copy enforces it on actual bytes.
     * @param dir folder inside `Download/flitio/` ('' = root); validated by
     *   [FileNames.sanitizeDirPath] before any store access, so an unsafe path
     *   never reaches MediaStore and never costs an upload body.
     */
    fun saveFile(
        fileName: String,
        contentLength: Long?,
        inputStream: () -> InputStream,
        maxBytes: Long,
        mime: String?,
        dir: String,
    ): String {
        // Validate the declared size before any operations — the caller can answer 413
        // without touching MediaStore at all. Unknown size (null) is enforced while streaming.
        if (contentLength != null && contentLength > maxBytes) {
            throw FileRepository.FileSaveException.FileTooLarge(maxBytes)
        }

        // Issue #44: reject traversal/absolute paths and over-deep or over-long
        // paths before anything is created (throws INVALID_PATH / PATH_TOO_LONG).
        val relativeDir = FileNames.sanitizeDirPath(dir)

        val id = newId()

        // Disk name is "<id>__<sanitized-name>" (spec #4): reserve room for the id prefix,
        // the separator and a possible "(N)" collision suffix so the total stays ≤ 255.
        val nameLimit =
            FileNames.MAX_FILENAME_LENGTH - id.length - FileNames.DISK_NAME_PREFIX.length - FileNames.SUFFIX_RESERVE
        val sanitizedName = FileNames.sanitize(fileName, nameLimit)

        // On collision add (1), (2)… instead of silently overwriting (spec #4).
        // liveIds: one existence query per saveFile — only rows that still exist
        // reserve their names, so a file deleted by the user in a file manager
        // frees its name again (PR #21 review). Uniqueness is per folder (issue
        // #44): the same name in another folder never earns a suffix.
        val liveIds = storage.existingIdsInDirectory(DIRECTORY_LIKE_PATTERN)
        val displayName = uniqueDisplayName(sanitizedName, relativeDir, liveIds)
        val diskName = "$id${FileNames.DISK_NAME_PREFIX}$displayName"

        // Insert as IS_PENDING=1, write the content, then clear the flag (Android docs:
        // only the owner sees a pending file, the flag must be cleared after writing).
        // SIZE can only be an estimate here — the real size arrives with the streaming
        // write and is recorded by markComplete.
        val stored =
            storage.insertPending(
                displayName = diskName,
                relativePath = directoryPath(relativeDir),
                size = contentLength ?: 0L,
            ) ?: throw FileRepository.FileSaveException.FileInsertFailed()

        try {
            val actualSize = writeFileContent(stored.uri, inputStream, maxBytes)
            // Issue #67: an aborted connection ends the stream early and looks
            // like a normal EOF to the copy — but the client declared the exact
            // file size, so a short read is a truncated upload, never a file.
            // The catch below runs the same cleanup as 413/507: pending row
            // deleted, no metadata — not a user file yet (FR-3b.4/FR-3b.6).
            if (contentLength != null && actualSize != contentLength) {
                throw FileRepository.FileSaveException.WriteFailed(
                    IOException("truncated upload: expected $contentLength bytes, got $actualSize"),
                )
            }
            storage.markComplete(stored.uri, actualSize)
            metadata.add(
                FileMetadata(
                    id = id,
                    name = displayName,
                    size = actualSize,
                    mediaStoreId = stored.mediaStoreId,
                    direction = FileStore.DIRECTION_INCOMING,
                    mime = mime?.takeIf { it.isNotBlank() } ?: MimeTypes.guess(displayName),
                    createdAt = System.currentTimeMillis(),
                    dir = relativeDir,
                ),
            )
            return id
        } catch (e: Exception) {
            // Clean up the partially written pending file; no metadata is recorded.
            // The only delete call in the codebase: the row was inserted by us seconds
            // ago and is still incomplete — never a user file (FR-3b.4/FR-3b.6).
            storage.delete(stored.uri)
            metadata.remove(id)
            // FileStoreException passes through by code (incl. StreamCopy's
            // FILE_TOO_LARGE) — only non-file failures become WRITE_FAILED
            // (PR #29 review, item 7).
            throw when (e) {
                is FileStoreException -> e
                else -> FileRepository.FileSaveException.WriteFailed(e)
            }
        }
    }

    /**
     * Stage a file for sending to the browser (spec #4: outgoing = a copy from an
     * OpenDocument URI into cacheDir/outgoing/). Streaming copy with the same [FileStore.MAX_FILE_SIZE] limit.
     * The staged copy lives in the app cache only and is never added to the
     * visible list by anything but its metadata record.
     */
    fun stageOutgoing(
        source: Uri,
        displayName: String,
    ): File {
        val id = newId()
        val nameLimit = FileNames.MAX_FILENAME_LENGTH - id.length - FileNames.DISK_NAME_PREFIX.length
        val name = FileNames.sanitize(displayName, nameLimit)
        val dir = File(context.cacheDir, "outgoing").apply { mkdirs() }
        val target = File(dir, "$id${FileNames.DISK_NAME_PREFIX}$name")

        val input =
            storage.openInput(source)
                ?: throw FileRepository.FileSaveException.WriteFailed()

        try {
            input.use { src ->
                target.outputStream().use { dst ->
                    StreamCopy.copyWithLimit(src, dst, FileStore.MAX_FILE_SIZE)
                }
            }
        } catch (e: Exception) {
            // Remove our own partial cache copy — not a user file.
            target.delete()
            throw when (e) {
                is FileStoreException -> e
                else -> FileRepository.FileSaveException.WriteFailed(e)
            }
        }

        // Register the staged copy so it appears in `GET /files` outgoing[]
        // (spec #1, FR-4.4). The cache file is the source of truth: if the
        // system clears the cache, the file drops out of the list on the next
        // visibility check, mirroring FR-3b.5 for incoming files.
        metadata.add(
            FileMetadata(
                id = id,
                name = name,
                size = target.length(),
                mediaStoreId = NO_MEDIA_STORE_ID,
                direction = FileStore.DIRECTION_OUTGOING,
                mime = MimeTypes.guess(name),
                createdAt = System.currentTimeMillis(),
                cachePath = target.absolutePath,
            ),
        )

        return target
    }

    /**
     * Whether a display name is already taken **in the same folder** (issue
     * #44: `Книга 1/01.mp3` and `Книга 2/01.mp3` do not collide) by a file
     * whose MediaStore row still exists (hidden files count: their file is
     * still on disk; manually deleted ones free their name). [liveIds] == null
     * (existence query failed) conservatively treats every known name as taken.
     *
     * MediaStore cannot be queried by the user-visible name here: on disk every file is
     * stored as "<id>__<name>", so DISPLAY_NAME never equals the display name. The
     * repository's own metadata is the authoritative list of names in use.
     */
    private fun isDisplayNameTaken(
        displayName: String,
        dir: String,
        liveIds: Set<Long>?,
    ): Boolean =
        metadata.activeIds().any { id ->
            val meta = metadata.get(id) ?: return@any false
            meta.dir == dir && meta.name == displayName && (liveIds == null || meta.mediaStoreId in liveIds)
        }

    /** Free display name: [baseName], or "(1)", "(2)"… on collision (spec #4). */
    private fun uniqueDisplayName(
        baseName: String,
        dir: String,
        liveIds: Set<Long>?,
    ): String = FileNames.unique(baseName) { candidate -> isDisplayNameTaken(candidate, dir, liveIds) }

    /** `Download/flitio` or `Download/flitio/<sub…>` — the MediaStore RELATIVE_PATH (issue #44). */
    private fun directoryPath(relativeDir: String): String =
        if (relativeDir.isEmpty()) {
            DIRECTORY_RELATIVE_PATH
        } else {
            "$DIRECTORY_RELATIVE_PATH/$relativeDir"
        }

    /**
     * Write file content to the store. Streams in 8 KB chunks and enforces [maxBytes]
     * before the bytes reach the disk. Returns the bytes actually written — the
     * authoritative size for metadata and MediaStore.
     */
    private fun writeFileContent(
        uri: Uri,
        inputStream: () -> InputStream,
        maxBytes: Long,
    ): Long =
        storage.openOutput(uri)?.use { outputStream ->
            inputStream().use { input ->
                StreamCopy.copyWithLimit(input, outputStream, maxBytes)
            }
        } ?: throw FileRepository.FileSaveException.WriteFailed()

    /**
     * A unique file id: UUID without dashes — 32 lowercase hex chars, matching the
     * spec #1 validation regex [FileStore.FILE_ID_PATTERN], so every `url`
     * handed out by `POST /upload` stays fetchable.
     */
    private fun newId(): String = UUID.randomUUID().toString().replace("-", "")
}

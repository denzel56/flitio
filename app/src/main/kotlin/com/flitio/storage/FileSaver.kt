package com.flitio.storage

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Save flows of [FileRepository] (#28 §4): incoming upload into `MediaStore.Downloads` (`RELATIVE_PATH=Download/flitio/`, subfolder #44)
 * and an outgoing copy into `cacheDir/outgoing/` — id/name allocation, streamed copy with limits, metadata; not facade logic.
 */
internal class FileSaver(
    private val context: Context,
    private val storage: FileStorage,
    private val metadata: MetadataStore,
) {
    /**
     * Save a file to `Download/flitio/` (optional subfolder, #44); returns the unique id. [contentLength] is the client's `size` (#67):
     * a short stream = truncated upload → WriteFailed + cleanup; over [maxBytes] rejected before store access; [dir] validated first.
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

        // Issue #99 (option a): the on-disk name IS the sanitized display name — no id
        // prefix, so files in a folder sort by name in the phone's file manager. Reserve
        // room only for a possible "(N)" collision suffix so the total stays ≤ 255.
        val nameLimit = FileNames.MAX_FILENAME_LENGTH - FileNames.SUFFIX_RESERVE
        val sanitizedName = FileNames.sanitize(fileName, nameLimit)

        // On collision add (1), (2)… instead of silently overwriting (FR-3b.3).
        // liveIds: only rows that still exist reserve names — a file deleted in
        // a file manager frees its name again (PR #21 review). Uniqueness is
        // per folder (#44): the same name elsewhere never earns a suffix.
        // takenInStore: real rows of this folder the app has no metadata for (a file
        // dropped in from a PC) — since issue #99 the disk name carries no id, so
        // metadata alone cannot see them; null = query failed → metadata only.
        val liveIds = storage.existingIdsInDirectory(DIRECTORY_LIKE_PATTERN)
        val takenInStore = storage.existingDisplayNamesInDirectory(directoryPath(relativeDir))
        val displayName = uniqueDisplayName(sanitizedName, relativeDir, liveIds, takenInStore)

        // Insert as IS_PENDING=1, write the content, then clear the flag (Android docs:
        // only the owner sees a pending file, the flag must be cleared after writing).
        // SIZE can only be an estimate here — the real size arrives with the streaming
        // write and is recorded by markComplete.
        val stored =
            storage.insertPending(
                displayName = displayName,
                relativePath = directoryPath(relativeDir),
                size = contentLength ?: 0L,
            ) ?: throw FileRepository.FileSaveException.FileInsertFailed()

        try {
            val actualSize = writeFileContent(stored.uri, inputStream, maxBytes)
            // Issue #67: an aborted connection ends the stream early, but the
            // client declared the exact size — a short read is a truncated upload,
            // never a file; the catch below runs the same cleanup as 413/507
            // (pending row deleted, no metadata — not a user file yet, FR-3b.4/6).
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
     * Stage a file for the browser (spec #4): copy from an OpenDocument URI into cacheDir/outgoing/ with the same size limit; the
     * cache copy is visible only through its metadata record.
     */
    fun stageOutgoing(
        source: Uri,
        displayName: String,
    ): File {
        val id = newId()
        // The cache copy is never user-visible (issue #99): the id prefix stays here only
        // so two staged copies of the same name cannot overwrite each other in the cache.
        val nameLimit = FileNames.MAX_FILENAME_LENGTH - id.length - CACHE_NAME_SEPARATOR.length
        val name = FileNames.sanitize(displayName, nameLimit)
        val dir = File(context.cacheDir, "outgoing").apply { mkdirs() }
        val target = File(dir, "$id$CACHE_NAME_SEPARATOR$name")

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
     * Whether a display name is taken **in the same folder** (#44: `Книга 1/01.mp3` vs `Книга 2/01.mp3` don't collide): by a file
     * whose MediaStore row still exists (hidden count, deleted free their name) — [liveIds] == null = every metadata name taken —
     * **or** by any real file of that folder, [takenInStore] (issue #99): a foreign row has no metadata record, and since the disk
     * name carries no id the store is the only place that sees it; [takenInStore] == null = the query failed, metadata decides.
     */
    private fun isDisplayNameTaken(
        displayName: String,
        dir: String,
        liveIds: Set<Long>?,
        takenInStore: Set<String>?,
    ): Boolean =
        takenInStore?.contains(displayName) == true ||
            metadata.activeIds().any { id ->
                val meta = metadata.get(id) ?: return@any false
                meta.dir == dir && meta.name == displayName && (liveIds == null || meta.mediaStoreId in liveIds)
            }

    /** Free display name: [baseName], or "(1)", "(2)"… on collision (FR-3b.3). */
    private fun uniqueDisplayName(
        baseName: String,
        dir: String,
        liveIds: Set<Long>?,
        takenInStore: Set<String>?,
    ): String = FileNames.unique(baseName) { candidate -> isDisplayNameTaken(candidate, dir, liveIds, takenInStore) }

    /** `Download/flitio` or `Download/flitio/<sub…>` — the MediaStore RELATIVE_PATH (issue #44). */
    private fun directoryPath(relativeDir: String): String =
        if (relativeDir.isEmpty()) {
            DIRECTORY_RELATIVE_PATH
        } else {
            "$DIRECTORY_RELATIVE_PATH/$relativeDir"
        }

    /**
     * Write file content to the store, 8 KB chunks, enforcing [maxBytes] before
     * bytes reach the disk; returns the bytes actually written.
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
     * A unique file id: UUID without dashes — 32 lowercase hex chars matching
     * [FileStore.FILE_ID_PATTERN], so every `url` from `POST /upload` stays fetchable.
     */
    private fun newId(): String = UUID.randomUUID().toString().replace("-", "")

    private companion object {
        /** Separator inside a cache-only file name (`<id>__<name>`), issue #99 — never used for `Download/flitio/`. */
        const val CACHE_NAME_SEPARATOR = "__"
    }
}

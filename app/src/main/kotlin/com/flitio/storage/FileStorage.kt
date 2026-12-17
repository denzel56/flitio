package com.flitio.storage

import android.net.Uri
import java.io.InputStream
import java.io.OutputStream

/**
 * Abstraction over the file store (production: MediaStore.Downloads with
 * RELATIVE_PATH=Download/flitio — the primary segment must be "Download",
 * issue #34).
 *
 * Extracted so that the repository rules — "<id>__" disk names, "(1)" collisions,
 * per-file limit, hide semantics, FR-3b.5 manual-delete filtering, IS_PENDING order —
 * can be tested on the JVM without Robolectric's shadow MediaStore (PR #21 review).
 * The per-file limit is [FileStore.MAX_FILE_SIZE].
 */
interface FileStorage {
    /**
     * Insert a row in pending state (IS_PENDING=1).
     * Returns null when the store rejects the insert.
     */
    fun insertPending(
        displayName: String,
        relativePath: String,
        size: Long,
    ): StoredFile?

    /**
     * Output stream for writing the file content; null when the URI is not writable.
     * May throw when the store cannot open the row at all.
     */
    fun openOutput(uri: Uri): OutputStream?

    /**
     * Input stream for reading file content (both our own rows and external
     * source URIs such as OpenDocument results).
     */
    fun openInput(uri: Uri): InputStream?

    /**
     * Clear IS_PENDING and record the final size — only after the content has been
     * fully written. The exact size exists only once the streaming write finishes
     * (the HTTP layer cannot know it upfront), so it is passed here.
     */
    fun markComplete(
        uri: Uri,
        size: Long,
    )

    /**
     * Delete a row. Only for cleaning up our own failed insert — never a method
     * for deleting user files (FR-3b.4/FR-3b.6).
     */
    fun delete(uri: Uri)

    /**
     * _IDs of the files currently present in the directory.
     * Returns null when the query itself fails, so callers skip the existence
     * filter instead of dropping the whole list on a transient error.
     */
    fun existingIdsInDirectory(relativePathPattern: String): Set<Long>?

    /**
     * A freshly inserted row: its content URI and the store's numeric _ID.
     */
    data class StoredFile(
        val uri: Uri,
        val mediaStoreId: Long,
    )
}

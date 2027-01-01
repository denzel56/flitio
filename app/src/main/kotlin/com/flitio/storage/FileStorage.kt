package com.flitio.storage

import android.net.Uri
import java.io.InputStream
import java.io.OutputStream

/**
 * Abstraction over the file store (production: MediaStore.Downloads, RELATIVE_PATH=Download/flitio — primary segment must be
 * "Download", #34), extracted so repository rules test on the JVM without Robolectric's shadow MediaStore (PR #21 review).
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
     * Clear IS_PENDING and record the final size — only after the content has
     * been fully written (the HTTP layer can't know it upfront).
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
     * _IDs of the files currently present in the directory; null when the query
     * itself fails, so callers skip the filter instead of dropping the list.
     */
    fun existingIdsInDirectory(relativePathPattern: String): Set<Long>?

    /**
     * `DISPLAY_NAME`s of the rows currently present in the **exact** directory [relativePath] (the same value [insertPending] writes;
     * a trailing "/" is tolerated) — subfolders never leak into the result. It is what makes "never overwrite a file we did not create"
     * work for files the app has no metadata for (issue #99, FR-3b.3). Null when the query itself fails — the caller falls back to
     * metadata only.
     */
    fun existingDisplayNamesInDirectory(relativePath: String): Set<String>?

    /**
     * A freshly inserted row: its content URI and the store's numeric _ID.
     */
    data class StoredFile(
        val uri: Uri,
        val mediaStoreId: Long,
    )
}

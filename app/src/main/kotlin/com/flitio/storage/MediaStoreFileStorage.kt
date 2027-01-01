package com.flitio.storage

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.InputStream
import java.io.OutputStream

/**
 * Production [FileStorage]: MediaStore.Downloads with RELATIVE_PATH=Download/flitio.
 * No storage permissions needed; no DATA column (deprecated and rejected on API 29+).
 */
class MediaStoreFileStorage(
    private val context: Context,
) : FileStorage {
    private val contentResolver = context.contentResolver

    override fun insertPending(
        displayName: String,
        relativePath: String,
        size: Long,
    ): FileStorage.StoredFile? {
        val values =
            android.content.ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                put(MediaStore.Downloads.SIZE, size)
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

        return try {
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri == null) {
                null
            } else {
                FileStorage.StoredFile(uri, ContentUris.parseId(uri))
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to insert pending file into MediaStore", e)
            null
        }
    }

    override fun openOutput(uri: Uri): OutputStream? = contentResolver.openOutputStream(uri)

    override fun openInput(uri: Uri): InputStream? = contentResolver.openInputStream(uri)

    override fun markComplete(
        uri: Uri,
        size: Long,
    ) {
        val values =
            android.content.ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
                // The insert could only carry an estimate (the upload is streamed,
                // the exact size is known after the write) — publish the real size.
                put(MediaStore.Downloads.SIZE, size)
            }

        try {
            contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to mark file as complete", e)
        }
    }

    override fun delete(uri: Uri) {
        try {
            contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to delete file from MediaStore", e)
        }
    }

    override fun existingIdsInDirectory(relativePathPattern: String): Set<Long>? =
        try {
            contentResolver
                .query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID),
                    "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                    arrayOf(relativePathPattern),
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
            android.util.Log.w(TAG, "Failed to list Download/flitio contents", e)
            null
        }

    override fun existingDisplayNamesInDirectory(relativePath: String): Set<String>? =
        try {
            // LIKE over-matches on purpose ("_" and "%" in a folder name, an optional trailing
            // "/", sibling folders sharing the prefix): every row is re-checked against the
            // exact path below, so an over-match can only cost a comparison, never a name.
            contentResolver
                .query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.RELATIVE_PATH),
                    "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                    arrayOf("$relativePath%"),
                    null,
                )?.use { cursor ->
                    val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                    val pathColumn = cursor.getColumnIndexOrThrow(MediaStore.Downloads.RELATIVE_PATH)
                    val target = normalizeRelativePath(relativePath)
                    val names = mutableSetOf<String>()
                    while (cursor.moveToNext()) {
                        val rowPath = cursor.getString(pathColumn) ?: continue
                        if (normalizeRelativePath(rowPath) == target) {
                            names.add(cursor.getString(nameColumn))
                        }
                    }
                    names
                }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to list display names in $relativePath", e)
            null
        }

    /** "Download/flitio/" == "Download/flitio" — MediaProvider keeps the trailing slash on directories. */
    private fun normalizeRelativePath(path: String): String = path.trimEnd('/')

    companion object {
        private const val TAG = "MediaStoreFileStorage"
    }
}

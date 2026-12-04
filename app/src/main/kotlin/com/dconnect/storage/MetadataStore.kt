package com.dconnect.storage

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * SharedPreferences-backed store of file metadata (issue #28 §4): keys, the
 * id list and read-modify-write of a single record — nothing else.
 *
 * One shared [lock] guards every compound mutation (the same role
 * `FileRepository.metadataLock` played before the split); callers that read a
 * consistent *view* of the whole list (visibility, hide) hold [lock] across
 * several store calls. `commit()` (not `apply()`) is kept deliberately: the
 * upload path must not report success before the record is durable.
 */
internal class MetadataStore(
    context: Context,
) {
    companion object {
        /** Test-visible: `FileRepositoryTest` clears this prefs file directly. */
        const val PREFS_NAME = "file_metadata"

        private const val KEY_FILES_LIST = "files_list"
        private const val FILES_SEPARATOR = ","
    }

    /** The monitor every compound operation runs on (reentrant). */
    val lock = Any()

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Metadata by id; null for unknown ids or malformed JSON. */
    fun get(id: String): FileRepository.FileMetadata? {
        val json = prefs.getString(buildKey(id), null) ?: return null
        return FileMetadataJson.parse(json)
    }

    /** Ids of all recorded files (hidden included — hiding is not deletion). */
    fun activeIds(): List<String> {
        val filesString = prefs.getString(KEY_FILES_LIST, null) ?: return emptyList()
        return filesString.split(FILES_SEPARATOR).filter { it.isNotEmpty() }
    }

    /** Append the id to the list and write its record in one commit. */
    fun add(metadata: FileRepository.FileMetadata) {
        synchronized(lock) {
            val filesString = prefs.getString(KEY_FILES_LIST, "") ?: ""
            val updatedFilesList =
                if (filesString.isEmpty()) {
                    metadata.id
                } else {
                    "$filesString$FILES_SEPARATOR${metadata.id}"
                }

            prefs
                .edit()
                .putString(KEY_FILES_LIST, updatedFilesList)
                .putString(buildKey(metadata.id), FileMetadataJson.build(metadata))
                .commit()
        }
    }

    /** Drop the id from the list and remove its record (failed-save cleanup only). */
    fun remove(id: String) {
        synchronized(lock) {
            val filesString = prefs.getString(KEY_FILES_LIST, "") ?: ""
            val updatedFilesList =
                filesString
                    .split(FILES_SEPARATOR)
                    .filter { it.isNotEmpty() && it != id }
                    .joinToString(FILES_SEPARATOR)

            prefs
                .edit()
                .putString(KEY_FILES_LIST, updatedFilesList)
                .remove(buildKey(id))
                .commit()
        }
    }

    /** Flip the `hidden` flag of an existing record; no-op for unknown ids. */
    fun setHidden(
        id: String,
        hidden: Boolean,
    ) {
        synchronized(lock) {
            val json = prefs.getString(buildKey(id), null) ?: return
            val jsonObject = JSONObject(json)
            jsonObject.put("hidden", hidden)

            prefs
                .edit()
                .putString(buildKey(id), jsonObject.toString())
                .commit()
        }
    }

    private fun buildKey(id: String): String = "file_$id"
}

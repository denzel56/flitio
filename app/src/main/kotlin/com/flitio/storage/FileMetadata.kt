package com.flitio.storage

/**
 * Metadata of one file (spec #1, issue #28 §4).
 *
 * Top-level (moved out of the `FileRepository` facade on PR #29 review, item 4):
 * [FileStore] and the HTTP handlers reference this type, so the server layer no
 * longer depends on the facade class itself. Serialization lives in
 * [FileMetadataJson] next to the store that persists it.
 */
data class FileMetadata(
    val id: String,
    val name: String,
    val size: Long,
    val hidden: Boolean = false,
    val mediaStoreId: Long = -1L,
    /** [FileStore.DIRECTION_INCOMING] or [FileStore.DIRECTION_OUTGOING]; defaults for pre-existing records. */
    val direction: String = FileStore.DIRECTION_INCOMING,
    /** Epoch millis when the file was saved/staged; 0 for pre-existing records. */
    val createdAt: Long = 0L,
    /** Stored MIME type (spec #1); empty for pre-existing records → [FileStore.DEFAULT_MIME]. */
    val mime: String = "",
    /** Absolute path of the staged cache copy; null for incoming files. */
    val cachePath: String? = null,
    /** Folder inside `Download/flitio/` ('' = root, issue #44); empty for outgoing and pre-existing records. */
    val dir: String = "",
) {
    companion object {
        fun fromJson(json: String): FileMetadata? = FileMetadataJson.parse(json)
    }
}

package com.flitio.storage

/**
 * Metadata of one file (spec #1, #28 §4), top-level since PR #29 (item 4) so [FileStore] and the handlers don't reference the
 * facade; serialization in [FileMetadataJson] next to the store that persists it.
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

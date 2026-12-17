package com.flitio.storage

import org.json.JSONObject

/**
 * JSON (de)serialization of [FileMetadata] (issue #28 §4) — kept next to the
 * store that persists it. Field set and order match the pre-split
 * `buildFileMetadataJson`/`fromJson` byte for byte, so records written by older
 * builds keep parsing and new records stay readable by them.
 */
internal object FileMetadataJson {
    fun parse(json: String): FileMetadata? =
        try {
            val jsonObject = JSONObject(json)
            val id = jsonObject.getString("id")
            val name = jsonObject.getString("name")
            val size = jsonObject.getLong("size")
            val hidden = jsonObject.optBoolean("hidden", false)
            val mediaStoreId = jsonObject.optLong("mediaStoreId", -1L)
            val direction = jsonObject.optString("direction", FileStore.DIRECTION_INCOMING)
            val createdAt = jsonObject.optLong("createdAt", 0L)
            val mime = jsonObject.optString("mime", "")
            val cachePath = jsonObject.optString("cachePath", "").ifEmpty { null }
            val dir = jsonObject.optString("dir", "")

            FileMetadata(id, name, size, hidden, mediaStoreId, direction, createdAt, mime, cachePath, dir)
        } catch (e: Exception) {
            null
        }

    /** `cachePath` is omitted for incoming files (null); `dir` for root files (''). */
    fun build(metadata: FileMetadata): String {
        val jsonObject =
            JSONObject().apply {
                put("id", metadata.id)
                put("name", metadata.name)
                put("size", metadata.size)
                put("mediaStoreId", metadata.mediaStoreId)
                put("direction", metadata.direction)
                put("mime", metadata.mime)
                put("createdAt", metadata.createdAt)
                metadata.cachePath?.let { put("cachePath", it) }
                metadata.dir.takeIf { it.isNotEmpty() }?.let { put("dir", it) }
            }
        return jsonObject.toString()
    }
}

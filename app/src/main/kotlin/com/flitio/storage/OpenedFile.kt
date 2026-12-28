package com.flitio.storage

/**
 * A resolvable download source: metadata + declared size + lazy stream opener
 * ([FileRepository.openFile]); top-level since PR #29 (item 4).
 */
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

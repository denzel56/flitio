package com.dconnect.storage

/**
 * A resolvable download source: metadata + declared size + lazy stream opener
 * ([FileRepository.openFile]). Top-level since PR #29 review (item 4) so the
 * [FileStore] interface does not reference the facade class.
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

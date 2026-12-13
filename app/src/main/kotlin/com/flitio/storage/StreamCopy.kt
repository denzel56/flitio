package com.dconnect.storage

import java.io.InputStream
import java.io.OutputStream

/**
 * Streaming copy in 8 KB chunks (issue #28 §4): enforces [maxBytes] *before*
 * the bytes reach the destination and returns the number actually written —
 * the authoritative size for metadata and the store. Shared by the incoming
 * upload path and the outgoing cache staging; heap stays flat for any file
 * size (NFR).
 */
internal object StreamCopy {
    private const val BUFFER_SIZE = 8192

    fun copyWithLimit(
        src: InputStream,
        dst: OutputStream,
        maxBytes: Long,
    ): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var totalBytesRead = 0L
        var bytesRead: Int

        while (src.read(buffer).also { bytesRead = it } != -1) {
            // Enforce the limit before the chunk is written
            if (totalBytesRead + bytesRead > maxBytes) {
                // Base type on purpose: this helper must not depend on the facade's
                // nested classes; callers map it through [FileStoreException.code].
                throw FileStoreException(FileErrorCode.FILE_TOO_LARGE)
            }

            dst.write(buffer, 0, bytesRead)
            totalBytesRead += bytesRead
        }

        dst.flush()
        return totalBytesRead
    }
}

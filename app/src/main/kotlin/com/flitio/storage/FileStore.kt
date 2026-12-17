package com.flitio.storage

import java.io.InputStream

/**
 * Spec #4: files live only in `Download/flitio/` (`RELATIVE_PATH` of the
 * insert). The primary segment must be `Environment.DIRECTORY_DOWNLOADS`
 * ("Download") — MediaProvider validates it against the collection's allowed
 * directories and rejects "Downloads" with `IllegalArgumentException` on a real
 * device (issue #34). The user sees the localized "Downloads"/«Загрузки» in
 * the file manager; that is a display name, not the path.
 */
internal const val DIRECTORY_RELATIVE_PATH = "Download/flitio"

/** Existence-query pattern for that directory (`LIKE 'Download/flitio%'`). */
internal const val DIRECTORY_LIKE_PATTERN = "Download/flitio%"

/** `mediaStoreId` of records with no store row (outgoing cache copies, legacy). */
internal const val NO_MEDIA_STORE_ID = -1L

/**
 * Machine code of a file operation failure (issue #28 §4).
 *
 * Exceptions and HTTP answers carry only codes — never human-readable text
 * (spec #1 language policy: the server answers with codes, the client maps a
 * code to a localized string). The code → HTTP-status mapping lives in one
 * place: `server/ApiResponses.kt`.
 */
enum class FileErrorCode {
    /** Declared or streamed size above the per-file limit → 413. */
    FILE_TOO_LARGE,

    /** The store refused the row insert → 500. */
    FILE_INSERT_FAILED,

    /** The content could not be written → 500, or 507 when the cause is ENOSPC. */
    WRITE_FAILED,

    /** 999 name collisions — the name cannot be allocated → 400. */
    INVALID_FILE_NAME,

    /** The `dir` field of `POST /upload` is not a safe relative path → 400. */
    INVALID_PATH,

    /** The `dir` field exceeds the depth/length limits → 400. */
    PATH_TOO_LONG,
}

/**
 * Base exception of every file-store failure: a [FileErrorCode] plus the
 * original cause (whose message may aid logs). No repository-authored text.
 *
 * `open` (not `sealed`) so low-level helpers such as [StreamCopy] can throw it
 * directly without depending on the facade's nested subclasses (PR #29 review,
 * item 7); callers map it by [code], not by type.
 */
open class FileStoreException(
    val code: FileErrorCode,
    cause: Throwable? = null,
) : RuntimeException(cause?.message, cause)

/**
 * The minimal surface of [FileRepository] that the HTTP handlers need
 * (issue #28 §3): `server/` depends on this interface and on plain types
 * ([FileMetadata], [OpenedFile]) — never on the facade class; `App` injects the
 * repository implementation. Byte-level access stays behind [FileStorage].
 */
interface FileStore {
    /** Metadata by id; null when the id is unknown. */
    fun getFileMetadata(id: String): FileMetadata?

    /** Visible (not hidden) files; see [FileRepository.getVisibleFiles]. */
    fun getVisibleFiles(): List<FileMetadata>

    /** A resolvable download source, or null (unknown id, hidden, bytes gone). */
    fun openFile(id: String): OpenedFile?

    /** Hide a file from the list; the bytes stay on disk (FR-3b.4). */
    fun hideFile(id: String): Boolean

    /**
     * Stream a file into `Download/flitio/[dir]`; returns the new id.
     * Throws [FileRepository.FileSaveException] (a [FileStoreException]) on failure.
     *
     * @param dir validated folder path inside `Download/flitio/` ('' = root,
     *   issue #44); re-validated here so no caller can reach the store with an
     *   unsafe path.
     */
    fun saveFile(
        fileName: String,
        contentLength: Long?,
        inputStream: () -> InputStream,
        maxBytes: Long = MAX_FILE_SIZE,
        mime: String? = null,
        dir: String = "",
    ): String

    companion object {
        /** [FileMetadata.direction] for files received from the browser. */
        const val DIRECTION_INCOMING = "incoming"

        /** [FileMetadata.direction] for files staged for the browser. */
        const val DIRECTION_OUTGOING = "outgoing"

        /** Fallback MIME type when the extension is unknown (spec #1). */
        const val DEFAULT_MIME = "application/octet-stream"

        /** Hard per-file limit (spec #1, issue #42): 5 GiB. */
        const val MAX_FILE_SIZE = 5L * 1024 * 1024 * 1024

        /**
         * Spec #1 id contract: 6–32 lowercase hex chars, enforced by
         * `GET/DELETE /files/{id}`. Records written before #11 stored a dashed
         * UUID (36 chars with `-`), which can never pass the regex — such ids
         * are dropped from the list instead of being handed out with a `url`
         * that 404s (PR #23 review).
         */
        val FILE_ID_PATTERN = Regex("^[a-f0-9]{6,32}$")
    }
}

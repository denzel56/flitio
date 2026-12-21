package com.flitio.server

import android.os.Environment
import android.os.StatFs
import android.util.Log
import com.flitio.storage.FileStore
import com.flitio.storage.FileStoreException
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.MultiPartData
import io.ktor.http.content.PartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.post
import io.ktor.utils.io.discard
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * `POST /upload` — file upload from the browser (spec #1, FR-3.1…FR-3.6, FR-3b.7).
 *
 * Contract:
 *  - `multipart/form-data`, a single file per request under the `file` field;
 *  - optional `dir` field **before** `file` (issue #44): the folder inside
 *    `Download/flitio/` the file belongs to; Ktor reads parts sequentially and
 *    this handler stops at the file part, so a trailing `dir` would be drained
 *    after the save and silently ignored — the page always appends it first.
 *    The path is validated by `FileNames.sanitizeDirPath` inside the store
 *    (no `..`, no absolute paths, depth ≤ 8, length ≤ 512) → 400
 *    `invalid_path` / `path_too_long` before any byte of the file is read;
 *  - optional `size` field **before** `file` (issue #67): the exact file size
 *    in bytes declared by the client. A stream that ends at a different size
 *    is a truncated upload (the connection aborted mid-request) → the partial
 *    pending file is cleaned up like 413/507 and never reaches `GET /files`.
 *    Missing or unparsable → the size is unknown and no truncation check runs;
 *  - the file is streamed to the injected [FileStore] (never buffered whole in memory);
 *  - limits: file > [FileStore.MAX_FILE_SIZE] → 413 `file_too_large`, no `file` field → 400 `bad_request`,
 *    free space below "declared size + 10%" → 507 `no_space`;
 *  - every response carries `Cache-Control: no-store`;
 *  - errors are machine-readable only: `{"error":"<snake_case>"}` plus numeric/string
 *    data (`limit_bytes`, `name`, `available_bytes`) — never a message, never free
 *    text (spec #1). The code → status mapping lives in [toUploadError] (§28 §4).
 *
 * Free-space rule (owner review, PR #22): the pre-upload check requires
 * `available ≥ Content-Length + 10%` instead of the original 2× — a copy of the
 * file does not happen here, so 2× rejected uploads that would fit. **The percent
 * is computed from `Content-Length` — the whole multipart body (file + framing),
 * not from the bare file size**: a 1 GiB file needs ≈ 1.1 × (1 GiB + a few hundred
 * bytes of framing), so the margin quietly absorbs the framing as well. For
 * chunked requests (no `Content-Length`) the same rule is enforced while
 * streaming by [FreeSpaceGuard], so ENOSPC is never reached either way.
 *
 * @param availableBytes free bytes of the primary external storage; injected so tests
 *   can exercise the 507 paths without a real disk.
 * @param maxFileSize per-file limit; injected so tests can exercise the 413 paths
 *   without producing a 5 GiB body. Production value: [FileStore.MAX_FILE_SIZE].
 */
fun Routing.uploadHandler(
    repository: FileStore,
    availableBytes: () -> Long = { primaryStorageAvailableBytes() },
    maxFileSize: Long = FileStore.MAX_FILE_SIZE,
) {
    post("/upload") {
        val bodyLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()

        // Fast path: the multipart body is the file plus a few hundred bytes of
        // framing, so `Content-Length > maxFileSize + slack` means the file itself
        // is over the limit — reject before reading a byte. A body between
        // maxFileSize and maxFileSize + slack may still hold an in-limit file
        // (framing eats the difference), so it falls through to the exact
        // streaming check inside FileRepository, which is authoritative for
        // chunked or lying clients as well.
        if (bodyLength != null && bodyLength > maxFileSize + MULTIPART_OVERHEAD_SLACK) {
            return@post call.respondApiError(
                ApiError.FILE_TOO_LARGE,
                JSONObject().put("limit_bytes", maxFileSize),
            )
        }

        // FR-3b.7: not enough room for the declared size + margin → 507.
        // bodyLength is an upper bound of the file size, so the check is
        // conservative by the framing size; bounded by the fast path above,
        // so bodyLength + bodyLength / 10 cannot overflow.
        if (bodyLength != null) {
            val free = availableBytes()
            val required = bodyLength + bodyLength / FREE_SPACE_MARGIN_PERCENT
            if (free < required) {
                return@post call.respondApiError(
                    ApiError.NO_SPACE,
                    JSONObject().put("available_bytes", free),
                )
            }
        }

        var fileItem: PartData.FileItem? = null
        // Issue #67: exact file size from the optional `size` field (before `file`)
        var declaredSize: Long? = null
        val multipart: MultiPartData?
        val savedId: String
        try {
            // Ktor's own per-part cap (formFieldLimit, 50 MiB by default in 3.0.3 —
            // it limits file parts too: DefaultTransformJvm → CIOMultipartDataBase
            // → parseMultipart(maxPartSize)) is raised above our limit so the
            // repository's counter (at maxFileSize) always fires first.
            multipart = call.receiveMultipart(formFieldLimit = maxFileSize + MULTIPART_LIMIT_HEADROOM)
            var fileName = ""
            var dir = ""
            while (true) {
                val next = multipart.readPart() ?: break
                // One file per request (FR-3.1): only a part named `file` is a
                // file — anything else is skipped and disposed by the next
                // readPart(); the found part is disposed in finally after the save.
                if (next is PartData.FileItem && next.name == FILE_FIELD) {
                    fileItem = next
                    fileName = itemFileName(next)
                    break
                }
                // Issue #44: the optional folder path must precede `file` —
                // parts are sequential and the loop stops at the file part.
                if (next is PartData.FormItem && next.name == DIR_FIELD) {
                    dir = next.value
                }
                // Issue #67: the exact file size, same rules as `dir`; an
                // unparsable value leaves the size unknown (no truncation check).
                if (next is PartData.FormItem && next.name == SIZE_FIELD) {
                    declaredSize = next.value.toLongOrNull()
                }
            }

            val item =
                fileItem ?: return@post call.respondApiError(
                    ApiError.BAD_REQUEST,
                    JSONObject().put("name", FILE_FIELD),
                )

            // Blocking java.io bridge (ByteReadChannel.toInputStream) on the IO
            // pool: the repository writes to MediaStore with blocking streams.
            // FreeSpaceGuard re-checks the disk while streaming (chunked uploads
            // have no Content-Length to pre-check against).
            //
            // contentLength is the exact file size from the `size` field — never
            // Content-Length (issue #67): the header counts multipart framing, so
            // a short read against it would be indistinguishable from a complete
            // file. Without the field the size is unknown and the streaming
            // counter decides the limit.
            savedId =
                withContext(Dispatchers.IO) {
                    repository.saveFile(
                        fileName = fileName,
                        contentLength = declaredSize,
                        inputStream = { FreeSpaceGuard(partBodyStream(item), availableBytes) },
                        maxBytes = maxFileSize,
                        dir = dir,
                    )
                }

            // The file is saved — consume whatever follows it: an unconsumed
            // multipart body can leave the parser suspended and hold the socket
            // (MultipartEvent docs). A failed drain never changes the response.
            drainTrailingParts(multipart)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FileStoreException) {
            // The response goes out FIRST (issue #34): with `Expect: 100-continue`
            // the file body is still in flight when the store refuses the insert,
            // and answering only after a full drain left the client staring at
            // "HTTP 100" until its curl --max-time (8 s / 20 s on the device).
            // Ktor CIO flushes response bytes as they are written
            // (ByteReadChannel.copyTo → flush per chunk), so the error reaches
            // the client immediately — UploadExpectContinueTest reads the 500
            // without ever sending the file payload.
            //
            // The body is then cancelled instead of drained (PR #36 review):
            // a drain would pull the rest of the upload through the parser, and
            // it cannot be bounded with withTimeoutOrNull either — Ktor's
            // MultipartPart.release() runs `runBlocking { body.discard() }`,
            // which blocks the thread rather than suspending, so no timeout can
            // interrupt it (verified in ktor-io: discard() only exits early once
            // the channel is closed). Cancelling the part channel stops the
            // parser and makes the disposal in `finally` return at once; the
            // connection then closes on its own (client disconnect after the
            // response, or the engine's idle timeout).
            val (error, data) = e.toUploadError(maxFileSize, availableBytes)
            call.respondApiError(error, data)
            fileItem?.provider()?.cancel(null)
            return@post
        } catch (e: Exception) {
            // Malformed multipart, oversized form field or an unreadable body are
            // client-side problems → bad_request; anything else stays opaque.
            if (e is IOException || e is BadRequestException || e is ContentTransformationException) {
                return@post call.respondApiError(ApiError.BAD_REQUEST)
            }
            return@post call.respondApiError(ApiError.INTERNAL_ERROR)
        } finally {
            fileItem?.dispose()
        }

        val metadata =
            repository.getFileMetadata(savedId)
                ?: return@post call.respondApiError(ApiError.INTERNAL_ERROR)

        // Success: id, sanitized name, actual byte count, download URL.
        // The URL answers with bytes only after #11 ships GET /files/{id}.
        call.respondUpload(
            HttpStatusCode.OK,
            JSONObject()
                .put("id", savedId)
                .put("name", metadata.name)
                .put("size", metadata.size)
                .put("url", "/files/$savedId"),
        )
    }
}

/** Hard limit of the request body framing above the file itself (boundary + headers). */
private const val MULTIPART_OVERHEAD_SLACK = 64L * 1024

/** Headroom above [FileStore.MAX_FILE_SIZE] for Ktor's own per-part guard. */
private const val MULTIPART_LIMIT_HEADROOM = 64L * 1024 * 1024

/** Free space must exceed the declared size by this percent (owner review: was 2×). */
private const val FREE_SPACE_MARGIN_PERCENT = 10L

/** Streaming guard: re-check free space every 16 MiB of file content. */
private const val FREE_SPACE_CHECK_INTERVAL = 16L * 1024 * 1024

private const val FILE_FIELD = "file"

/** Optional multipart field carrying the folder inside `Download/flitio/` (issue #44). */
private const val DIR_FIELD = "dir"

/** Optional multipart field with the exact file size in bytes (issue #67). */
private const val SIZE_FIELD = "size"

private const val TAG = "UploadHandler"

/**
 * RFC 5987 extended filename: `filename*=UTF-8''pct-encoded`. Ktor 3.0.3 reads
 * only the plain `filename` parameter in `originalFileName`, so clients that send
 * the extended form (or prefer it over a plain fallback) are decoded here.
 */
private val EXTENDED_FILENAME =
    Regex("""filename\*\s*=\s*['"]?utf-8''([^;'"]+)""", RegexOption.IGNORE_CASE)

/** Resolved file name: RFC 5987 value when present, else the plain `filename`. */
private fun itemFileName(item: PartData.FileItem): String {
    val disposition = item.headers[HttpHeaders.ContentDisposition]
    val extended = disposition?.let { EXTENDED_FILENAME.find(it) }?.groupValues?.get(1)
    return if (extended != null) {
        percentDecodeUtf8(extended)
    } else {
        item.originalFileName ?: ""
    }
}

/** Percent-decode an RFC 5987 ext-value as UTF-8; invalid sequences pass through. */
private fun percentDecodeUtf8(value: String): String {
    if (!value.contains('%')) return value
    val out = ByteArrayOutputStream(value.length)
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c == '%' && i + 2 < value.length) {
            val hi = Character.digit(value[i + 1], 16)
            val lo = Character.digit(value[i + 2], 16)
            if (hi >= 0 && lo >= 0) {
                out.write((hi shl 4) or lo)
                i += 3
                continue
            }
        }
        // Literal run up to the next valid escape
        val start = i
        i++
        while (i < value.length && value[i] != '%') i++
        out.writeBytes(value.substring(start, i).encodeToByteArray())
    }
    return out.toByteArray().toString(Charsets.UTF_8)
}

/**
 * InputStream over the file part that never cancels the underlying channel.
 * Closing `toInputStream()` closes (cancels) `part.body` — but when the
 * repository aborts mid-body (413/507), the multipart parser is still writing
 * into that channel, and cancelling it fails the whole call instead of letting
 * the error response reach the client. Closing drains the rest instead — the
 * same `runBlocking { body.discard() }` pattern Ktor's own `MultipartPart.release()`
 * uses; if the drain fails, the plain close remains as a fallback.
 */
private fun partBodyStream(item: PartData.FileItem): InputStream {
    val channel = item.provider()
    val delegate = channel.toInputStream()
    return object : FilterInputStream(delegate) {
        override fun close() {
            try {
                if (!channel.isClosedForRead) {
                    runBlocking { channel.discard() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // the body is broken anyway — fall back to the plain close
            }
            delegate.close()
        }
    }
}

/**
 * Consume the parts that follow the file so the multipart parser is not left
 * suspended on the remaining body. Failures are swallowed: the upload already
 * succeeded and Ktor discards whatever is left when the call completes.
 */
private suspend fun drainTrailingParts(multipart: MultiPartData) {
    try {
        while (true) {
            val extra = multipart.readPart() ?: return
            extra.dispose()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // intentionally ignored — see KDoc
    }
}

/**
 * Streaming free-space guard for uploads whose length is not known upfront
 * (chunked): every [FREE_SPACE_CHECK_INTERVAL] bytes abort when
 * `free < bytesRead / FREE_SPACE_MARGIN_PERCENT`. By the end of the stream that
 * is the same "size + 10%" rule as the pre-upload check, and it always fires
 * before the volume fills up completely — ENOSPC is never reached.
 *
 * For uploads that passed the pre-check (`free0 ≥ 1.1 × bodyLength`) this guard
 * can never fire: `free0 − written < written / 10` requires
 * `written > bodyLength`, which the stream cannot exceed.
 */
private class FreeSpaceGuard(
    private val delegate: InputStream,
    private val availableBytes: () -> Long,
) : FilterInputStream(delegate) {
    private var bytesRead = 0L
    private var nextCheck = FREE_SPACE_CHECK_INTERVAL

    override fun read(): Int {
        val result = `in`.read()
        if (result >= 0) onBytesRead(1)
        return result
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        val n = `in`.read(b, off, len)
        if (n > 0) onBytesRead(n.toLong())
        return n
    }

    private fun onBytesRead(count: Long) {
        bytesRead += count
        if (bytesRead < nextCheck) return
        nextCheck = bytesRead + FREE_SPACE_CHECK_INTERVAL
        val free = availableBytes()
        if (free < bytesRead / FREE_SPACE_MARGIN_PERCENT) {
            throw UploadNoSpaceException()
        }
    }
}

/** Thrown by [FreeSpaceGuard]; mapped to 507 `no_space` through WRITE_FAILED. */

/**
 * `Cache-Control: no-store` + JSON body — for the success answer of `POST /upload`.
 * Errors go through [respondApiError] instead.
 */
private suspend fun ApplicationCall.respondUpload(
    status: HttpStatusCode,
    json: JSONObject,
) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(json.toString(), ContentType.Application.Json, status)
}

/**
 * Thrown by [FreeSpaceGuard] to signal "free space below the required margin".
 * Carries no text (issue #28 §4): [hasNoSpaceCause] in `ApiResponses.kt`
 * detects it by type.
 */
internal class UploadNoSpaceException : IOException(null as String?)

/**
 * Free bytes of the volume that holds `Download/flitio/` (MediaStore.Downloads
 * lives on the primary external volume — StatFs is per-volume, so any path on that
 * volume reports the same numbers).
 *
 * When the value cannot be read the upload is not blocked — a real ENOSPC is
 * caught by [FreeSpaceGuard] while streaming.
 */
@Suppress("DEPRECATION")
private fun primaryStorageAvailableBytes(): Long =
    try {
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        stat.availableBlocksLong * stat.blockSizeLong
    } catch (e: Exception) {
        Log.w(TAG, "cannot read free space; pre-upload check skipped", e)
        Long.MAX_VALUE
    }

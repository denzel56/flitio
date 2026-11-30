package com.dconnect.server

import android.os.Environment
import android.os.StatFs
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import com.dconnect.storage.FileRepository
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
 *  - the file is streamed to [FileRepository] (never buffered whole in memory);
 *  - limits: file > 2 GiB → 413 `file_too_large`, no `file` field → 400 `bad_request`,
 *    free space below "declared size + 10%" → 507 `no_space`;
 *  - every response carries `Cache-Control: no-store`;
 *  - errors are machine-readable only: `{"error":"<snake_case>"}` plus numeric/string
 *    data (`limit_bytes`, `name`, `available_bytes`) — never a message, never free
 *    text (spec #1).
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
 *   without producing a 2 GiB body. Production value: [FileRepository.MAX_FILE_SIZE].
 */
fun Routing.uploadHandler(
    repository: FileRepository,
    availableBytes: () -> Long = { primaryStorageAvailableBytes() },
    maxFileSize: Long = FileRepository.MAX_FILE_SIZE,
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
            return@post call.respondUploadError(
                HttpStatusCode.PayloadTooLarge,
                uploadError("file_too_large").put("limit_bytes", maxFileSize),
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
                return@post call.respondUploadError(
                    HttpStatusCode.InsufficientStorage,
                    uploadError("no_space").put("available_bytes", free),
                )
            }
        }

        var fileItem: PartData.FileItem? = null
        var multipart: MultiPartData? = null
        val savedId: String
        try {
            // Ktor's own per-part cap (formFieldLimit, 50 MiB by default in 3.0.3 —
            // it limits file parts too: DefaultTransformJvm → CIOMultipartDataBase
            // → parseMultipart(maxPartSize)) is raised above our limit so the
            // repository's counter (at maxFileSize) always fires first.
            multipart = call.receiveMultipart(formFieldLimit = maxFileSize + MULTIPART_LIMIT_HEADROOM)
            var fileName = ""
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
            }

            val item =
                fileItem ?: return@post call.respondUploadError(
                    HttpStatusCode.BadRequest,
                    uploadError("bad_request").put("name", FILE_FIELD),
                )

            // Blocking java.io bridge (ByteReadChannel.toInputStream) on the IO
            // pool: the repository writes to MediaStore with blocking streams.
            // FreeSpaceGuard re-checks the disk while streaming (chunked uploads
            // have no Content-Length to pre-check against).
            //
            // The declared length includes multipart framing, so it is passed to
            // the repository only when it cannot exceed the limit (a file sitting
            // right at the limit pushes Content-Length just over it — there the
            // size is genuinely unknown and the streaming counter decides).
            savedId =
                withContext(Dispatchers.IO) {
                    repository.saveFile(
                        fileName = fileName,
                        contentLength = bodyLength?.takeIf { it <= maxFileSize },
                        inputStream = { FreeSpaceGuard(partBodyStream(item), availableBytes) },
                        maxBytes = maxFileSize,
                    )
                }

            // The file is saved — consume whatever follows it: an unconsumed
            // multipart body can leave the parser suspended and hold the socket
            // (MultipartEvent docs). A failed drain never changes the response.
            drainTrailingParts(multipart)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FileRepository.FileSaveException) {
            // The write stopped mid-body (413/507): let the rest of the request
            // flow through the parser without touching the disk — otherwise the
            // parser is left suspended on the unread body, the channel gets
            // cancelled and the client may never see the error response.
            multipart?.let { drainTrailingParts(it) }
            val (status, json) = e.toUploadError(maxFileSize, availableBytes)
            return@post call.respondUploadError(status, json)
        } catch (e: Exception) {
            // Malformed multipart, oversized form field or an unreadable body are
            // client-side problems → bad_request; anything else stays opaque.
            if (e is IOException || e is BadRequestException || e is ContentTransformationException) {
                return@post call.respondUploadError(HttpStatusCode.BadRequest, uploadError("bad_request"))
            }
            return@post call.respondUploadError(HttpStatusCode.InternalServerError, uploadError("internal_error"))
        } finally {
            fileItem?.dispose()
        }

        val metadata =
            repository.getFileMetadata(savedId)
                ?: return@post call.respondUploadError(HttpStatusCode.InternalServerError, uploadError("internal_error"))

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

/** Headroom above [FileRepository.MAX_FILE_SIZE] for Ktor's own per-part guard. */
private const val MULTIPART_LIMIT_HEADROOM = 64L * 1024 * 1024

/** Free space must exceed the declared size by this percent (owner review: was 2×). */
private const val FREE_SPACE_MARGIN_PERCENT = 10L

/** Streaming guard: re-check free space every 16 MiB of file content. */
private const val FREE_SPACE_CHECK_INTERVAL = 16L * 1024 * 1024

private const val FILE_FIELD = "file"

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

/** Thrown by [FreeSpaceGuard]; mapped to 507 `no_space` through WriteFailed. */
private class UploadNoSpaceException : IOException("free space below the required margin")

/** `Cache-Control: no-store` + JSON body — for both success and error answers. */
private suspend fun ApplicationCall.respondUpload(
    status: HttpStatusCode,
    json: JSONObject,
) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(json.toString(), ContentType.Application.Json, status)
}

private suspend fun ApplicationCall.respondUploadError(
    status: HttpStatusCode,
    json: JSONObject,
) = respondUpload(status, json)

private fun uploadError(code: String): JSONObject = JSONObject().put("error", code)

/**
 * Map repository failures to the spec #1 error table. Messages never leave the
 * server — only the machine code and numeric data do.
 */
private fun FileRepository.FileSaveException.toUploadError(
    maxFileSize: Long,
    availableBytes: () -> Long,
): Pair<HttpStatusCode, JSONObject> =
    when (this) {
        is FileRepository.FileSaveException.FileTooLarge -> {
            HttpStatusCode.PayloadTooLarge to uploadError("file_too_large").put("limit_bytes", maxFileSize)
        }

        is FileRepository.FileSaveException.FileInsertFailed -> {
            HttpStatusCode.InternalServerError to uploadError("storage_unavailable")
        }

        is FileRepository.FileSaveException.WriteFailed -> {
            if (hasNoSpaceCause()) {
                Log.w(TAG, "upload: write failed: no space left", this)
                HttpStatusCode.InsufficientStorage to uploadError("no_space").put("available_bytes", availableBytes())
            } else {
                HttpStatusCode.InternalServerError to uploadError("storage_unavailable")
            }
        }

        is FileRepository.FileSaveException.InvalidFileName -> {
            // 999 name collisions — the request cannot be accepted as-is; the spec
            // has no 409, and a 500 would tell the client the server is broken.
            HttpStatusCode.BadRequest to uploadError("bad_request")
        }
    }

/**
 * Detect "no space left" without relying on a single source: the guard's own
 * exception, the errno on `ErrnoException`, and the libcore message as a last
 * resort (English, but errno is not propagated through MediaStore streams).
 */
private fun Throwable.hasNoSpaceCause(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        when {
            current is UploadNoSpaceException -> {
                return true
            }

            current is ErrnoException && current.errno == OsConstants.ENOSPC -> {
                return true
            }

            else -> {
                val message = current.message.orEmpty()
                if (message.contains("No space left") || message.contains("ENOSPC")) return true
            }
        }
        current = current.cause
    }
    return false
}

/**
 * Free bytes of the volume that holds `Downloads/dconnect/` (MediaStore.Downloads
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

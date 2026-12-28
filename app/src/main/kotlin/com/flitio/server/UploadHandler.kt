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
 * `POST /upload` — upload from the browser (spec #1, FR-3.x): multipart, one file per request; `dir` (#44) + `size` (#67) before `file`
 * (else ignored → 400); 413 file_too_large; free ≥ body + 10% (PR #22, chunked [FreeSpaceGuard]) → 507; machine-readable errors ([toUploadError]).
 */
fun Routing.uploadHandler(
    repository: FileStore,
    availableBytes: () -> Long = { primaryStorageAvailableBytes() },
    maxFileSize: Long = FileStore.MAX_FILE_SIZE,
) {
    post("/upload") {
        val bodyLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()

        // Fast path: `Content-Length > maxFileSize + slack` means the file itself
        // is over the limit — reject before reading a byte. A body within slack may
        // still hold an in-limit file (framing), so it falls through to the
        // repository's exact streaming check (authoritative for chunked/lying clients).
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

            // Blocking java.io bridge on the IO pool: the repository writes with
            // blocking streams; FreeSpaceGuard re-checks disk while streaming
            // (chunked has no Content-Length). `contentLength` is the `size` field,
            // never Content-Length (#67 — that counts multipart framing).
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
            // The response goes out FIRST (#34): with `Expect: 100-continue` the body
            // is still in flight when the store refuses — flush-on-write reaches the
            // client immediately (UploadExpectContinueTest). Then cancel the body, don't
            // drain (PR #36): release() runs a blocking discard() no timeout can interrupt.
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
 * RFC 5987 extended filename: `filename*=UTF-8''pct-encoded`. Ktor 3.0.3 reads only the plain `filename` parameter in
 * `originalFileName`, so clients sending the extended form are decoded here.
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
 * InputStream over the file part that never cancels the channel: closing `toInputStream()` would cancel `part.body` and fail the call
 * on a mid-body abort (413/507) — close drains instead (Ktor's `release()` pattern), plain close as fallback.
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
 * Consume the parts after the file so the parser isn't left suspended on the body; failures are swallowed — the upload already
 * succeeded and Ktor discards the rest when the call completes.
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
 * Streaming free-space guard for chunked uploads: every [FREE_SPACE_CHECK_INTERVAL] bytes abort when `free < bytesRead / 10` —
 * the same "+10%" rule as the pre-check, firing before the volume fills (never fires if the pre-check passed).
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
 * Thrown by [FreeSpaceGuard]; carries no text (#28 §4) — [hasNoSpaceCause]
 * in `ApiResponses.kt` detects it by type → 507 `no_space`.
 */
internal class UploadNoSpaceException : IOException(null as String?)

/**
 * Free bytes of the volume holding `Download/flitio/` (StatFs is per-volume); unreadable → not blocked — a real ENOSPC is caught by
 * [FreeSpaceGuard] while streaming.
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

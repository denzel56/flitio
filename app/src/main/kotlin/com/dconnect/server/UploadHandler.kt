package com.dconnect.server

import android.os.Environment
import android.os.StatFs
import com.dconnect.storage.FileRepository
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.ContentTransformationException
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Routing
import io.ktor.server.routing.post
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

/**
 * `POST /upload` — file upload from the browser (spec #1, FR-3.1…FR-3.6, FR-3b.7).
 *
 * Contract:
 *  - `multipart/form-data`, a single file per request under the `file` field;
 *  - the file is streamed to [FileRepository] (never buffered whole in memory);
 *  - limits: 2 GiB → 413 `file_too_large`, no `file` field → 400 `bad_request`,
 *    free space < 2× the declared size → 507 `no_space`;
 *  - every response carries `Cache-Control: no-store`;
 *  - errors are machine-readable only: `{"error":"<snake_case>"}` plus numeric/string
 *    data (`limit_bytes`, `name`) — never a message, never free text (spec #1).
 *
 * @param availableBytes free bytes of the primary external storage; injected so tests
 *   can exercise the 507 path without a real disk.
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
        // framing, so a body over limit + slack means the file itself is over
        // limit — reject before reading a byte. The streaming check inside
        // FileRepository remains authoritative for chunked or lying clients.
        if (bodyLength != null && bodyLength > maxFileSize + MULTIPART_OVERHEAD_SLACK) {
            return@post call.respondUploadError(
                HttpStatusCode.PayloadTooLarge,
                uploadError("file_too_large").put("limit_bytes", maxFileSize),
            )
        }

        // FR-3b.7: not enough room for the declared size (+ the same margin) → 507.
        // bodyLength is an upper bound of the file size, so the check is conservative.
        if (bodyLength != null) {
            val free = availableBytes()
            if (free < 2 * bodyLength) {
                return@post call.respondUploadError(
                    HttpStatusCode.InsufficientStorage,
                    uploadError("no_space").put("available_bytes", free),
                )
            }
        }

        var part: PartData.FileItem? = null
        val savedId: String
        try {
            // Ktor caps file parts at 50 MiB by default — raise it above our own
            // limit so the repository's counter (at maxFileSize) always fires first.
            val multipart = call.receiveMultipart(formFieldLimit = maxFileSize + MULTIPART_LIMIT_HEADROOM)
            var fileItem: PartData.FileItem? = null
            var fileName = ""
            while (true) {
                val next = multipart.readPart() ?: break
                // One file per request (FR-3.1): the first `file` field wins.
                // Other parts are skipped and disposed by the next readPart();
                // the found part is disposed in finally after the save.
                if (next is PartData.FileItem && next.name == FILE_FIELD) {
                    fileItem = next
                    fileName = next.originalFileName ?: ""
                    part = next
                    // Stop at the first file: the remaining body is the closing
                    // boundary (or extra parts of a non-conforming client).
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
            savedId =
                withContext(Dispatchers.IO) {
                    repository.saveFile(
                        fileName = fileName,
                        contentLength = bodyLength?.takeIf { it <= maxFileSize },
                        inputStream = { item.provider().toInputStream() },
                        maxBytes = maxFileSize,
                    )
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FileRepository.FileSaveException) {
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
            part?.dispose()
        }

        val metadata =
            repository.getFileMetadata(savedId)
                ?: return@post call.respondUploadError(HttpStatusCode.InternalServerError, uploadError("internal_error"))

        // Success: id, sanitized name, actual byte count, download URL (GET /files/{id}).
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

private const val FILE_FIELD = "file"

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
            if (isNoSpace()) {
                HttpStatusCode.InsufficientStorage to uploadError("no_space").put("available_bytes", availableBytes())
            } else {
                HttpStatusCode.InternalServerError to uploadError("storage_unavailable")
            }
        }

        is FileRepository.FileSaveException.InvalidFileName -> {
            HttpStatusCode.InternalServerError to uploadError("internal_error")
        }
    }

/** Best-effort ENOSPC detection: the cause message is English on Android/libcore. */
private fun Throwable.isNoSpace(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        val message = current.message.orEmpty()
        if (message.contains("No space left") || message.contains("ENOSPC")) return true
        current = current.cause
    }
    return false
}

/**
 * Free bytes where `Downloads/dconnect/` lives. When the value cannot be read the
 * upload is not blocked — a real ENOSPC surfaces later as `no_space` (507).
 */
@Suppress("DEPRECATION")
private fun primaryStorageAvailableBytes(): Long =
    try {
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        stat.availableBlocksLong * stat.blockSizeLong
    } catch (e: Exception) {
        Long.MAX_VALUE
    }

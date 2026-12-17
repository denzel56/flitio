package com.flitio.server

import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import com.flitio.storage.FileErrorCode
import com.flitio.storage.FileStoreException
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import org.json.JSONObject

/**
 * The single place where an error becomes an HTTP answer (issue #28 §4): one
 * enum entry = one machine code + one status, so the mapping can no longer
 * drift between `UploadHandler`, `HostValidation`, `StaticHandler` and this
 * file. The body is always `{"error":"<code>"}` plus optional numeric data —
 * never a human message, never free text (spec #1 language policy). Unknown
 * codes are the client's problem: it falls back to generic text by code.
 *
 * `Cache-Control: no-store` is added globally by [installNoStore], so error
 * answers carry it without per-handler work.
 */
internal enum class ApiError(
    val status: HttpStatusCode,
    val code: String,
) {
    NOT_FOUND(HttpStatusCode.NotFound, "not_found"),
    FORBIDDEN_HOST(HttpStatusCode.Forbidden, "forbidden_host"),
    FORBIDDEN_ORIGIN(HttpStatusCode.Forbidden, "forbidden_origin"),
    BAD_REQUEST(HttpStatusCode.BadRequest, "bad_request"),
    FILE_TOO_LARGE(HttpStatusCode.PayloadTooLarge, "file_too_large"),
    INVALID_PATH(HttpStatusCode.BadRequest, "invalid_path"),
    PATH_TOO_LONG(HttpStatusCode.BadRequest, "path_too_long"),
    NO_SPACE(HttpStatusCode.InsufficientStorage, "no_space"),
    STORAGE_UNAVAILABLE(HttpStatusCode.InternalServerError, "storage_unavailable"),
    INTERNAL_ERROR(HttpStatusCode.InternalServerError, "internal_error"),
}

/** Error answer: `{"error": code}` first, then the optional [data] fields. */
internal suspend fun ApplicationCall.respondApiError(
    error: ApiError,
    data: JSONObject? = null,
): Unit = respondApiError(error.status, JSONObject().put("error", error.code), data)

private suspend fun ApplicationCall.respondApiError(
    status: HttpStatusCode,
    json: JSONObject,
    data: JSONObject?,
) {
    // Set here as well as by the global [installNoStore]: route-level tests boot
    // handlers without the plugin, and the contract is "every response carries
    // no-store" (spec #1) — appendIfAbsent keeps a single value when both apply.
    response.header(HttpHeaders.CacheControl, "no-store")
    if (data != null) {
        // Copy field by field: android.org.json.JSONObject has no merge().
        val keys = data.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            json.put(key, data.get(key))
        }
    }
    respondText(json.toString(), ContentType.Application.Json, status)
}

/** Success JSON answer (`application/json` + the given status). */
internal suspend fun ApplicationCall.respondJson(
    status: HttpStatusCode,
    json: JSONObject,
) = respondText(json.toString(), ContentType.Application.Json, status)

/**
 * `POST /upload` failure → spec #1 error table: the ONE mapping of
 * [FileErrorCode] to an [ApiError] with its numeric data (issue #28 §4 —
 * messages never leave the server, only the code and numbers do).
 */
internal fun FileStoreException.toUploadError(
    maxFileSize: Long,
    availableBytes: () -> Long,
): Pair<ApiError, JSONObject?> =
    when (code) {
        FileErrorCode.FILE_TOO_LARGE -> {
            ApiError.FILE_TOO_LARGE to JSONObject().put("limit_bytes", maxFileSize)
        }

        FileErrorCode.FILE_INSERT_FAILED -> {
            ApiError.STORAGE_UNAVAILABLE to null
        }

        FileErrorCode.WRITE_FAILED -> {
            if (hasNoSpaceCause()) {
                Log.w("ApiResponses", "upload: write failed: no space left", this)
                ApiError.NO_SPACE to JSONObject().put("available_bytes", availableBytes())
            } else {
                ApiError.STORAGE_UNAVAILABLE to null
            }
        }

        // 999 name collisions — the request cannot be accepted as-is; the spec
        // has no 409, and a 500 would tell the client the server is broken.
        FileErrorCode.INVALID_FILE_NAME -> {
            ApiError.BAD_REQUEST to null
        }

        // Issue #44: an unsafe or over-long `dir` field — the client names the
        // cause instead of the generic network_error, no file bytes were read.
        FileErrorCode.INVALID_PATH -> {
            ApiError.INVALID_PATH to null
        }

        FileErrorCode.PATH_TOO_LONG -> {
            ApiError.PATH_TOO_LONG to null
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

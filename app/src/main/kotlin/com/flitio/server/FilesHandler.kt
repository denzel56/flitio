package com.flitio.server

import com.flitio.storage.FileStore
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytesWriter
import io.ktor.server.routing.Routing
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * File listing and download endpoints of spec #1 (issue #11):
 *
 *  - `GET /files` — `{"incoming":[…],"outgoing":[…]}`; empty arrays, never 404;
 *    element: `id, name, dir, size, mime, createdAt, url, direction` (`dir` is
 *    the folder inside `Download/flitio/`, '' at the root — issue #44);
 *  - `GET /files/{id}` — streaming download with mandatory `Content-Length` and
 *    RFC 6266/5987 `Content-Disposition`; `404 {"error":"not_found"}` for an id
 *    outside `^[a-f0-9]{6,32}$`, an unknown id, a hidden file or gone bytes;
 *  - `HEAD /files/{id}` — identical headers, no body;
 *  - `DELETE /files/{id}` — hide from the list (`204`); the file stays on disk
 *    (FR-3b.4/FR-3b.6 — the API never deletes user files).
 *
 * Depends on the [FileStore] interface only (issue #28 §3); every answer and
 * error goes through `respondApiError` (one code → status place, §4).
 * Every response carries `Cache-Control: no-store` (global [installNoStore]).
 */
fun Routing.filesHandler(repository: FileStore) {
    get("/files") {
        val incoming = JSONArray()
        val outgoing = JSONArray()
        for (metadata in repository.getVisibleFiles()) {
            val item =
                JSONObject()
                    .put("id", metadata.id)
                    .put("name", metadata.name)
                    .put("dir", metadata.dir)
                    .put("size", metadata.size)
                    .put("mime", metadata.mime.ifEmpty { FileStore.DEFAULT_MIME })
                    .put("createdAt", metadata.createdAt)
                    .put("url", "/files/${metadata.id}")
                    .put("direction", metadata.direction)
            if (metadata.direction == FileStore.DIRECTION_OUTGOING) {
                outgoing.put(item)
            } else {
                incoming.put(item)
            }
        }
        call.respondJson(HttpStatusCode.OK, JSONObject().put("incoming", incoming).put("outgoing", outgoing))
    }

    get("/files/{id}") { respondFileById(repository, headOnly = false) }
    head("/files/{id}") { respondFileById(repository, headOnly = true) }

    delete("/files/{id}") {
        val id = call.parameters["id"]
        if (id == null || !FILE_ID_PATTERN.matches(id)) {
            call.respondApiError(ApiError.NOT_FOUND)
        } else if (repository.hideFile(id)) {
            // Hide only: the bytes stay on disk (FR-3b.4), no purge parameter exists.
            call.respond(HttpStatusCode.NoContent)
        } else {
            call.respondApiError(ApiError.NOT_FOUND)
        }
    }
}

/** Spec #1: file ids are 6–32 lowercase hex chars (see [FileStore.FILE_ID_PATTERN]). */
private val FILE_ID_PATTERN = FileStore.FILE_ID_PATTERN

private const val DOWNLOAD_BUFFER_SIZE = 8 * 1024

/**
 * Shared body of `GET` and `HEAD /files/{id}`: validates the id, resolves the
 * file, then either streams it (GET) or answers with headers only (HEAD).
 */
private suspend fun RoutingContext.respondFileById(
    repository: FileStore,
    headOnly: Boolean,
) {
    val id = call.parameters["id"]
    if (id == null || !FILE_ID_PATTERN.matches(id)) {
        call.respondApiError(ApiError.NOT_FOUND)
        return
    }
    val opened = repository.openFile(id)
    if (opened == null) {
        call.respondApiError(ApiError.NOT_FOUND)
        return
    }

    val contentType = contentTypeFor(opened.metadata.mime)
    // Set before respond(): response headers are merged into every answer.
    call.response.header(HttpHeaders.ContentDisposition, contentDisposition(opened.metadata.name))
    // Range requests are out of MVP scope (spec #1): tell the client explicitly
    // instead of letting it discover mid-download that resume is impossible.
    call.response.header(HttpHeaders.AcceptRanges, "none")

    if (headOnly) {
        // Probe that the bytes still exist so HEAD and GET agree on 404/200.
        val probe = opened.openStream()
        if (probe == null) {
            call.respondApiError(ApiError.NOT_FOUND)
            return
        }
        probe.close()
        call.respond(
            object : OutgoingContent.NoContent() {
                override val contentType: ContentType = contentType
                override val contentLength: Long = opened.size
            },
        )
        return
    }

    val input = opened.openStream()
    if (input == null) {
        call.respondApiError(ApiError.NOT_FOUND)
        return
    }
    try {
        // Streaming copy with backpressure: heap stays flat regardless of file
        // size (NFR); contentLength pins the mandatory Content-Length header.
        call.respondBytesWriter(contentType, HttpStatusCode.OK, opened.size) {
            withContext(Dispatchers.IO) {
                input.use { source ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
                    while (true) {
                        val read = source.read(buffer)
                        if (read <= 0) break
                        writeFully(buffer, 0, read)
                    }
                }
            }
        }
    } catch (e: Throwable) {
        try {
            input.close()
        } catch (closeError: Exception) {
            // secondary failure during cleanup — the response already failed
        }
        throw e
    }
}

/** Stored MIME → response Content-Type, spec #1 fallback `application/octet-stream`. */
private fun contentTypeFor(mime: String): ContentType =
    if (mime.isEmpty()) {
        ContentType.Application.OctetStream
    } else {
        try {
            ContentType.parse(mime)
        } catch (e: Exception) {
            ContentType.Application.OctetStream
        }
    }

/**
 * `Content-Disposition: attachment; filename="…"; filename*=UTF-8''<pct>`
 * (issue #11). The extended parameter carries the exact UTF-8 name (Cyrillic,
 * emoji); the plain `filename` is an ASCII-only fallback for legacy clients —
 * non-ASCII, quotes and backslashes become `_` so the quoted string cannot break.
 */
internal fun contentDisposition(fileName: String): String {
    val fallback =
        fileName
            .map { c ->
                if (c.code in 0x20..0x7E && c != '"' && c != '\\') c else '_'
            }.joinToString("")
    return "attachment; filename=\"$fallback\"; filename*=UTF-8''${percentEncodeUtf8(fileName)}"
}

/** RFC 5987 attr-char set: ALPHA / DIGIT / !#$&+-.^_`|~ — everything else %XX. */
private fun percentEncodeUtf8(value: String): String {
    val out = StringBuilder(value.length * 3)
    for (byte in value.toByteArray(Charsets.UTF_8)) {
        val c = byte.toInt() and 0xFF
        val isAlpha = c in 0x41..0x5A || c in 0x61..0x7A
        val isDigit = c in 0x30..0x39
        val ch = c.toChar()
        if (isAlpha || isDigit || "!#$&+-.^_`|~".contains(ch)) {
            out.append(ch)
        } else {
            out.append('%')
            out.append("%02X".format(c))
        }
    }
    return out.toString()
}

package com.dconnect.server

import android.content.Context
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Routing
import io.ktor.server.routing.get
import java.io.IOException

/**
 * Serves the frontend from APK `assets/` (spec #1: `GET /` serves `index.html`;
 * the assets subtree serves static files; issue #11 step is a bilingual
 * placeholder — the real client arrives with #6).
 *
 * Android assets are NOT classpath resources, so Ktor's `staticResources()`
 * cannot see them — reads go through [android.content.res.AssetManager].
 * Asset paths are constrained to relative segments (`..` rejected) so a
 * crafted URL can never walk out of `assets/`.
 */
class StaticHandler(
    private val context: Context,
) {
    /** `index.html` bytes or null when the asset is missing. */
    fun indexHtml(): ByteArray? = readAsset(INDEX_HTML)

    /**
     * Asset bytes for a `/assets/<path>` URL, or null for a missing file or a
     * path with traversal segments.
     */
    fun asset(path: String): ByteArray? {
        if (path.isEmpty()) return null
        val segments = path.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        return readAsset(segments.joinToString("/"))
    }

    private fun readAsset(name: String): ByteArray? =
        try {
            context.assets.open(name).use { it.readBytes() }
        } catch (e: IOException) {
            null
        }

    companion object {
        const val INDEX_HTML = "index.html"
    }
}

/** Route registration: `/` serves the placeholder page; the assets subtree serves static files. */
fun Routing.staticHandler(assets: StaticHandler) {
    get("/") {
        val bytes = assets.indexHtml()
        if (bytes == null) {
            call.respondApiError(HttpStatusCode.NotFound, "not_found")
        } else {
            call.respondBytes(bytes, ContentType.Text.Html.withCharset(Charsets.UTF_8), HttpStatusCode.OK)
        }
    }

    get("/assets/{path...}") {
        val segments = call.parameters.getAll("path").orEmpty()
        val bytes = assets.asset(segments.joinToString("/"))
        if (bytes == null) {
            call.respondApiError(HttpStatusCode.NotFound, "not_found")
        } else {
            call.respondBytes(bytes, contentTypeForAsset(segments.lastOrNull().orEmpty()), HttpStatusCode.OK)
        }
    }
}

/** Extension → Content-Type for frontend assets; fallback `application/octet-stream`. */
private fun contentTypeForAsset(fileName: String): ContentType {
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "html", "htm" -> ContentType.Text.Html.withCharset(Charsets.UTF_8)
        "css" -> ContentType.Text.CSS.withCharset(Charsets.UTF_8)
        "js", "mjs" -> ContentType("text", "javascript").withCharset(Charsets.UTF_8)
        "json" -> ContentType.Application.Json.withCharset(Charsets.UTF_8)
        "svg" -> ContentType("image", "svg+xml")
        "png" -> ContentType.Image.PNG
        "jpg", "jpeg" -> ContentType.parse("image/jpeg")
        "gif" -> ContentType.parse("image/gif")
        "webp" -> ContentType.parse("image/webp")
        "ico" -> ContentType.parse("image/x-icon")
        "txt", "text" -> ContentType.Text.Plain.withCharset(Charsets.UTF_8)
        "woff" -> ContentType.parse("font/woff")
        "woff2" -> ContentType.parse("font/woff2")
        "map" -> ContentType.Application.Json
        else -> ContentType.Application.OctetStream
    }
}

package com.dconnect.server

import android.content.Context
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.application.install
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.Routing
import io.ktor.server.routing.RoutingHandler
import io.ktor.server.routing.get
import io.ktor.server.routing.head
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

/**
 * Route registration (spec #1 + issue #6):
 *  - `GET /` serves `index.html`;
 *  - `GET /assets/<path>` serves the assets subtree (the spec #1 route);
 *  - `GET /<path>` serves root-relative page files: `index.html` references
 *    its css/js with relative paths (owner decision in PR #24 — the page must
 *    also render when opened straight from disk), so a page served at `/`
 *    requests `/styles.css` and `/js/app.js`;
 *  - `HEAD` mirrors every GET route with headers only (RFC 9110) — Ktor's own
 *    `static()` installs the same auto-HEAD; without it `HEAD /` answered 405
 *    (found by `scripts/smoke-test.sh` during the issue #34 device check).
 *
 * The tailcard route cannot shadow the API: Ktor resolves overlaps by selector
 * quality — constant 1.0 > parameter 0.8 > tailcard 0.1 — so `/status`,
 * `/files`, `/files/{id}` and the `/assets/` subtree keep their own handlers
 * (covered by StaticHandlerTest).
 */
fun Routing.staticHandler(assets: StaticHandler) {
    // One handler per path shape, shared by the GET and HEAD registrations so
    // the two methods can never drift apart (autoHead answers the same bytes
    // with the body stripped).
    val serveIndex: RoutingHandler = { respondIndex(call, assets) }

    val serveAsset: RoutingHandler = {
        respondAsset(call, assets, call.parameters.getAll("path").orEmpty())
    }

    // An empty tailcard can match `/` as well; the page answer must not
    // depend on the quality race between the two registrations.
    val serveRoot: RoutingHandler = {
        val segments = call.parameters.getAll("path").orEmpty()
        if (segments.isEmpty()) {
            respondIndex(call, assets)
        } else {
            respondAsset(call, assets, segments)
        }
    }

    get("/", serveIndex)
    autoHead("/", serveIndex)

    get("/assets/{path...}", serveAsset)
    autoHead("/assets/{path...}", serveAsset)

    get("/{path...}", serveRoot)
    autoHead("/{path...}", serveRoot)
}

/**
 * HEAD mirror of a GET route: same status, headers and `Content-Length`, no
 * body (RFC 9110 §9.3.2). Ktor's `static()` builds this from
 * `StaticContentAutoHead`; our custom routes get the equivalent scoped plugin.
 */
private fun Route.autoHead(
    path: String,
    body: RoutingHandler,
): Route = head(path, body).also { it.install(DconnectStaticAutoHead) }

/**
 * Route-scoped auto-HEAD, a copy of Ktor's private `StaticContentAutoHead`:
 * wraps the outgoing content into a headers-only twin right before the send,
 * so success answers and `not_found` errors are both body-less under HEAD.
 */
private val DconnectStaticAutoHead =
    createRouteScopedPlugin("dconnectStaticAutoHead") {
        class HeadResponse(
            private val original: OutgoingContent,
        ) : OutgoingContent.NoContent() {
            override val status: HttpStatusCode? get() = original.status
            override val contentType: ContentType? get() = original.contentType
            override val contentLength: Long? get() = original.contentLength
            override val headers: Headers get() = original.headers
        }

        on(ResponseBodyReadyForSend) { call, content ->
            check(call.request.local.method == HttpMethod.Head)
            if (content is OutgoingContent.ReadChannelContent) content.readFrom().cancel(null)
            if (content !is OutgoingContent.NoContent) transformBodyTo(HeadResponse(content))
        }
    }

/** `GET /` answer: `index.html` bytes or `404 not_found`. */
private suspend fun respondIndex(
    call: ApplicationCall,
    assets: StaticHandler,
) {
    val bytes = assets.indexHtml()
    if (bytes == null) {
        call.respondApiError(ApiError.NOT_FOUND)
    } else {
        call.respondBytes(bytes, ContentType.Text.Html.withCharset(Charsets.UTF_8), HttpStatusCode.OK)
    }
}

/** Answer with an asset addressed by URL segments, or `404 not_found` (missing/traversal). */
private suspend fun respondAsset(
    call: ApplicationCall,
    assets: StaticHandler,
    segments: List<String>,
) {
    val bytes = assets.asset(segments.joinToString("/"))
    if (bytes == null) {
        call.respondApiError(ApiError.NOT_FOUND)
    } else {
        call.respondBytes(bytes, contentTypeForAsset(segments.lastOrNull().orEmpty()), HttpStatusCode.OK)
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

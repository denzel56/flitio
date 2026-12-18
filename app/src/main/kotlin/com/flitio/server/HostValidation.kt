package com.flitio.server

import com.flitio.BuildConfig
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.request.httpMethod

/** Header name browsers use to flag cross-site requests (not in ktor's HttpHeaders). */
private const val SEC_FETCH_SITE = "Sec-Fetch-Site"

/** `host[:port]` split; `port` is null when the header carries none. */
private class Authority(
    val host: String,
    val port: Int?,
)

/**
 * Split a `Host` or an `Origin` authority into host and port. Returns null for
 * a missing, empty or malformed value: several colons without brackets (bare
 * IPv6), a non-numeric port, an unclosed `[`, userinfo or path junk.
 */
private fun parseAuthority(header: String?): Authority? {
    if (header == null) return null
    val trimmed = header.trim()
    if (trimmed.isEmpty()) return null

    if (trimmed.startsWith("[")) {
        // Bracketed IPv6: "[::1]" or "[fd00::1]:17321"
        val end = trimmed.indexOf(']')
        if (end <= 1) return null
        val host = trimmed.substring(1, end)
        val rest = trimmed.substring(end + 1)
        return when {
            rest.isEmpty() -> {
                Authority(host, null)
            }

            rest.startsWith(":") && rest.substring(1).all { it in '0'..'9' } && rest.length > 1 -> {
                Authority(host, rest.substring(1).toIntOrNull())
            }

            else -> {
                null
            }
        }
    }

    val firstColon = trimmed.indexOf(':')
    if (firstColon == -1) return Authority(trimmed, null)
    // Several colons and no brackets: malformed IPv6, never sent by browsers.
    if (firstColon != trimmed.lastIndexOf(':')) return null
    val portPart = trimmed.substring(firstColon + 1)
    if (portPart.isEmpty() || portPart.any { it !in '0'..'9' }) return null
    return Authority(trimmed.substring(0, firstColon), portPart.toIntOrNull())
}

/** `Origin: scheme://host[:port]` — never a path, query or the literal `null`. */
private fun parseOrigin(origin: String): Authority? {
    val schemeEnd = origin.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = origin.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return null
    val authority = origin.substring(schemeEnd + 3)
    if (authority.isEmpty() || authority.any { it == '/' || it == '?' || it == '#' }) return null
    val parsed = parseAuthority(authority) ?: return null
    // Resolve the scheme default so Origin and Host can be compared as numbers.
    return Authority(parsed.host, parsed.port ?: if (scheme == "https") 443 else 80)
}

/**
 * Stage 1 of [installRequestGuard]: the FR-6.2 `Host` allowlist.
 */
internal fun isAllowedHost(hostHeader: String?): Boolean {
    val authority = parseAuthority(hostHeader) ?: return false
    val normalized = authority.host.lowercase()
    if (normalized.isEmpty()) return false

    if (normalized == "localhost" || normalized.endsWith(".localhost")) return true
    if (normalized.endsWith(".local")) return true
    if (isPrivateIpv4(normalized)) return true
    if (isPrivateIpv6(normalized)) return true
    return false
}

/**
 * Stage 2 of [installRequestGuard]: the request must come from the same
 * authority the server is addressed by (spec #1 R4 — the actual DNS-rebinding
 * vector; see the class KDoc). A missing/empty `Origin` is allowed (non-browser
 * clients and top-level GET navigations do not send one); anything else must
 * parse as `http(s)://<host>` with the same host and port as `Host`.
 */
internal fun isAllowedOrigin(
    origin: String?,
    hostHeader: String?,
): Boolean {
    if (origin == null) return true
    val trimmed = origin.trim()
    if (trimmed.isEmpty()) return true

    val parsedOrigin = parseOrigin(trimmed) ?: return false
    val parsedHost = parseAuthority(hostHeader) ?: return false
    if (!parsedOrigin.host.equals(parsedHost.host, ignoreCase = true)) return false
    // Host without a port defaults to 80 (RFC 7230); Origin defaults are
    // resolved by parseOrigin (http 80 / https 443).
    return parsedOrigin.port == (parsedHost.port ?: 80)
}

/**
 * Third stage of [installRequestGuard]: the port in `Host` must be the port the
 * server actually listens on (issue #49: the engine passes the port it bound;
 * the [BuildConfig.SERVER_PORT] default is only for contract tests and the
 * fallback, absent → 80 per RFC 7230). Without this a `Host: 192.168.1.42:9999`
 * + `Origin: http://192.168.1.42:9999` pair would agree with each other and
 * pass the origin check (PR #23 iteration-2 review, item 2). Out-of-range or
 * junk ports (`0`, `70000`, `abc`) never match either.
 */
internal fun isExpectedPort(
    hostHeader: String?,
    port: Int,
): Boolean {
    val authority = parseAuthority(hostHeader) ?: return false
    return (authority.port ?: 80) == port
}

/** RFC1918 + loopback (`adb forward` smoke tests connect through 127.0.0.1). */
private fun isPrivateIpv4(host: String): Boolean {
    val parts = host.split('.')
    if (parts.size != 4) return false
    val octets = IntArray(4)
    for (i in 0..3) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) return false
        val value = part.toInt()
        if (value > 255) return false
        octets[i] = value
    }
    return when (octets[0]) {
        10 -> true

        // 10.0.0.0/8
        127 -> true

        // 127.0.0.0/8 loopback
        192 -> octets[1] == 168

        // 192.168.0.0/16
        172 -> octets[1] in 16..31

        // 172.16.0.0/12
        else -> false
    }
}

/** Loopback, unique-local (fc00::/7) and link-local (fe80::/10). */
private fun isPrivateIpv6(host: String): Boolean {
    val bare = host.substringBefore('%') // drop zone id, e.g. fe80::1%wlan0
    if (bare == "::1" || bare == "0:0:0:0:0:0:0:1") return true
    if (bare.startsWith("fc") || bare.startsWith("fd")) return true
    if (bare.startsWith("fe8") || bare.startsWith("fe9") || bare.startsWith("fea") || bare.startsWith("feb")) return true
    return false
}

/**
 * Request guard for spec #1 FR-6.2 / R4 (issue #11, PR #23 review) — three
 * checks, all run at the [ApplicationCallPipeline.Plugins] phase, strictly
 * before routing (Call phase), so a rejected request never reaches a handler:
 *
 *  1. **`Host` allowlist** (FR-6.2): only hosts a LAN browser legitimately uses:
 *     `*.local` (the mDNS name), `localhost` / `*.localhost`, private and
 *     loopback IPv4 (`10/8`, `127/8`, `172.16/12`, `192.168/16`), private /
 *     loopback / link-local IPv6 (`::1`, `fc00::/7`, `fe80::/10`).
 *     Anything else — including a missing or malformed `Host` — gets
 *     `403 forbidden_host` (spec #1 error table).
 *
 *  2. **Port match** ([isExpectedPort]): `Host` must name the port the server
 *     listens on — the one [com.flitio.server.ServerEngine] actually bound
 *     (issue #49), so a `Host`/`Origin` pair agreeing on a foreign port cannot
 *     slip through stage 1 + 3. `403 forbidden_host`.
 *
 *  3. **Cross-origin check** (R4): `Host` alone does not stop DNS-rebinding —
 *     an internet page can `fetch()` the LAN address directly, where `Host`
 *     is a perfectly legal private IP. A request whose `Origin` names a
 *     different authority than `Host` is rejected with `403 forbidden_origin`,
 *     and a non-GET/HEAD marked `Sec-Fetch-Site: cross-site` is rejected too
 *     (belt and braces for `POST /upload` / `DELETE`, which a page can fire
 *     without a CORS preflight). No `Origin` → allowed: `curl`, `adb` smoke
 *     tests and top-level GET navigations (the saved-tab flow) send none.
 *
 * On rejection the pipeline is [io.ktor.util.pipeline.PipelineContext.finish]ed
 * after the `403` answer, exactly like Ktor's own `verifyHostHeader`. Rejected
 * requests do not refresh the activity counter registered after this
 * interceptor (see [ServerEngine]).
 *
 * [port] defaults to `BuildConfig.SERVER_PORT` only for contract tests that
 * pin `Host: …:17321`; the engine passes the port it actually bound (#49).
 */
internal fun Application.installRequestGuard(port: Int = BuildConfig.SERVER_PORT) {
    intercept(ApplicationCallPipeline.Plugins) {
        val host = call.request.headers[HttpHeaders.Host]
        if (!isAllowedHost(host)) {
            call.respondApiError(ApiError.FORBIDDEN_HOST)
            finish()
            return@intercept
        }
        if (!isExpectedPort(host, port)) {
            call.respondApiError(ApiError.FORBIDDEN_HOST)
            finish()
            return@intercept
        }
        if (!isAllowedOrigin(call.request.headers[HttpHeaders.Origin], host)) {
            call.respondApiError(ApiError.FORBIDDEN_ORIGIN)
            finish()
            return@intercept
        }
        val method = call.request.httpMethod
        val crossSite =
            method != HttpMethod.Get && method != HttpMethod.Head &&
                call.request.headers[SEC_FETCH_SITE]?.equals("cross-site", ignoreCase = true) == true
        if (crossSite) {
            // A browser explicitly marking a write (upload, DELETE) as cross-site
            // never reaches a handler, even though Origin already caught it above.
            call.respondApiError(ApiError.FORBIDDEN_ORIGIN)
            finish()
        }
    }
}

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
 * Split a `Host`/`Origin` authority into host and port; null for missing,
 * empty or malformed values (bare IPv6, bad port, unclosed `[`, junk).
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
 * Stage 2 of [installRequestGuard]: same authority as `Host` (spec #1 R4).
 * Missing/empty `Origin` allowed (curl, top-level GET); else host+port must match.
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
 * Stage 3: the `Host` port must be the port the server bound (issue #49) — else a `Host`/`Origin` pair on a foreign port passes
 * stages 1+3 (PR #23 iteration-2, item 2). Junk ports (`0`, `70000`, `abc`) never match.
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
 * Request guard for spec #1 FR-6.2 / R4 (issue #11, PR #23 review): [isAllowedHost] + [isExpectedPort] + [isAllowedOrigin] at the
 * Plugins phase, before routing; rejected → `finish()` after the 403, counters untouched. [port] defaults to `BuildConfig.SERVER_PORT` for contract tests.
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

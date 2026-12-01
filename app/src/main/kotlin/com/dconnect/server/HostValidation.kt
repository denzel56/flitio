package com.dconnect.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call

/**
 * FR-6.2 / issue #11 — DNS-rebinding protection: only hosts a LAN browser
 * legitimately uses are accepted before routing runs:
 *
 *  - `*.local` — the mDNS name (`dconnect-ab12.local`, with or without port);
 *  - `localhost` / `*.localhost`;
 *  - private and loopback IPv4 (`10/8`, `127/8`, `172.16/12`, `192.168/16`);
 *  - private/loopback/link-local IPv6 (`::1`, `fc00::/7`, `fe80::/10`).
 *
 * Anything else — including a missing or malformed `Host` — is rejected with
 * `403 forbidden_host` (spec #1 error table) before the request reaches any
 * handler. Rejected requests do not refresh the activity counter registered
 * after this interceptor (see [ServerEngine]).
 */
internal fun isAllowedHost(hostHeader: String?): Boolean {
    if (hostHeader == null) return false
    val trimmed = hostHeader.trim()
    if (trimmed.isEmpty()) return false

    val host: String
    if (trimmed.startsWith("[")) {
        // Bracketed IPv6: "[::1]" or "[fd00::1]:17321"
        val end = trimmed.indexOf(']')
        if (end <= 1) return false
        host = trimmed.substring(1, end)
    } else {
        val firstColon = trimmed.indexOf(':')
        val lastColon = trimmed.lastIndexOf(':')
        host =
            when {
                firstColon == -1 -> trimmed

                // Exactly one colon means "host:port" (hostname or IPv4).
                firstColon == lastColon -> trimmed.substring(0, firstColon)

                // Several colons and no brackets: malformed IPv6, never sent by browsers.
                else -> return false
            }
    }
    if (host.isEmpty()) return false
    val normalized = host.lowercase()

    if (normalized == "localhost" || normalized.endsWith(".localhost")) return true
    if (normalized.endsWith(".local")) return true
    if (isPrivateIpv4(normalized)) return true
    if (isPrivateIpv6(normalized)) return true
    return false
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
 * Installs the `Host` allowlist check at the [ApplicationCallPipeline.Plugins]
 * phase — strictly before routing (Call phase), so a rejected request never
 * reaches a handler. On rejection the pipeline is [io.ktor.util.pipeline.PipelineContext.finish]ed
 * after the `403` answer, exactly like Ktor's own `verifyHostHeader`.
 */
internal fun Application.installHostValidation() {
    intercept(ApplicationCallPipeline.Plugins) {
        if (!isAllowedHost(call.request.headers[HttpHeaders.Host])) {
            call.respondApiError(HttpStatusCode.Forbidden, "forbidden_host")
            finish()
        }
    }
}

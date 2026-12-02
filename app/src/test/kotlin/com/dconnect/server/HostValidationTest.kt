package com.dconnect.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract of [isAllowedHost] (spec #1 FR-6.2, issue #11): `*.local`, `localhost`
 * and private/loopback addresses pass; anything else is rejected with 403.
 * [isAllowedOrigin] is the second stage of the same guard (PR #23 review):
 * the request must come from the authority `Host` names.
 */
class HostValidationTest {
    @Test
    fun `mdns names are allowed with and without port`() {
        assertTrue(isAllowedHost("dconnect-ab12.local"))
        assertTrue(isAllowedHost("dconnect-ab12.local:17321"))
        assertTrue(isAllowedHost("DCONNECT-AB12.LOCAL"))
    }

    @Test
    fun `localhost is allowed with and without port`() {
        assertTrue(isAllowedHost("localhost"))
        assertTrue(isAllowedHost("localhost:17321"))
        assertTrue(isAllowedHost("foo.localhost"))
    }

    @Test
    fun `loopback and private ipv4 are allowed`() {
        assertTrue(isAllowedHost("127.0.0.1"))
        assertTrue(isAllowedHost("127.0.0.1:17321"))
        assertTrue(isAllowedHost("10.0.0.5"))
        assertTrue(isAllowedHost("172.16.0.9:17321"))
        assertTrue(isAllowedHost("192.168.1.42"))
        assertTrue(isAllowedHost("192.168.1.42:17321"))
    }

    @Test
    fun `loopback and private ipv6 are allowed`() {
        assertTrue(isAllowedHost("[::1]"))
        assertTrue(isAllowedHost("[::1]:17321"))
        assertTrue(isAllowedHost("[fd00::1]:17321"))
        assertTrue(isAllowedHost("[fe80::1%25wlan0]"))
    }

    @Test
    fun `public hosts are rejected`() {
        assertFalse(isAllowedHost("evil.com"))
        assertFalse(isAllowedHost("evil.com:17321"))
        assertFalse(isAllowedHost("dconnect-ab12.local.evil.com"))
        assertFalse(isAllowedHost("8.8.8.8:17321"))
        assertFalse(isAllowedHost("172.32.0.1"))
        assertFalse(isAllowedHost("attacker.notlocal"))
    }

    @Test
    fun `missing or malformed host is rejected`() {
        assertFalse(isAllowedHost(null))
        assertFalse(isAllowedHost(""))
        assertFalse(isAllowedHost("   "))
        assertFalse(isAllowedHost("[]"))
        assertFalse(isAllowedHost("::1"))
        assertFalse(isAllowedHost("not a host"))
        // userinfo/junk after the host is malformed, never sent by browsers
        assertFalse(isAllowedHost("127.0.0.1@evil.com"))
        assertFalse(isAllowedHost("127.0.0.1:80:90"))
        assertFalse(isAllowedHost("localhost:abc"))
    }

    // ------------------------------------------------------------------ Origin

    @Test
    fun `missing or empty origin is allowed`() {
        // curl, adb smoke tests and top-level GET navigations send no Origin
        assertTrue(isAllowedOrigin(null, "localhost"))
        assertTrue(isAllowedOrigin("", "localhost"))
        assertTrue(isAllowedOrigin("   ", "localhost:17321"))
    }

    @Test
    fun `origin matching the host authority is allowed`() {
        assertTrue(isAllowedOrigin("http://localhost", "localhost"))
        assertTrue(isAllowedOrigin("http://localhost:17321", "localhost:17321"))
        assertTrue(isAllowedOrigin("http://192.168.1.42:17321", "192.168.1.42:17321"))
        assertTrue(isAllowedOrigin("http://dconnect-ab12.local:17321", "dconnect-ab12.local:17321"))
        assertTrue(isAllowedOrigin("http://[::1]:17321", "[::1]:17321"))
        assertTrue(isAllowedOrigin("HTTP://LOCALHOST:17321", "localhost:17321"))
    }

    @Test
    fun `foreign origin is rejected`() {
        // The DNS-rebinding read vector: an internet page fetches the LAN address
        assertFalse(isAllowedOrigin("http://evil.com", "192.168.1.42:17321"))
        assertFalse(isAllowedOrigin("http://192.168.1.43:17321", "192.168.1.42:17321"))
        // same host, different port — a different origin
        assertFalse(isAllowedOrigin("http://localhost:8080", "localhost:17321"))
        // opaque origin (sandboxed iframe / file://) and non-http schemes
        assertFalse(isAllowedOrigin("null", "localhost"))
        assertFalse(isAllowedOrigin("file://", "localhost"))
        assertFalse(isAllowedOrigin("http://evil.com/path", "localhost"))
        // nothing to compare against
        assertFalse(isAllowedOrigin("http://localhost", null))
    }

    // ------------------------------------------------------------------- Port

    @Test
    fun `host port must match the server port`() {
        assertTrue(isExpectedPort("localhost:17321", 17321))
        assertTrue(isExpectedPort("192.168.1.42:17321", 17321))
        assertTrue(isExpectedPort("[::1]:17321", 17321))
        // An absent port implies 80 (RFC 7230) — never the server's port
        assertFalse(isExpectedPort("localhost", 17321))
        assertFalse(isExpectedPort("localhost:8080", 17321))
        // Foreign, out-of-range and junk ports never match
        assertFalse(isExpectedPort("192.168.1.42:9999", 17321))
        assertFalse(isExpectedPort("192.168.1.42:70000", 17321))
        assertFalse(isExpectedPort("192.168.1.42:0", 17321))
        assertFalse(isExpectedPort(null, 17321))
        assertFalse(isExpectedPort("not a host", 17321))
        // A server on the default port accepts an absent one
        assertTrue(isExpectedPort("localhost", 80))
    }
}

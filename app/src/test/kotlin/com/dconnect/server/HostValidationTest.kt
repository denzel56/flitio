package com.dconnect.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract of [isAllowedHost] (spec #1 FR-6.2, issue #11): `*.local`, `localhost`
 * and private/loopback addresses pass; anything else is rejected with 403.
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
    }
}

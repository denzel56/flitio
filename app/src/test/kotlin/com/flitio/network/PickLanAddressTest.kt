package com.dconnect.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * [pickLanAddress] — the only non-trivial logic of `App.serverAddress` without
 * a test before PR #26 review (item 6): site-local preferred over public,
 * loopback/link-local/IPv6 dropped, empty input → null.
 */
class PickLanAddressTest {
    private fun ipv4(host: String): InetAddress = InetAddress.getByName(host)

    @Test
    fun `empty list returns null`() {
        assertNull(pickLanAddress(emptyList()))
    }

    @Test
    fun `site-local is preferred regardless of order`() {
        val public = ipv4("8.8.8.8")
        val siteLocal = ipv4("192.168.1.42")
        assertEquals(
            "192.168.1.42",
            pickLanAddress(listOf(public, siteLocal)),
        )
        assertEquals(
            "192.168.1.42",
            pickLanAddress(listOf(siteLocal, public)),
        )
    }

    @Test
    fun `loopback and link-local are dropped`() {
        assertNull(
            pickLanAddress(
                listOf(
                    ipv4("127.0.0.1"),
                    ipv4("169.254.7.7"),
                ),
            ),
        )
    }

    @Test
    fun `public ipv4 is the fallback when no site-local exists`() {
        assertEquals(
            "8.8.8.8",
            pickLanAddress(listOf(ipv4("8.8.8.8"), ipv4("1.1.1.1"))),
        )
    }

    @Test
    fun `ipv6 addresses are ignored`() {
        val v6Local = InetAddress.getByName("fd00::1")
        val v6Global = InetAddress.getByName("2001:4860:4860::8888")
        assertTrue(v6Local is Inet6Address)

        assertNull(pickLanAddress(listOf(v6Local, v6Global)))

        // …unless an IPv4 is present alongside.
        assertEquals(
            "10.0.0.5",
            pickLanAddress(listOf(v6Global, ipv4("10.0.0.5"))),
        )
    }

    @Test
    fun `ten eight and one-ninety-two site-local ranges all win`() {
        for (host in listOf("10.1.2.3", "172.16.9.9", "192.168.0.1")) {
            assertEquals(host, pickLanAddress(listOf(ipv4("8.8.8.8"), ipv4(host))))
        }
    }

    @Test
    fun `result is the ipv4 host literal`() {
        assertEquals("172.31.255.1", pickLanAddress(listOf(ipv4("172.31.255.1"))))
        assertTrue(InetAddress.getByName(pickLanAddress(listOf(ipv4("10.0.0.1")))!!) is Inet4Address)
    }
}

package com.dconnect.mdns

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * Wire format of the A-record responder (issue #14, variant B) — the pure
 * [parseDnsQuery]/[buildAResponse] functions plus one end-to-end exchange over
 * a real socket (bound to an ephemeral port, queried unicast with the QU bit,
 * so no multicast route is needed for the assertion).
 */
class MdnsResponderTest {
    // ------------------------------------------------------------- wire format

    /** A standard single-question query for [name]; QU bit → unicast answer. */
    private fun query(
        name: String,
        type: Int = 1,
        qu: Boolean = false,
        id: Int = 0x4242,
        caseRandomized: Boolean = false,
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write((id shr 8) and 0xFF)
        out.write(id and 0xFF)
        out.write(0x00) // flags: standard query, RD=0
        out.write(0x00)
        out.write(0x00)
        out.write(0x01) // QDCOUNT=1
        out.write(0x00)
        out.write(0x00) // ANCOUNT
        out.write(0x00)
        out.write(0x00) // NSCOUNT
        out.write(0x00)
        out.write(0x00) // ARCOUNT
        for (label in name.split('.')) {
            val text = if (caseRandomized) label.uppercase() else label
            val bytes = text.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.write((type shr 8) and 0xFF)
        out.write(type and 0xFF)
        val qClass = if (qu) 0x8001 else 0x0001
        out.write((qClass shr 8) and 0xFF)
        out.write(qClass and 0xFF)
        return out.toByteArray()
    }

    @Test
    fun `parse reads a standard query`() {
        val question = parseDnsQuery(query("dconnect-ab12.local", qu = true))!!

        assertEquals("dconnect-ab12.local", question.name)
        assertEquals(1, question.type)
        assertEquals(0x4242, question.id)
        assertTrue(question.classIn)
        assertTrue(question.expectsUnicast)
        assertEquals(query("dconnect-ab12.local", qu = true).size, question.questionEnd)
    }

    @Test
    fun `parse lowercases case-randomized names (RFC 1035)`() {
        val question = parseDnsQuery(query("Dconnect-AB12.Local", caseRandomized = true))!!

        assertEquals("dconnect-ab12.local", question.name)
    }

    @Test
    fun `parse ignores responses, other opcodes and multi-question packets`() {
        val response =
            query("dconnect-ab12.local").also {
                it[2] = (it[2].toInt() or 0x80).toByte()
            }
        assertNull(parseDnsQuery(response))

        val twoQuestions = query("dconnect-ab12.local").also { it[5] = 2 }
        assertNull(parseDnsQuery(twoQuestions))

        assertNull(parseDnsQuery(byteArrayOf(0x01, 0x02)))
    }

    @Test
    fun `response repeats the question and carries one A record`() {
        val packet = query("dconnect-ab12.local", qu = true, id = 0x1122)
        val question = parseDnsQuery(packet)!!
        val ip = byteArrayOf(192.toByte(), 168.toByte(), 1, 42)

        val response = buildAResponse(packet, question, ip)

        // Header: QR + AA set, one question, one answer.
        assertTrue("QR bit", (response[2].toInt() and 0x80) != 0)
        assertTrue("AA bit", (response[2].toInt() and 0x04) != 0)
        assertEquals(0x1122, ((response[0].toInt() and 0xFF) shl 8) or (response[1].toInt() and 0xFF))
        assertEquals(1, ((response[4].toInt() and 0xFF) shl 8) or (response[5].toInt() and 0xFF))
        assertEquals(1, ((response[6].toInt() and 0xFF) shl 8) or (response[7].toInt() and 0xFF))
        // The question is copied verbatim, then the answer ends with the IPv4.
        assertArrayEquals(packet.copyOfRange(12, packet.size), response.copyOfRange(12, question.questionEnd))
        assertArrayEquals(ip, response.copyOfRange(response.size - 4, response.size))
    }

    @Test
    fun `announcement spells the full name without a question section`() {
        val ip = byteArrayOf(10, 0, 0, 1)

        val announcement = buildAnnouncement("dconnect-zz99.local", ip)

        assertEquals(0, ((announcement[4].toInt() and 0xFF) shl 8) or (announcement[5].toInt() and 0xFF)) // QDCOUNT
        assertEquals(1, ((announcement[6].toInt() and 0xFF) shl 8) or (announcement[7].toInt() and 0xFF)) // ANCOUNT
        // wire name: len + "dconnect-zz99" + len + "local" + 0
        val expectedName =
            byteArrayOf(13) +
                "dconnect-zz99".toByteArray(Charsets.US_ASCII) +
                byteArrayOf(5) +
                "local".toByteArray(Charsets.US_ASCII) +
                byteArrayOf(0)
        assertArrayEquals(expectedName, announcement.copyOfRange(12, 12 + expectedName.size))
        assertArrayEquals(ip, announcement.copyOfRange(announcement.size - 4, announcement.size))
    }

    // ------------------------------------------------------------ socket level

    private fun sendQueryAndWait(
        port: Int,
        name: String,
    ): ByteArray? {
        val client = DatagramSocket()
        try {
            client.soTimeout = 5_000
            val bytes = query(name, qu = true)
            client.send(DatagramPacket(bytes, bytes.size, InetSocketAddress("127.0.0.1", port)))
            val buffer = ByteArray(1024)
            val response = DatagramPacket(buffer, buffer.size)
            client.receive(response)
            return buffer.copyOfRange(0, response.length)
        } catch (e: SocketTimeoutException) {
            return null // no answer within the timeout
        } finally {
            client.close()
        }
    }

    @Test
    fun `answers an A query for the advertised name`() {
        val responder = MdnsResponder(port = 0) // ephemeral — no port clashes in CI
        try {
            assertTrue(responder.advertise("dconnect-test.local", "192.168.1.42"))
            assertTrue(responder.isAdvertising)
            assertTrue(responder.boundPort > 0)

            val response = sendQueryAndWait(responder.boundPort, "dconnect-test.local")

            assertNotNull("the responder must answer", response)
            assertTrue("answer section present", ((response!![7].toInt() and 0xFF)) == 1)
            assertArrayEquals(
                byteArrayOf(192.toByte(), 168.toByte(), 1, 42),
                response.copyOfRange(response.size - 4, response.size),
            )
        } finally {
            responder.stop()
        }
        assertFalse(responder.isAdvertising)
        assertEquals(-1, responder.boundPort)
    }

    @Test
    fun `ignores queries for other names`() {
        val responder = MdnsResponder(port = 0)
        try {
            assertTrue(responder.advertise("dconnect-test.local", "192.168.1.42"))

            assertNull(sendQueryAndWait(responder.boundPort, "someone-else.local"))
        } finally {
            responder.stop()
        }
    }

    @Test
    fun `stop is idempotent and advertise after stop restarts`() {
        val responder = MdnsResponder(port = 0)
        assertTrue(responder.advertise("dconnect-test.local", "192.168.1.42"))
        responder.stop()
        responder.stop()
        assertFalse(responder.isAdvertising)

        assertTrue(responder.advertise("dconnect-test.local", "192.168.1.43"))
        assertTrue(responder.isAdvertising)
        responder.stop()
    }
}

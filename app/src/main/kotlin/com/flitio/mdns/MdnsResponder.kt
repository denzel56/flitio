package com.dconnect.mdns

import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * Minimal mDNS responder for the app's `.local` **host name** (issue #14,
 * variant B approved in the issue): `NsdManager.registerService` advertises a
 * DNS-SD *service* whose SRV target is the device's own host name, so it never
 * makes `dconnect-<id>.local` resolvable — a browser asks for an **A record**,
 * and this responder answers that query on the LAN over raw UDP 5353.
 *
 * Scope (kept deliberately small, no third-party dependencies):
 * - answers `A`/`ANY` queries for the advertised name with the current IPv4
 *   (TTL 120 s, cache-flush — the record is unique to this device);
 * - sends one unsolicited announcement when the name/IP is set or changes;
 * - ignores everything else (other names, other record types, responses,
 *   malformed packets) and never throws out of the receive loop;
 * - **IPv4 only**: no `AAAA` answer is produced (the spec model is
 *   `Addresses.ipv4`), so on a dual-stack network a client that prefers AAAA
 *   may fail to resolve the name and fall back to `IP:port` (FR-2.3) —
 *   accepted for the spec's Wi-Fi/IPv4 LAN scope;
 * - does **not** probe for name conflicts itself: the id is random
 *   `[a-z0-9]{4}` and a collision is detected by [MdnsAdvertiser] — either
 *   NsdManager auto-renames the service or it fails with
 *   `FAILURE_ALREADY_ACTIVE` → one id regeneration (FR-2.4).
 *
 * Lifecycle: [advertise] starts (or updates) it, [stop] shuts it down; both
 * are idempotent and safe to call from the main thread. A bind/join failure is
 * non-blocking (issue #14): [isAdvertising] stays false, the `.local` name is
 * hidden from the UI and the `IP:port` fallback keeps working (FR-2.3).
 */
class MdnsResponder(
    private val port: Int = MDNS_PORT,
) : HostnameAdvertiser {
    companion object {
        const val MDNS_PORT = 5353
        const val MULTICAST_GROUP = "224.0.0.251"

        /** Bounds the receive loop so [stop] does not have to wait for a packet. */
        private const val RECEIVE_TIMEOUT_MILLIS = 500

        private const val MAX_PACKET_SIZE = 4096
        private const val TAG = "MdnsResponder"
    }

    private val lock = Any()
    private var boundSocket: MulticastSocket? = null

    @Volatile private var running = false

    @Volatile private var advertising = false

    @Volatile private var advertisedName: String = ""

    @Volatile private var advertisedIp: String = ""

    override val isAdvertising: Boolean
        get() = advertising

    /** The port the socket bound (ephemeral when [port] is 0 — used by tests); -1 while down. */
    val boundPort: Int
        get() = synchronized(lock) { boundSocket?.localPort ?: -1 }

    override fun advertise(
        name: String,
        ipv4: String,
    ): Boolean =
        synchronized(lock) {
            val changed = advertisedName != name || advertisedIp != ipv4
            advertisedName = name
            advertisedIp = ipv4
            when {
                !running -> startLocked()
                changed -> announceLocked()
            }
            advertising
        }

    override fun stop() {
        synchronized(lock) {
            running = false
            advertising = false
            advertisedName = ""
            advertisedIp = ""
            boundSocket?.let { socket -> runCatching { socket.close() } }
            boundSocket = null
        }
    }

    /** Runs on [lock]. Binds the socket, joins the group and starts the loop. */
    private fun startLocked() {
        try {
            val socket = MulticastSocket(null)
            socket.reuseAddress = true // coexist with the system mdnsd on 5353
            socket.bind(InetSocketAddress(port))
            socket.soTimeout = RECEIVE_TIMEOUT_MILLIS
            joinGroup(socket)
            boundSocket = socket
            running = true
            advertising = true
            Thread({ receiveLoop(socket) }, "dconnect-mdns-responder")
                .apply {
                    isDaemon = true
                    start()
                }
            announceLocked()
        } catch (e: Exception) {
            // Non-blocking (issue #14): a busy port or a missing multicast
            // route must not crash anything — the IP fallback keeps working.
            Log.w(TAG, "mDNS responder not started: ${e.javaClass.simpleName}")
            running = false
            advertising = false
            boundSocket?.let { socket -> runCatching { socket.close() } }
            boundSocket = null
        }
    }

    /**
     * Join `224.0.0.251` on the Wi-Fi interface when its address is known;
     * the legacy single-argument overload (available on every supported API)
     * is the fallback when the interface cannot be resolved yet.
     */
    private fun joinGroup(socket: MulticastSocket) {
        val group = InetAddress.getByName(MULTICAST_GROUP)
        val local =
            advertisedIp
                .takeIf { it.isNotEmpty() }
                ?.let { InetAddress.getByName(it) } // numeric literal — no DNS lookup
        val networkInterface = local?.let { NetworkInterface.getByInetAddress(it) }
        if (networkInterface != null) {
            socket.joinGroup(InetSocketAddress(group, socket.localPort), networkInterface)
        } else {
            @Suppress("DEPRECATION")
            socket.joinGroup(group)
        }
    }

    /** The receive loop; exits on [stop] (socket closed) or a fatal I/O error. */
    private fun receiveLoop(socket: MulticastSocket) {
        val buffer = ByteArray(MAX_PACKET_SIZE)
        while (running) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                respondTo(packet, socket)
            } catch (e: SocketTimeoutException) {
                // Expected: the timeout gives the loop a chance to see `running`.
            } catch (e: IOException) {
                // stop() closes the socket to unblock this receive — not an error.
                if (running) {
                    Log.w(TAG, "mDNS responder stopped by an I/O error: ${e.javaClass.simpleName}")
                    synchronized(lock) {
                        running = false
                        advertising = false
                        boundSocket?.let { current -> runCatching { current.close() } }
                        boundSocket = null
                    }
                }
                return
            }
        }
    }

    /** Answer one incoming packet — every failure path here is a silent ignore. */
    private fun respondTo(
        packet: DatagramPacket,
        socket: MulticastSocket,
    ) {
        val name = advertisedName
        val ipv4 = advertisedIp
        if (name.isEmpty() || ipv4.isEmpty()) return
        val raw = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
        val question = parseDnsQuery(raw) ?: return
        if (question.type != TYPE_A && question.type != TYPE_ANY) return
        if (!question.classIn) return
        if (!question.name.equals(name, ignoreCase = true)) return
        val ipBytes = InetAddress.getByName(ipv4).address ?: return
        val response = buildAResponse(raw, question, ipBytes)
        val target =
            if (question.expectsUnicast) {
                InetSocketAddress(packet.address, packet.port)
            } else {
                InetSocketAddress(InetAddress.getByName(MULTICAST_GROUP), socket.localPort)
            }
        try {
            socket.send(DatagramPacket(response, response.size, target))
        } catch (e: IOException) {
            Log.w(TAG, "mDNS response not sent: ${e.javaClass.simpleName}")
        }
    }

    /** Runs on [lock]: one unsolicited announcement of the current record. */
    private fun announceLocked() {
        val socket = boundSocket ?: return
        val name = advertisedName
        val ipv4 = advertisedIp
        if (name.isEmpty() || ipv4.isEmpty()) return
        try {
            val announcement = buildAnnouncement(name, InetAddress.getByName(ipv4).address)
            val target = InetSocketAddress(InetAddress.getByName(MULTICAST_GROUP), socket.localPort)
            socket.send(DatagramPacket(announcement, announcement.size, target))
        } catch (e: Exception) {
            // Best effort: browsers resolve via queries anyway (FR-2.3).
            Log.w(TAG, "mDNS announce failed: ${e.javaClass.simpleName}")
        }
    }
}

private const val TYPE_A = 1
private const val TYPE_ANY = 255
private const val CLASS_IN_CACHE_FLUSH = 0x8001 // IN | cache-flush (RFC 6762 §10.2)
private const val TTL_SECONDS = 120L // RFC 6762 recommended TTL for unique host records

/** One parsed DNS question; [questionEnd] is the offset right after QTYPE/QCLASS. */
internal data class DnsQuestion(
    val id: Int,
    val name: String,
    val type: Int,
    val classIn: Boolean,
    val expectsUnicast: Boolean,
    val questionEnd: Int,
)

/**
 * Parse the single question of a DNS *query* packet (internal top-level so the
 * wire format is unit-testable without sockets). Returns null for responses,
 * non-standard opcodes, multi-question packets, compression loops and any
 * truncation — the responder simply ignores those.
 */
internal fun parseDnsQuery(packet: ByteArray): DnsQuestion? {
    if (packet.size < 12) return null
    val flags = readU16(packet, 2)
    if ((flags and 0x8000) != 0) return null // QR=1 → it is a response
    if ((flags and 0x7800) != 0) return null // opcode ≠ standard query
    if (readU16(packet, 4) != 1) return null // exactly one question

    var offset = 12
    var nameEnd = -1
    val name = StringBuilder()
    var jumps = 0
    while (true) {
        if (offset >= packet.size) return null
        val length = packet[offset].toInt() and 0xFF
        when {
            length == 0 -> {
                offset += 1
                if (nameEnd == -1) nameEnd = offset
                break
            }

            (length and 0xC0) == 0xC0 -> {
                // Compression pointer: the name continues elsewhere, but in the
                // original stream it ends right after the pointer.
                if (offset + 1 >= packet.size) return null
                val pointer = ((length and 0x3F) shl 8) or (packet[offset + 1].toInt() and 0xFF)
                if (pointer >= packet.size || ++jumps > 4) return null
                if (nameEnd == -1) nameEnd = offset + 2
                offset = pointer
            }

            (length and 0xC0) != 0 -> {
                return null
            }

            // reserved label type
            else -> {
                if (offset + 1 + length > packet.size) return null
                if (name.isNotEmpty()) name.append('.')
                for (i in 0 until length) {
                    name.append((packet[offset + 1 + i].toInt() and 0xFF).toChar())
                }
                offset += 1 + length
            }
        }
    }
    if (nameEnd < 0 || nameEnd + 4 > packet.size) return null
    val queryClass = readU16(packet, nameEnd + 2)
    return DnsQuestion(
        id = readU16(packet, 0),
        // DNS is case-insensitive (resolvers may randomize case, RFC 1035 §7.1).
        name = name.toString().lowercase(),
        type = readU16(packet, nameEnd),
        classIn = (queryClass and 0x7FFF) == 1, // QCLASS IN, ignoring the QU bit
        expectsUnicast = (queryClass and 0x8000) != 0, // QU bit → answer the sender
        questionEnd = nameEnd + 4,
    )
}

/**
 * Build the unicast/multicast answer to [question]: the question copied
 * verbatim plus one A record pointing back at the question name (0xC00C).
 */
internal fun buildAResponse(
    packet: ByteArray,
    question: DnsQuestion,
    ip: ByteArray,
): ByteArray {
    val out = ByteArrayOutputStream(64)
    out.writeU16(question.id)
    out.writeU16(0x8400) // QR=1, AA=1
    out.writeU16(1) // QDCOUNT
    out.writeU16(1) // ANCOUNT
    out.writeU16(0) // NSCOUNT
    out.writeU16(0) // ARCOUNT
    out.write(packet, 12, question.questionEnd - 12) // the question, verbatim
    out.write(0xC0) // answer NAME = compression pointer to QNAME at offset 12
    out.write(0x0C)
    out.writeU16(TYPE_A)
    out.writeU16(CLASS_IN_CACHE_FLUSH)
    out.writeU32(TTL_SECONDS)
    out.writeU16(ip.size)
    out.write(ip)
    return out.toByteArray()
}

/** Unsolicited announcement (QDCOUNT=0): the full name, no question to point at. */
internal fun buildAnnouncement(
    name: String,
    ip: ByteArray,
): ByteArray {
    val out = ByteArrayOutputStream(64)
    out.writeU16(0)
    out.writeU16(0x8400) // QR=1, AA=1
    out.writeU16(0) // QDCOUNT
    out.writeU16(1) // ANCOUNT
    out.writeU16(0) // NSCOUNT
    out.writeU16(0) // ARCOUNT
    for (label in name.split('.')) {
        val bytes = label.toByteArray(Charsets.US_ASCII)
        out.write(bytes.size)
        out.write(bytes)
    }
    out.write(0)
    out.writeU16(TYPE_A)
    out.writeU16(CLASS_IN_CACHE_FLUSH)
    out.writeU32(TTL_SECONDS)
    out.writeU16(ip.size)
    out.write(ip)
    return out.toByteArray()
}

private fun readU16(
    bytes: ByteArray,
    offset: Int,
): Int = ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

private fun ByteArrayOutputStream.writeU16(value: Int) {
    write((value shr 8) and 0xFF)
    write(value and 0xFF)
}

private fun ByteArrayOutputStream.writeU32(value: Long) {
    write(((value ushr 24) and 0xFF).toInt())
    write(((value ushr 16) and 0xFF).toInt())
    write(((value ushr 8) and 0xFF).toInt())
    write((value and 0xFF).toInt())
}

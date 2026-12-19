package com.flitio.server

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.PublicKey
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Builds a self-signed X.509 v3 certificate in DER (issue #45) with a
 * hand-rolled encoder: the platform has no JCA API for *creating*
 * certificates (only parsing), and BouncyCastle would cost megabytes against
 * the APK ≤ 10 MB budget — the encoding here is the ~150 lines it replaces.
 *
 * Everything except the signature is plain structure, so the whole builder is
 * unit-tested on a JVM with a software key: [sign] is injected and receives
 * the TBS bytes. On a device the caller signs with the AndroidKeyStore
 * private key (see [TlsIdentity]) — the key never leaves the keystore.
 *
 * Scope (issue #45, owner decision 2026-12-12): ECDSA P-256 / SHA-256,
 * CN = SAN = `flitio-<id>.local` (DNS name only, no IP SAN), leaf certificate
 * (`CA:FALSE`, `digitalSignature` + `serverAuth`).
 */
internal object SelfSignedCertificate {
    /**
     * The DER certificate: `Certificate ::= SEQUENCE { tbsCertificate,
     * signatureAlgorithm, signatureValue }`, signed over [sign] of the exact
     * TBS bytes.
     *
     * @param publicKey encoded `SubjectPublicKeyInfo` — used verbatim.
     * @param commonName subject/issuer CN (self-signed ⇒ the same name).
     * @param dnsSan the `dNSName` SAN entry; browsers ignore CN entirely, so
     *   this is what makes `https://flitio-<id>.local` match.
     * @param serial must be positive and unique per certificate.
     * @param sign produces the signature bytes over the TBS DER (for ECDSA:
     *   the DER `SEQUENCE { r, s }` that `Signature.sign()` returns).
     */
    fun build(
        publicKey: PublicKey,
        commonName: String,
        dnsSan: String,
        notBefore: Date,
        notAfter: Date,
        serial: BigInteger,
        sign: (ByteArray) -> ByteArray,
    ): ByteArray {
        val algorithm = sha256WithEcdsa()
        val tbs =
            sequence(
                // [0] EXPLICIT version v3 (2). valueOf, not BigInteger.TWO:
                // TWO is a Java 9 field absent from Android API 31's
                // java.math.BigInteger (NoSuchFieldError on the target device
                // — compileSdk 37 hides the gap, JVM tests cannot see it).
                explicit(0, integer(BigInteger.valueOf(2))),
                integer(serial),
                algorithm,
                name(commonName),
                validity(notBefore, notAfter),
                name(commonName),
                // Already a full TLV: SubjectPublicKeyInfo from the key pair.
                publicKey.encoded,
                explicit(
                    3,
                    sequence(
                        basicConstraints(),
                        keyUsage(),
                        extendedKeyUsage(),
                        subjectAltName(dnsSan),
                    ),
                ),
            )
        return sequence(tbs + algorithm + bitString(sign(tbs), unusedBits = 0))
    }

    /** `sha256WithECDSA` (RFC 5758: parameters absent for ECDSA). */
    private fun sha256WithEcdsa(): ByteArray = sequence(oid(1, 2, 840, 10045, 4, 3, 2))

    /** `Name ::= SEQUENCE OF RelativeDistinguishedName`, one CN attribute. */
    private fun name(commonName: String): ByteArray =
        sequence(set(sequence(oid(2, 5, 4, 3), utf8String(commonName))))

    private fun validity(
        notBefore: Date,
        notAfter: Date,
    ): ByteArray = sequence(utcTime(notBefore), utcTime(notAfter))

    /** `basicConstraints` critical, empty sequence ⇒ `CA:FALSE`. */
    private fun basicConstraints(): ByteArray =
        extension(oid(2, 5, 29, 19), critical = true, sequence())

    /**
     * `keyUsage` critical: bit 0 (`digitalSignature`) only — an ECDSA leaf
     * that signs the TLS handshake and nothing else.
     */
    private fun keyUsage(): ByteArray =
        extension(
            oid(2, 5, 29, 15),
            critical = true,
            // BIT STRING with 7 unused bits: one byte 0x80 = bit 0 set.
            bitString(byteArrayOf(0x80.toByte()), unusedBits = 7),
        )

    /** `extKeyUsage` = `id-kp-serverAuth` (1.3.6.1.5.5.7.3.1). */
    private fun extendedKeyUsage(): ByteArray =
        extension(oid(2, 5, 29, 37), critical = false, sequence(oid(1, 3, 6, 1, 5, 5, 7, 3, 1)))

    /** `subjectAltName` with a single `dNSName` ([2] context-specific). */
    private fun subjectAltName(dnsName: String): ByteArray =
        extension(
            oid(2, 5, 29, 17),
            critical = false,
            sequence(tlv(0x82, dnsName.toByteArray(Charsets.US_ASCII))),
        )

    private fun extension(
        oid: ByteArray,
        critical: Boolean,
        value: ByteArray,
    ): ByteArray {
        val parts = buildList {
            add(oid)
            if (critical) add(booleanTag(true))
            add(octetString(value))
        }
        return sequence(*parts.toTypedArray())
    }

    // --- minimal DER encoding -------------------------------------------------

    private fun tlv(
        tag: Int,
        content: ByteArray,
    ): ByteArray = byteArrayOf(tag.toByte()) + length(content.size) + content

    private fun length(size: Int): ByteArray =
        when {
            size < 0x80 -> byteArrayOf(size.toByte())
            size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
            size < 0x10000 -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
            else -> throw IllegalArgumentException("DER value too long: $size bytes")
        }

    private fun sequence(vararg parts: ByteArray): ByteArray = tlv(0x30, parts.concat())

    private fun set(vararg parts: ByteArray): ByteArray = tlv(0x31, parts.concat())
    private fun explicit(
        tagNumber: Int,
        content: ByteArray,
    ): ByteArray = tlv(0xA0 or tagNumber, content)

    private fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())

    private fun utf8String(value: String): ByteArray = tlv(0x0C, value.toByteArray(Charsets.UTF_8))

    private fun octetString(content: ByteArray): ByteArray = tlv(0x04, content)

    private fun booleanTag(value: Boolean): ByteArray =
        tlv(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))

    private fun bitString(
        content: ByteArray,
        unusedBits: Int,
    ): ByteArray = tlv(0x03, byteArrayOf(unusedBits.toByte()) + content)

    /** `OID ::= OBJECT IDENTIFIER`, arcs encoded in base-128. */
    private fun oid(vararg arcs: Long): ByteArray {
        val body = ByteArrayOutputStream()
        writeBase128(body, arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) writeBase128(body, arcs[i])
        return tlv(0x06, body.toByteArray())
    }

    private fun writeBase128(
        out: ByteArrayOutputStream,
        value: Long,
    ) {
        val chunks = ArrayList<Byte>()
        var rest = value
        do {
            chunks.add(((rest and 0x7FL) or 0x80L).toByte())
            rest = rest ushr 7
        } while (rest > 0)
        // Chunks are collected least-significant first and written in reverse;
        // the continuation bit stays set on all of them except the
        // least-significant one (chunks[0]), which is written last — clearing
        // chunks.last() here would corrupt the most-significant byte (that
        // bug turned `sha256WithECDSA` into a garbage OID, issue #45).
        chunks[0] = (chunks[0].toInt() and 0x7F).toByte()
        for (i in chunks.indices.reversed()) out.write(chunks[i].toInt())
    }

    /**
     * `UTCTime` (`YYMMDDHHMMSSZ`) — RFC 5280 mandates it for dates before
     * 2050; [notAfter] is capped at 2049 by [TlsIdentity], so no
     * `GeneralizedTime` branch is needed.
     */
    private fun utcTime(date: Date): ByteArray {
        val calendar =
            Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { time = date }
        val text =
            String.format(
                Locale.US,
                "%02d%02d%02d%02d%02d%02dZ",
                calendar.get(Calendar.YEAR) % 100,
                calendar.get(Calendar.MONTH) + 1,
                calendar.get(Calendar.DAY_OF_MONTH),
                calendar.get(Calendar.HOUR_OF_DAY),
                calendar.get(Calendar.MINUTE),
                calendar.get(Calendar.SECOND),
            )
        return tlv(0x17, text.toByteArray(Charsets.US_ASCII))
    }

    private fun Array<out ByteArray>.concat(): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in this) out.write(part)
        return out.toByteArray()
    }
}

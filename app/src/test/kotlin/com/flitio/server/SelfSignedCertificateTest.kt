package com.flitio.server

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #45: the DER builder must produce a certificate the platform
 * `CertificateFactory` parses, whose signature verifies against the public
 * key, and whose SAN/CN/constraints are what browsers actually check
 * (`dNSName`, `CA:FALSE`, `digitalSignature`, `serverAuth`).
 *
 * The signing lambda stands in for the AndroidKeyStore key of [TlsIdentity] —
 * a plain JVM key signs here, so the structure is tested without a device.
 */
class SelfSignedCertificateTest {
    private val now = System.currentTimeMillis()

    private fun build(
        commonName: String = "flitio-ab12.local",
        serial: BigInteger = BigInteger("12345678901234567890"),
        notAfter: Date = Date(now + 10L * 365 * 24 * 60 * 60 * 1000),
        keyPair: java.security.KeyPair = generateKeyPair(),
    ): Pair<X509Certificate, java.security.KeyPair> {
        val der =
            SelfSignedCertificate.build(
                publicKey = keyPair.public,
                commonName = commonName,
                dnsSan = commonName,
                notBefore = Date(now - 60_000),
                notAfter = notAfter,
                serial = serial,
                sign = { tbs ->
                    Signature.getInstance("SHA256withECDSA").run {
                        initSign(keyPair.private)
                        update(tbs)
                        sign()
                    }
                },
            )
        val certificate =
            CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        return certificate to keyPair
    }

    private fun generateKeyPair() =
        KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }

    @Test
    fun `certificate parses, verifies and is self-signed`() {
        val (certificate, keyPair) = build()

        // The signature algorithm OID must decode as sha256WithECDSA — a
        // broken base-128 encoder here produced a garbage OID that nothing
        // on the platform could resolve (found by this test, issue #45).
        assertEquals("SHA256withECDSA", certificate.sigAlgName)
        certificate.verify(keyPair.public)
        assertEquals(certificate.subjectX500Principal, certificate.issuerX500Principal)
        assertArrayEquals(keyPair.public.encoded, certificate.publicKey.encoded)
        certificate.checkValidity()
    }

    @Test
    fun `subject CN and SAN carry the mDNS name`() {
        val (certificate, _) = build(commonName = "flitio-zz99.local")

        assertEquals(X500Principal("CN=flitio-zz99.local"), certificate.subjectX500Principal)
        val names = certificate.subjectAlternativeNames?.toList().orEmpty()
        assertEquals(1, names.size)
        // GeneralName type 2 = dNSName.
        val entry = names[0]
        assertEquals(2, entry[0])
        assertEquals("flitio-zz99.local", entry[1])
    }

    @Test
    fun `leaf constraints are CA false with digitalSignature and serverAuth`() {
        val (certificate, _) = build()

        assertEquals(-1, certificate.basicConstraints)
        val usage = certificate.keyUsage
        assertTrue("digitalSignature must be set", usage[0])
        assertFalse("CA bit must not be set", usage[5])
        val extended = certificate.extendedKeyUsage
        assertEquals(1, extended.size)
        // id-kp-serverAuth.
        assertEquals("1.3.6.1.5.5.7.3.1", extended[0].toString())
    }

    @Test
    fun `serial number and validity window are carried verbatim`() {
        val notAfter = Date(now + 30L * 24 * 60 * 60 * 1000)
        val (certificate, _) = build(serial = BigInteger("42"), notAfter = notAfter)

        assertEquals(BigInteger("42"), certificate.serialNumber)
        assertTrue("notBefore is in the past", certificate.notBefore.time <= now)
        // UTCTime has second precision.
        assertEquals(notAfter.time / 1000, certificate.notAfter.time / 1000)
    }

    @Test
    fun `different keys and serials produce different certificates`() {
        val (first, _) = build(serial = BigInteger("1"))
        val (second, _) = build(serial = BigInteger("2"))

        assertFalse(first.encoded.contentEquals(second.encoded))
    }
}

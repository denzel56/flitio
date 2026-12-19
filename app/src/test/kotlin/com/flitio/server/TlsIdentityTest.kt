package com.flitio.server

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #45: the reuse rule of [TlsIdentity] — a stored certificate is served
 * only while it still matches the current mDNS name, sits inside its validity
 * window (with the renewal margin) and cryptographically belongs to the key
 * that will sign the handshake. Each failure case forces a regeneration on
 * the device, so each is asserted here on plain JVM fixtures.
 */
class TlsIdentityTest {
    private val now = System.currentTimeMillis()
    private val keyPair = generateKeyPair()

    private fun certificate(
        commonName: String = "flitio-ab12.local",
        notBefore: Date = Date(now - 60_000),
        notAfter: Date = Date(now + 365L * 24 * 60 * 60 * 1000),
        signedBy: KeyPair = keyPair,
    ): X509Certificate {
        val der =
            SelfSignedCertificate.build(
                publicKey = signedBy.public,
                commonName = commonName,
                dnsSan = commonName,
                notBefore = notBefore,
                notAfter = notAfter,
                serial = BigInteger.TEN,
                sign = { tbs ->
                    Signature.getInstance("SHA256withECDSA").run {
                        initSign(signedBy.private)
                        update(tbs)
                        sign()
                    }
                },
            )
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(der.inputStream()) as X509Certificate
    }

    private fun generateKeyPair() =
        KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }

    @Test
    fun `a fresh certificate for the current host is usable`() {
        assertTrue(
            isUsableCertificate(certificate(), "flitio-ab12.local", keyPair.public, now),
        )
    }

    @Test
    fun `an id reset changes the host and voids the certificate`() {
        // The regenerated id produces a new mDNS name; the old certificate
        // must not be reused — the browser exception dies with it (expected,
        // issue #45).
        assertFalse(
            isUsableCertificate(certificate(), "flitio-zz99.local", keyPair.public, now),
        )
    }

    @Test
    fun `a certificate expiring within the renewal margin is replaced`() {
        val nearlyExpired = certificate(notAfter = Date(now + 12L * 60 * 60 * 1000))
        assertFalse(isUsableCertificate(nearlyExpired, "flitio-ab12.local", keyPair.public, now))
    }

    @Test
    fun `a certificate not yet valid is replaced`() {
        // The device clock moved back past notBefore.
        val fromTheFuture = certificate(notBefore = Date(now + 60L * 60 * 1000))
        assertFalse(isUsableCertificate(fromTheFuture, "flitio-ab12.local", keyPair.public, now))
    }

    @Test
    fun `a certificate for a different key is replaced`() {
        val foreign = certificate(signedBy = generateKeyPair())
        // Same host and window, but the public key does not match the stored
        // one the handshake will actually use.
        assertFalse(isUsableCertificate(foreign, "flitio-ab12.local", keyPair.public, now))
    }

    @Test
    fun `subject principal is compared in canonical form`() {
        val cert = certificate()
        assertTrue(cert.subjectX500Principal == X500Principal("CN=flitio-ab12.local"))
    }
}

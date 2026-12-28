package com.flitio.server

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Calendar
import java.util.Date
import java.util.TimeZone
import javax.security.auth.x500.X500Principal

/**
 * The device's TLS identity (issue #45, owner decision 2026-12-12): an EC P-256 key in **AndroidKeyStore** (never extractable) plus a self-signed certificate `CN = SAN = flitio-<id>.local`, so the browser's one-time «Перейти» survives restarts.
 * [keyManager] reuses the pair while usable (same host, not expired, key bound); otherwise both regenerate — the old browser exception then stops applying (#45 declares that expected).
 */
class TlsIdentity(
    private val certificateFile: File,
    private val hostName: () -> String,
) {
    /** Load the stored identity or create it; used once per server start. */
    internal fun keyManager(): TlsKeyManager {
        val host = hostName()
        val keyStore =
            KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }

        loadUsableCertificate(host, keyStore)?.let { certificate ->
            return TlsKeyManager(KEY_ALIAS, certificate, privateKey(keyStore))
        }
        return regenerate(host, keyStore)
    }

    private fun privateKey(keyStore: KeyStore): PrivateKey =
        keyStore.getKey(KEY_ALIAS, null) as? PrivateKey
            ?: throw IOException("AndroidKeyStore key $KEY_ALIAS disappeared mid-start")

    /** The stored certificate, or null when it must be regenerated. */
    private fun loadUsableCertificate(
        host: String,
        keyStore: KeyStore,
    ): X509Certificate? {
        if (!certificateFile.isFile) return null
        val stored =
            runCatching { keyStore.getCertificate(KEY_ALIAS) }.getOrNull() ?: return null
        val parsed =
            runCatching {
                certificateFile.inputStream().use { stream ->
                    CertificateFactory.getInstance("X.509")
                        .generateCertificate(stream) as X509Certificate
                }
            }.getOrNull() ?: return null
        val now = System.currentTimeMillis()
        return parsed.takeIf { isUsableCertificate(it, host, stored.publicKey, now) }
    }

    /**
     * Create a fresh key pair and its certificate (issue #45): key first, then a TBS signature *with that key*, then the PEM on
     * disk. Lifecycle thread — keystore generation is a binder call, never the main thread.
     */
    private fun regenerate(
        host: String,
        keyStore: KeyStore,
    ): TlsKeyManager {
        if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)

        val now = System.currentTimeMillis()
        val keyPair =
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE).run {
                initialize(keyGenerationSpec(host, Date(notAfterMillis(now))))
                generateKeyPair()
            }

        // AndroidKeyStore's Signature service lives in the
        // AndroidKeyStoreBCWorkaround provider — a default
        // getInstance("SHA256withECDSA") would pick Conscrypt, which cannot
        // sign with a non-extractable key.
        val signer =
            Signature.getInstance(SIGNATURE_ALGORITHM, KEY_STORE_SIGNATURE_PROVIDER).apply {
                initSign(keyPair.private)
            }
        val der =
            SelfSignedCertificate.build(
                publicKey = keyPair.public,
                commonName = host,
                dnsSan = host,
                notBefore = Date(now - CLOCK_SKEW_MILLIS),
                notAfter = Date(notAfterMillis(now)),
                serial = BigInteger(1, randomSerial()),
                sign = { tbs ->
                    signer.update(tbs)
                    signer.sign()
                },
            )
        val certificate =
            CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(der)) as X509Certificate
        writeCertificatePem(certificate)
        return TlsKeyManager(KEY_ALIAS, certificate, keyPair.private)
    }

    /**
     * KeyGenParameterSpec: `PURPOSE_SIGN` + the handshake/cert digests. `DIGEST_NONE` is mandatory, not an optimization: Conscrypt
     * hashes the handshake transcript itself and hands the keystore a raw digest — without NONE the handshake fails (issue #45 research).
     */
    private fun keyGenerationSpec(
        host: String,
        notAfter: Date,
    ): KeyGenParameterSpec =
        KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY,
        ).apply {
            setKeySize(256) // secp256r1 / P-256
            setDigests(
                KeyProperties.DIGEST_NONE,
                KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA384,
                KeyProperties.DIGEST_SHA512,
            )
            // The keystore's automatic certificate (never served — ours has
            // the SAN) still gets the right subject and a sane window.
            setCertificateSubject(X500Principal("CN=$host"))
            setCertificateNotAfter(notAfter)
        }.build()

    /** PEM on disk: public material, so filesDir is the right home. */
    private fun writeCertificatePem(certificate: X509Certificate) {
        val body =
            Base64.getMimeEncoder(64, byteArrayOf('\n'.code.toByte()))
                .encodeToString(certificate.encoded)
        val pem = "-----BEGIN CERTIFICATE-----\n$body\n-----END CERTIFICATE-----\n"
        certificateFile.parentFile?.mkdirs()
        val temporary = File(certificateFile.parentFile, "${certificateFile.name}.tmp")
        temporary.writeText(pem)
        // renameTo refuses to replace on some filesystems (Windows): drop the
        // stale file first, then rename — a torn write must never be visible
        // under the final name.
        if (!temporary.renameTo(certificateFile)) {
            certificateFile.delete()
            if (!temporary.renameTo(certificateFile)) {
                throw IOException("cannot persist TLS certificate at $certificateFile")
            }
        }
    }

    private fun randomSerial(): ByteArray =
        ByteArray(SERIAL_BYTES).also { SecureRandom().nextBytes(it) }

    private fun notAfterMillis(now: Long): Long {
        val candidate = now + VALIDITY_MILLIS
        // UTCTime is only valid before 2050 (SelfSignedCertificate): cap the
        // window instead of encoding GeneralizedTime for a far-future clock.
        val cap =
            Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(2049, Calendar.DECEMBER, 31, 23, 59, 59)
            }.timeInMillis
        return minOf(candidate, cap)
    }

    companion object {
        private const val ANDROID_KEY_STORE = "AndroidKeyStore"
        private const val KEY_STORE_SIGNATURE_PROVIDER = "AndroidKeyStoreBCWorkaround"
        private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
        private const val KEY_ALIAS = "flitio-tls"

        /** Ten years — the certificate outlives any realistic phone upgrade. */
        private const val VALIDITY_MILLIS = 10L * 365 * 24 * 60 * 60 * 1000

        /** notBefore sits slightly in the past so a skewed device clock works. */
        private const val CLOCK_SKEW_MILLIS = 60L * 60 * 1000

        private const val SERIAL_BYTES = 16
    }
}

/**
 * The reuse rule of [TlsIdentity], extracted as a pure predicate (issue #45): same host, inside the validity window (day of
 * margin), bound to the stored public key and verifiable — a tampered or foreign file never passes. `internal` for [TlsIdentityTest].
 */
internal fun isUsableCertificate(
    certificate: X509Certificate,
    expectedHost: String,
    expectedPublicKey: PublicKey,
    nowMillis: Long,
): Boolean {
    if (certificate.subjectX500Principal != X500Principal("CN=$expectedHost")) return false
    // Not yet valid (device clock moved back past notBefore) or expiring
    // within the margin: regenerate instead of serving a certificate the
    // browser rejects outright.
    if (certificate.notBefore.time > nowMillis) return false
    if (certificate.notAfter.time <= nowMillis + RENEW_MARGIN_MILLIS) return false
    if (!certificate.publicKey.encoded.contentEquals(expectedPublicKey.encoded)) return false
    return runCatching { certificate.verify(expectedPublicKey) }.isSuccess
}

/** Mirrors `TlsIdentity.RENEW_BEFORE_EXPIRY_MILLIS` for the predicate. */
private const val RENEW_MARGIN_MILLIS = 24L * 60 * 60 * 1000

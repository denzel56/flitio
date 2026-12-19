package com.flitio.server

import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * The server-side key manager behind the TLS terminator (issue #45): offers
 * exactly one identity — [certificate] under [alias] with its private key —
 * and never anything else the app or the system may hold in the keystore.
 *
 * Extends `X509ExtendedKeyManager`, not the plain `X509KeyManager` interface:
 * the JDK's SSLContext silently ignores managers that are not extended
 * (the handshake then dies with «No available authentication scheme» —
 * reproduced by [TlsTerminatorTest]), while every consumer that accepts the
 * plain interface accepts this subclass too. The six X509KeyManager methods
 * are all it needs — plus [chooseEngineServerAlias], which the base class
 * defaults to `null` rather than delegating (see the method's KDoc).
 *
 * A hand-written manager (not the factory-produced one) because the
 * certificate chain must be *ours*: AndroidKeyStore's own auto-generated
 * certificate has no SAN, and browsers match hosts against SAN only. The
 * private key still lives in AndroidKeyStore — [getPrivateKey] returns the
 * non-extractable key handle, which Conscrypt signs through during the
 * handshake (the proven pattern of issue #45 research).
 */
internal class TlsKeyManager(
    private val alias: String,
    private val certificate: X509Certificate,
    private val privateKey: PrivateKey,
) : X509ExtendedKeyManager() {
    override fun getClientAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String>? = null

    override fun chooseClientAlias(
        keyTypes: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = null

    override fun getServerAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String>? = if (supports(keyType)) arrayOf(alias) else null

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = if (supports(keyType)) alias else null

    /**
     * The engine variant SunJSSE actually calls for `SSLEngine` (the base
     * class default returns null *without* delegating — the handshake then
     * dies with «No available authentication scheme», reproduced by
     * [TlsTerminatorTest]). Socket is never used here: the terminator hands
     * the engine a null one, exactly as the base contract expects.
     */
    override fun chooseEngineServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ): String? = chooseServerAlias(keyType, issuers, null)

    override fun getCertificateChain(requestedAlias: String?): Array<X509Certificate>? =
        if (requestedAlias == alias) arrayOf(certificate) else null

    override fun getPrivateKey(requestedAlias: String?): PrivateKey? =
        if (requestedAlias == alias) privateKey else null

    /** The handshake must request the algorithm our key actually is (`EC`). */
    private fun supports(keyType: String?): Boolean =
        keyType != null && certificate.publicKey.algorithm.equals(keyType, ignoreCase = true)
}

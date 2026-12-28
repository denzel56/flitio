package com.flitio.server

import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/**
 * The server-side key manager behind the TLS terminator (issue #45): exactly one identity — [certificate] under [alias]. Hand-written
 * because the chain must be *ours* (auto-cert has no SAN, browsers match SAN only); `X509ExtendedKeyManager` because the plain one is silently ignored by SSLContext ([TlsTerminatorTest]).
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
     * The engine variant SunJSSE actually calls for `SSLEngine` — the base class default returns null *without* delegating
     * (handshake dies, [TlsTerminatorTest]). Socket is never used: the terminator hands a null one.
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

package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.result.Outcome
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/** Ссылка на выданный платформой ключ. Закрытый ключ не сериализуется и не экспортируется. */
class RunnerControllerClientIdentity(
    private val privateKey: PrivateKey,
    certificateChain: Array<X509Certificate>,
) {
    private val chain = certificateChain.copyOf()

    internal fun manager(expectedLeaf: String): X509ExtendedKeyManager? {
        val leaf = chain.firstOrNull() ?: return null
        if (chain.size > 8 || leaf.publicKey.algorithm != privateKey.algorithm ||
            privateKey.algorithm !in setOf("EC", "RSA") || Hashing.sha256(leaf.encoded).hex != expectedLeaf) return null
        leaf.checkValidity()
        return SoleClientKey(privateKey, chain)
    }
}

internal data class ControllerTlsPins(val serverLeaf: String, val clientLeaf: String) {
    fun socketFactory(
        identity: RunnerControllerClientIdentity?,
        platformTrust: () -> X509ExtendedTrustManager? = ::platformServerTrust,
    ): Outcome<SSLSocketFactory> {
        if (identity == null) return unavailable()
        return try {
            val client = identity.manager(clientLeaf) ?: return unavailable()
            val trust = platformTrust() ?: return unavailable()
            val context = SSLContext.getInstance("TLS")
            context.init(arrayOf(client), arrayOf(PinnedControllerServer(trust, serverLeaf)), null)
            Outcome.success(context.socketFactory)
        } catch (_: GeneralSecurityException) {
            unavailable()
        } catch (_: SecurityException) {
            unavailable()
        }
    }

    private fun unavailable() = Outcome.failure(
        DiagCode.OPERATION_NOT_ALLOWED, "нет подходящего клиентского сертификата или поддержки TLS контроллера CLI",
    )
}

private fun platformServerTrust(): X509ExtendedTrustManager? =
    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).run {
        init(null as KeyStore?)
        trustManagers.filterIsInstance<X509ExtendedTrustManager>().singleOrNull()
    }

private class SoleClientKey(
    private val key: PrivateKey,
    private val chain: Array<X509Certificate>,
) : X509ExtendedKeyManager() {
    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
        if (keyType?.substringBefore('_') == key.algorithm &&
            (issuers.isNullOrEmpty() || chain.any { it.issuerX500Principal in issuers })) arrayOf(ALIAS) else null

    override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? =
        if (types?.any { getClientAliases(it, issuers) != null } == true) ALIAS else null

    override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?): String? =
        chooseClientAlias(types, issuers, null)

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? = if (alias == ALIAS) chain.copyOf() else null
    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == ALIAS) key else null
    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

    private companion object {
        const val ALIAS = "controller-cli-client"
    }
}

/** Проверяет системное доверие и точный сертификат при TLS-рукопожатии, а не после отправки клиента. */
private class PinnedControllerServer(
    private val platform: X509ExtendedTrustManager,
    private val expected: String,
) : X509ExtendedTrustManager() {
    override fun getAcceptedIssuers(): Array<X509Certificate> = platform.acceptedIssuers
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String): Unit = unsupported()
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket): Unit = unsupported()
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine): Unit = unsupported()

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        platform.checkServerTrusted(chain, authType)
        checkLeaf(chain)
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, socket: Socket) {
        platform.checkServerTrusted(chain, authType, socket)
        checkLeaf(chain)
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String, engine: SSLEngine) {
        platform.checkServerTrusted(chain, authType, engine)
        checkLeaf(chain)
    }

    private fun checkLeaf(chain: Array<X509Certificate>) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("empty controller certificate chain")
        leaf.checkValidity()
        if (Hashing.sha256(leaf.encoded).hex != expected) throw CertificateException("untrusted controller certificate")
    }

    private fun unsupported(): Nothing = throw CertificateException("controller client context cannot accept incoming TLS")
}

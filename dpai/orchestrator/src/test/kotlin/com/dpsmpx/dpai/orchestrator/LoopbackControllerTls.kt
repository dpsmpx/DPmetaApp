package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.process.Completed
import com.dpsmpx.dpai.execution.process.LocalProcessHost
import com.dpsmpx.dpai.execution.process.ProcessSpec
import com.dpsmpx.dpai.execution.process.run
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsExchange
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import java.net.InetSocketAddress
import java.net.URI
import java.net.URL
import java.nio.file.Path
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.io.path.inputStream
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/** Настоящий JSSE HTTPS только на loopback, с временными сертификатами. */
internal class LoopbackControllerTls(dir: Path) : AutoCloseable {
    private val listener = generate(dir.resolve("host.p12"), "CN=localhost", "SAN=ip:127.0.0.1")
    private val allowed = generate(dir.resolve("allowed.p12"), "CN=controller-client")
    private val denied = generate(dir.resolve("denied.p12"), "CN=controller-client")
    private val serverContext = context(listener, listOf(cert(allowed), cert(denied)))
    private val clients = listOf(allowed, denied, null).map { context(it, listOf(cert(listener))) }
    private val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val allowedFingerprint: String = fingerprint(cert(allowed))
    val serverFingerprint: String = fingerprint(cert(listener))

    fun identity(registered: Boolean): RunnerControllerClientIdentity {
        val store = if (registered) allowed else denied
        return RunnerControllerClientIdentity(
            store.getKey("tls", password()) as PrivateKey, arrayOf(cert(store) as X509Certificate),
        )
    }

    fun serverTrust(trusted: Boolean): X509ExtendedTrustManager =
        trustFactory(listOf(cert(if (trusted) listener else denied))).trustManagers
            .filterIsInstance<X509ExtendedTrustManager>().single()

    private fun fingerprint(certificate: Certificate): String =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }

    val url: URL = URI("https://127.0.0.1:${server.address.port}/attest").toURL()
    @Volatile var seenSession: SSLSession? = null
        private set

    fun start(endpoint: HostRunnerHttpsEndpoint) {
        server.httpsConfigurator = object : HttpsConfigurator(serverContext) {
            override fun configure(params: HttpsParameters) {
                val tls = sslContext.defaultSSLParameters
                tls.needClientAuth = true
                params.setSSLParameters(tls)
            }
        }
        server.createContext("/") { exchange ->
            val secure = exchange as HttpsExchange
            try {
                val tls = secure.sslSession
                seenSession = tls
                val reply = endpoint.answer(tls, secure.requestMethod, secure.requestURI.toASCIIString(),
                    secure.requestHeaders, secure.requestBody)
                reply.headers.forEach { (name, value) -> secure.responseHeaders.set(name, value) }
                secure.sendResponseHeaders(reply.status, reply.body?.size?.toLong() ?: -1)
                reply.body?.let { secure.responseBody.write(it) }
            } finally {
                secure.close()
            }
        }
        server.start()
    }

    /** 0 — допущен; 1 — доверен на TLS, но не допущен к сессии; 2 — без сертификата. */
    fun open(url: URL = this.url, client: Int = 0): HttpsURLConnection = (url.openConnection() as HttpsURLConnection).apply {
        sslSocketFactory = clients[client].socketFactory
        connectTimeout = 3_000
        readTimeout = 3_000
    }

    override fun close() = server.stop(0)

    private fun generate(path: Path, dn: String, vararg extensions: String): KeyStore {
        val binary = if (java.io.File.separatorChar == '\\') "keytool.exe" else "keytool"
        val command = listOf(
            Path.of(System.getProperty("java.home"), "bin", binary).toString(),
            "-genkeypair", "-alias", "tls", "-dname", dn, "-keyalg", "EC", "-groupname", "secp256r1",
            "-validity", "1", "-storetype", "PKCS12", "-keystore", path.toString(),
            "-storepass:env", "DPAI_TEST_TLS_PASSWORD", "-noprompt",
        ) + extensions.flatMap { listOf("-ext", it) }
        val process = LocalProcessHost().run(
            ProcessSpec(command, environment = System.getenv() + ("DPAI_TEST_TLS_PASSWORD" to TEST_PASSWORD)),
            timeout = 20.seconds, maxStdoutChars = 4096, maxStderrChars = 4096,
        )
        val result = assertIs<Outcome.Success<Completed>>(process).value
        assertEquals(0, result.exitCode, result.stderr.joinToString("\n"))
        return KeyStore.getInstance("PKCS12").apply { path.inputStream().use { load(it, password()) } }
    }

    private fun cert(store: KeyStore): Certificate = store.getCertificate("tls")

    private fun context(store: KeyStore?, trusted: List<Certificate>): SSLContext {
        val keys = store?.let {
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(it, password()) }.keyManagers
        }
        return SSLContext.getInstance("TLS").apply { init(keys, trustFactory(trusted).trustManagers, null) }
    }

    private fun trustFactory(trusted: List<Certificate>): TrustManagerFactory {
        val trustStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            trusted.forEachIndexed { index, certificate -> setCertificateEntry("trust-$index", certificate) }
        }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustStore) }
    }

    private fun password() = TEST_PASSWORD.toCharArray()

    private companion object {
        const val TEST_PASSWORD = "temporary-test-only"
    }
}

package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.result.Outcome
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession

/**
 * Граница хоста: TLS должен закончиться в вызывающем сервере с проверкой
 * сертификатов клиента. Нельзя передавать сведения из proxy-заголовков вместо
 * TLS-сессии. Сервер ограничивает число соединений и время чтения тела.
 */
internal class HostRunnerHttpsEndpoint(
    private val rawPath: String,
    private val host: HostRunnerAttestation,
) {
    init {
        require(rawPath.startsWith('/') && rawPath.none { it == '?' || it == '#' || it.isISOControl() })
    }

    /** [body] — ограниченный HTTP-сервером поток тела, а не поток сокета. */
    fun answer(
        tls: SSLSession?,
        method: String,
        requestTarget: String,
        headers: Map<String, List<String>>,
        body: InputStream,
    ): Reply {
        val peer = fingerprint(tls) ?: return Reply(403)
        if (requestTarget != rawPath) return Reply(404)
        if (method != "POST") return Reply(405, allow = "POST")
        val media = headers.valuesOf("Content-Type").singleOrNull()?.trim()
        if (!"application/json".equals(media, ignoreCase = true) &&
            !"application/json; charset=utf-8".equals(media, ignoreCase = true)) return Reply(415)
        if (headers.valuesOf("Transfer-Encoding").isNotEmpty()) return Reply(400)
        val encodings = headers.valuesOf("Content-Encoding")
        if (encodings.isNotEmpty() && !"identity".equals(encodings.singleOrNull()?.trim(), ignoreCase = true)) {
            return Reply(415)
        }
        val length = headers.valuesOf("Content-Length").singleOrNull()?.trim()
            ?.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } } ?: return Reply(400)
        val size = length.toIntOrNull() ?: return Reply(413)
        if (size > MAX_CONTROLLER_REQUEST_BYTES) return Reply(413)
        if (size == 0) return Reply(400)
        val bytes = ByteArray(size)
        try {
            var offset = 0
            while (offset < size) {
                val count = body.read(bytes, offset, size - offset)
                if (count <= 0) return Reply(400)
                offset += count
            }
            if (body.read() != -1) return Reply(400)
        } catch (_: IOException) {
            return Reply(400)
        }
        return when (val result = host.answer(peer, bytes)) {
            is Outcome.Success -> Reply(200, result.value)
            is Outcome.Failure -> Reply(if (result.errors.any { it.code == DiagCode.VALUE_INVALID }) 400 else 403)
        }
    }

    /**
     * Идентификатор для списка допуска: SHA-256 DER листового сертификата,
     * а не Subject/DN. Само наличие сертификата не даёт прав на сессию.
     */
    private fun fingerprint(tls: SSLSession?): String? {
        if (tls == null || !tls.isValid || tls.protocol !in supportedProtocols) return null
        return try {
            val certificate = tls.peerCertificates.firstOrNull() as? X509Certificate ?: return null
            Hashing.sha256(certificate.encoded).hex
        } catch (_: SSLPeerUnverifiedException) {
            null
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    private fun Map<String, List<String>>.valuesOf(name: String): List<String> =
        entries.filter { it.key.equals(name, ignoreCase = true) }.flatMap { it.value }

    data class Reply(val status: Int, val body: ByteArray? = null, val allow: String? = null) {
        val headers: Map<String, String> get() = buildMap {
            put("Cache-Control", "no-store")
            if (body != null) put("Content-Type", "application/json; charset=utf-8")
            if (allow != null) put("Allow", allow)
        }
    }

    private companion object {
        val supportedProtocols = setOf("TLSv1.2", "TLSv1.3")
    }
}

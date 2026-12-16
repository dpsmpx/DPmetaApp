package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

/** Настройка поступает от доверенного контура, никогда из адреса SSH или ответа гостя. */
internal class RunnerControllerConfig private constructor(
    private val endpoint: URL,
    private val key: ECPublicKey,
) {
    fun source(clock: Clock): RunnerAttestationSource =
        SignedRunnerAttestationSource(key, HttpsRunnerAttestationExchange(endpoint, clock)::exchange, clock)

    companion object {
        fun parse(endpoint: String, publicKeySpki: ByteArray): Outcome<RunnerControllerConfig> {
            if (endpoint.length !in 1..2048 || publicKeySpki.size !in 1..512) return invalid()
            val uri = try {
                URI(endpoint).parseServerAuthority()
            } catch (_: URISyntaxException) {
                return invalid()
            }
            if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrBlank() ||
                uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                uri.rawPath.isNullOrEmpty() || (uri.port != -1 && uri.port !in 1..65535)) return invalid()
            val key = try {
                val parsed = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKeySpki))
                if (parsed !is ECPublicKey || !isControllerP256Key(parsed) ||
                    !parsed.encoded.contentEquals(publicKeySpki)) return invalid()
                parsed
            } catch (_: GeneralSecurityException) {
                return invalid()
            }
            return Outcome.success(RunnerControllerConfig(uri.toURL(), key))
        }

        private fun invalid(): Outcome.Failure =
            Outcome.failure(DiagCode.VALUE_INVALID, "нужны адрес HTTPS контроллера и отдельный открытый ключ P-256")
    }
}

internal class HttpsRunnerAttestationExchange(
    private val endpoint: URL,
    private val clock: Clock,
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
) {
    fun exchange(challenge: ControllerChallenge): Outcome<SignedControllerAttestation> {
        val request = CanonicalJson.bytes(JsonObject.of(
            "schema" to JsonString("dpai.runner-workspace-challenge.v1"),
            "session" to JsonString(challenge.session.value),
            "target" to JsonString(challenge.target.value),
            "location" to JsonString(challenge.location),
            "nonce" to JsonString(challenge.nonce),
        ))
        val started = clock.monotonicNanos()
        return try {
            val connection = open(endpoint)
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = CONNECT_MILLIS
                connection.readTimeout = READ_MILLIS
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Cache-Control", "no-store")
                connection.setFixedLengthStreamingMode(request.size)
                connection.outputStream.use { it.write(request) }
                when (connection.responseCode) {
                    200 -> read(connection, started)
                    401, 403, 404, 409, 410 -> Outcome.failure(
                        DiagCode.OPERATION_NOT_ALLOWED, "контроллер не подтвердил допуск",
                    )
                    else -> unavailable()
                }
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            unavailable()
        }
    }

    private fun read(connection: HttpsURLConnection, started: Long): Outcome<SignedControllerAttestation> {
        val mediaType = connection.contentType?.substringBefore(';')?.trim()
        val encoding = connection.contentEncoding?.trim()
        if (!"application/json".equals(mediaType, ignoreCase = true) ||
            (encoding != null && !"identity".equals(encoding, ignoreCase = true)) ||
            connection.contentLength > MAX_REPLY_BYTES) return invalidReply()
        val bytes = connection.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (true) {
                if (clock.monotonicNanos() - started > BUDGET_NANOS) return unavailable()
                val count = input.read(buf, 0, minOf(buf.size, MAX_REPLY_BYTES - out.size() + 1))
                if (count < 0) break
                if (out.size() + count > MAX_REPLY_BYTES) return invalidReply()
                out.write(buf, 0, count)
            }
            out.toByteArray()
        }
        if (clock.monotonicNanos() - started > BUDGET_NANOS) return unavailable()
        if (connection.contentLength >= 0 && connection.contentLength != bytes.size) return invalidReply()
        return decode(bytes)?.let { Outcome.success(it) } ?: invalidReply()
    }

    private fun decode(bytes: ByteArray): SignedControllerAttestation? {
        val text = bytes.toString(Charsets.UTF_8)
        if (!text.toByteArray(Charsets.UTF_8).contentEquals(bytes)) return null
        val json = (PARSER.parse(text).valueOrNull() as? JsonObject) ?: return null
        if (json.fields.keys != RESPONSE_FIELDS || json.string("schema") != CONTROLLER_ATTESTATION_SCHEMA) return null
        val session = IdKinds.SESSION.parse(json.string("session") ?: return null).valueOrNull() ?: return null
        val target = IdKinds.TARGET.parse(json.string("target") ?: return null).valueOrNull() ?: return null
        val location = json.string("location") ?: return null
        val workDir = json.string("workDir") ?: return null
        val fingerprint = json.string("fingerprint") ?: return null
        val observed = json.timestamp("observedAt") ?: return null
        val expires = json.timestamp("expiresAt") ?: return null
        val nonce = json.string("nonce") ?: return null
        val encoded = json.string("signature") ?: return null
        if (encoded.length !in 11..96) return null
        val signature = try {
            Base64.getUrlDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (Base64.getUrlEncoder().withoutPadding().encodeToString(signature) != encoded) return null
        return SignedControllerAttestation(
            RunnerWorkspaceAttestation(session, target, location, workDir, fingerprint, observed, expires),
            nonce, signature,
        )
    }

    private fun JsonObject.string(key: String) = (this[key] as? JsonString)?.value
    private fun JsonObject.timestamp(key: String): Timestamp? =
        (this[key] as? JsonNumber)?.literal?.toLongOrNull()?.let { Timestamp(it) }

    private fun invalidReply(): Outcome.Failure =
        Outcome.failure(DiagCode.STATE_CONFLICT, "недопустимый формат ответа контроллера")
    private fun unavailable(): Outcome.Failure =
        Outcome.failure(DiagCode.NETWORK_UNREACHABLE, "подтверждение контроллера по HTTPS недоступно")

    private companion object {
        const val CONNECT_MILLIS = 3_000
        const val READ_MILLIS = 3_000
        const val BUDGET_NANOS = 8_000_000_000L
        const val MAX_REPLY_BYTES = 16 * 1024
        val PARSER = JsonParser(JsonParser.Limits(maxChars = MAX_REPLY_BYTES, maxDepth = 2))
        val RESPONSE_FIELDS = setOf(
            "schema", "session", "target", "location", "workDir", "fingerprint", "observedAt", "expiresAt", "nonce", "signature",
        )
    }
}

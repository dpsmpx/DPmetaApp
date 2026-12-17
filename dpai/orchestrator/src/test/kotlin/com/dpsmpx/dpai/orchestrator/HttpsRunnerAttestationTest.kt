package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.net.ssl.HttpsURLConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class HttpsRunnerAttestationTest {
    private val endpoint = URI("https://controller.example/v1/attest").toURL()
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(41))
    private val proof = RunnerWorkspaceAttestation(
        ids.next(IdKinds.SESSION), ids.next(IdKinds.TARGET), "a".repeat(64), "/проект", "b".repeat(64),
        clock.now(), clock.now() + 30.seconds,
    )
    private val key = generateKey("secp256r1")
    private val challenge = ControllerChallenge(proof.session, proof.target, proof.location, "c".repeat(43))

    @Test fun postsOnlyChallengeAndVerifiesSignedReply() {
        val connection = Fixture(endpoint) {
            val request = assertIs<JsonObject>(JsonParser().parse(it).valueOrNull())
            assertEquals(setOf("schema", "session", "target", "location", "nonce"), request.fields.keys)
            assertEquals(JsonString("dpai.runner-workspace-challenge.v1"), request["schema"])
            assertEquals(JsonString(proof.session.value), request["session"])
            assertEquals(JsonString(proof.target.value), request["target"])
            assertEquals(JsonString(proof.location), request["location"])
            val nonce = assertIs<JsonString>(request["nonce"]).value
            assertEquals(32, Base64.getUrlDecoder().decode(nonce).size)
            signed(nonce)
        }
        val exchange = HttpsRunnerAttestationExchange(endpoint, clock) {
            assertEquals(endpoint, it)
            connection
        }
        val source = SignedRunnerAttestationSource(key.public as ECPublicKey, exchange::exchange, clock)
        assertEquals(proof, source.read(proof.session, proof.target, proof.location).valueOrNull())
        assertEquals("POST", connection.requestMethod)
        assertEquals("application/json; charset=utf-8", connection.getRequestProperty("Content-Type"))
        assertEquals("no-store", connection.getRequestProperty("Cache-Control"))
        assertFalse(connection.instanceFollowRedirects)
        assertTrue(connection.disconnected)
    }

    @Test fun rejectsRedirectOrDenialWithoutReadingBody() {
        for ((status, code) in listOf(307 to DiagCode.NETWORK_UNREACHABLE, 403 to DiagCode.OPERATION_NOT_ALLOWED)) {
            val connection = Fixture(endpoint, status) { error("тело не должно читаться") }
            assertEquals(code, exchange(connection).errors.single().code)
            assertFalse(connection.instanceFollowRedirects)
            assertTrue(connection.disconnected)
        }
    }

    @Test fun rejectsMalformedAndOversizedRepliesEvenWithoutContentLength() {
        val valid = signed(challenge.nonce).toString(Charsets.UTF_8)
        val bodies = listOf(
            valid.replace("dpai.runner-workspace-attestation.v1", "unknown").toByteArray(),
            (valid.dropLast(1) + ",\"unexpected\":true}").toByteArray(),
            (valid.dropLast(1) + ",\"nonce\":\"duplicate\"}").toByteArray(),
            valid.replace("\"expiresAt\":${proof.expiresAt.epochMillis}", "\"expiresAt\":\"${proof.expiresAt.epochMillis}\"").toByteArray(),
            byteArrayOf(0xc3.toByte(), 0x28),
            ByteArray(16 * 1024 + 1) { ' '.code.toByte() },
        )
        for (body in bodies) {
            val connection = Fixture(endpoint) { body }
            assertEquals(DiagCode.STATE_CONFLICT, exchange(connection).errors.single().code)
            assertTrue(connection.disconnected)
        }
    }

    @Test fun rejectsWrongMediaAndTruncatedBodies() {
        val wrongMedia = Fixture(endpoint, mediaType = "text/html") { error("тело не должно читаться") }
        val wrongEncoding = Fixture(endpoint, encoding = "gzip") { error("тело не должно читаться") }
        val tooLarge = Fixture(endpoint, length = 20_000) { error("тело не должно читаться") }
        val truncated = Fixture(endpoint, length = 800) { signed(challenge.nonce) }
        for (connection in listOf(wrongMedia, wrongEncoding, tooLarge, truncated)) {
            assertEquals(DiagCode.STATE_CONFLICT, exchange(connection).errors.single().code)
            assertTrue(connection.disconnected)
        }
    }

    @Test fun networkFailureDoesNotLeakEndpointOrExceptionDetails() {
        val result = HttpsRunnerAttestationExchange(endpoint, clock) {
            throw IOException("не выводить: " + endpoint)
        }.exchange(challenge)
        val error = result.errors.single()
        assertEquals(DiagCode.NETWORK_UNREACHABLE, error.code)
        assertFalse(error.toString().contains(endpoint.host))
    }

    @Test fun requiresExplicitHttpsEndpointAndCanonicalP256PublicKey() {
        val spki = key.public.encoded
        assertIs<Outcome.Success<*>>(RunnerControllerConfig.parse(endpoint.toString(), spki))
        for (address in listOf(
            "http://controller.example/v1/attest", "https://controller.example",
            "https://user@controller.example/v1/attest", "https://controller.example/v1/attest?key=x",
            "https://controller.example/v1/attest#frag", "https://controller.example:0/v1/attest",
            "//controller.example/v1/attest", "https://controller.example:65536/v1/attest",
        )) assertIs<Outcome.Failure>(RunnerControllerConfig.parse(address, spki))
        for (wrongKey in listOf(
            key.private.encoded, generateKey("secp384r1").public.encoded, byteArrayOf(1), spki + byteArrayOf(0),
        )) assertIs<Outcome.Failure>(RunnerControllerConfig.parse(endpoint.toString(), wrongKey))
    }

    private fun exchange(connection: Fixture) = HttpsRunnerAttestationExchange(endpoint, clock) { connection }.exchange(challenge)

    private fun signed(nonce: String): ByteArray {
        val payload = SignedControllerAttestation(proof, nonce, byteArrayOf())
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private)
            update(payload.signingBytes())
            sign()
        }
        return CanonicalJson.bytes(JsonObject(payload.payload().fields +
            ("signature" to JsonString(Base64.getUrlEncoder().withoutPadding().encodeToString(signature)))))
    }

    private fun generateKey(curve: String) = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(curve))
    }.generateKeyPair()

    internal class Fixture(
        endpoint: URL,
        private val status: Int = 200,
        private val mediaType: String = "application/json; charset=utf-8",
        private val encoding: String? = "identity",
        private val length: Int = -1,
        private val body: (String) -> ByteArray,
    ) : HttpsURLConnection(endpoint) {
        private val written = ByteArrayOutputStream()
        var disconnected = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getCipherSuite() = "fixture"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getOutputStream() = written
        override fun getResponseCode() = status
        override fun getContentType() = mediaType
        override fun getContentEncoding() = encoding
        override fun getContentLength() = length
        override fun getInputStream() = ByteArrayInputStream(body(written.toString(Charsets.UTF_8.name())))
    }
}

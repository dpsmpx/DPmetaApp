package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.execution.agent.MockAgentHost
import com.dpsmpx.dpai.execution.claude.ClaudeCodeCliRunner
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

class RunnerControllerTrustTest {
    private val clock = ManualClock()
    private val random = RandomSource.seeded(856)
    private val ids = IdGenerator(clock, random)
    private val target = ids.next(IdKinds.TARGET)
    private val location = "a".repeat(64)
    private val endpoint = "https://controller.example/v1/attest"
    private val keyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val spki = encode(keyPair.public.encoded)
    private val settings = JsonObject.of(
        "schema" to JsonString("dpai.runner-controller-trust.v1"),
        "target" to JsonString(target.value),
        "location" to JsonString(location),
        "endpoint" to JsonString(endpoint),
        "publicKeySpki" to JsonString(spki),
    )

    @Test fun canBindOnlyTheExactConfiguredTargetAndLocation() {
        val trust = assertIs<Outcome.Success<RunnerControllerTrust>>(RunnerControllerTrust.parse(CanonicalJson.bytes(settings))).value
        val host = MockAgentHost(clock, ids)
        val agent = AgentClient(host, listOf("dpai"), null, "тест")
        val cli = ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) })
        val admission = AiAdmission()
        val other = ids.next(IdKinds.TARGET)
        assertIs<Outcome.Success<AdmittedRunner>>(trust.bind(cli, agent, target, location, admission, clock))
        for ((id, route) in listOf(other to location, target to "b".repeat(64), target to "")) {
            val result = trust.bind(cli, agent, id, route, admission, clock)
            assertEquals(DiagCode.STATE_CONFLICT, result.errors.single().code)
        }
        assertEquals(0, admission.active())
    }

    @Test fun rejectsWrongSchemaAddressScopeAndKeyWithoutEchoingTheDocument() {
        val mutations = listOf(
            "schema" to "dpai.runner-controller-trust.v2",
            "target" to ids.next(IdKinds.SESSION).value,
            "location" to location.uppercase(),
            "endpoint" to "http://controller.example/v1/attest",
            "endpoint" to "$endpoint?token=donotquote",
            "publicKeySpki" to "$spki=",
            "publicKeySpki" to encode(keyPair.private.encoded),
            "unexpected" to "extra",
        )
        for ((field, value) in mutations) {
            val bytes = CanonicalJson.bytes(JsonObject(settings.fields + (field to JsonString(value))))
            val error = RunnerControllerTrust.parse(bytes).errors.single()
            assertEquals(DiagCode.VALUE_INVALID, error.code)
            assertFalse(error.toString().contains("controller.example"))
            assertFalse(error.toString().contains(spki))
        }
    }

    @Test fun rejectsMissingDuplicateNestedAndOversizedInput() {
        val duplicate = CanonicalJson.write(settings).dropLast(1) + ",\"location\":\"$location\"}"
        val malformed = listOf(
            CanonicalJson.bytes(JsonObject(settings.fields - "publicKeySpki")),
            CanonicalJson.bytes(JsonObject(settings.fields + ("target" to JsonObject(emptyMap())))),
            duplicate.toByteArray(),
            byteArrayOf(0xc3.toByte(), 0x28),
            ByteArray(4097),
        )
        for (bytes in malformed) assertIs<Outcome.Failure>(RunnerControllerTrust.parse(bytes))
    }

    @Test fun v2RequiresTwoDistinctPinsAndDoesNotBindWithoutIdentity() {
        val serverPin = "c".repeat(64)
        val clientPin = "d".repeat(64)
        val fields = settings.fields + mapOf(
            "schema" to JsonString("dpai.runner-controller-trust.v2"),
            "tlsServerCertSha256" to JsonString(serverPin),
            "tlsClientCertSha256" to JsonString(clientPin),
        )
        fun parse(fields: Map<String, com.dpsmpx.dpai.core.serialization.JsonValue>) =
            RunnerControllerTrust.parse(CanonicalJson.bytes(JsonObject(fields)))
        val trust = assertIs<Outcome.Success<RunnerControllerTrust>>(parse(fields)).value
        assertEquals(serverPin, trust.tlsServerFingerprint)
        assertEquals(clientPin, trust.tlsClientFingerprint)
        val agent = AgentClient(MockAgentHost(clock, ids), listOf("dpai"), null, "тест")
        val cli = ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) })
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, trust.bind(cli, agent, target, location, AiAdmission(), clock).errors.single().code)
        assertEquals(DiagCode.STATE_CONFLICT,
            trust.bind(cli, agent, target, "f".repeat(64), AiAdmission(), clock).errors.single().code)
        for (invalid in listOf(
            fields - "tlsClientCertSha256",
            fields + ("tlsClientCertSha256" to JsonString(clientPin.uppercase())),
            fields + ("tlsClientCertSha256" to JsonString(serverPin)),
            fields + ("schema" to JsonString("dpai.runner-controller-trust.v1")),
        )) assertIs<Outcome.Failure>(parse(invalid))
    }

    private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

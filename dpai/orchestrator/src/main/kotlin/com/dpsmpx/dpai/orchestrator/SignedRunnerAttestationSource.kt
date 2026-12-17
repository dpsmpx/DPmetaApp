package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.Signature
import java.security.interfaces.ECKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.util.Base64

internal data class ControllerChallenge(
    val session: SessionId,
    val target: ExecutionTargetId,
    val location: String,
    val nonce: String,
) {
    fun wireBytes(): ByteArray = CanonicalJson.bytes(JsonObject.of(
        "schema" to JsonString(CONTROLLER_CHALLENGE_SCHEMA),
        "session" to JsonString(session.value), "target" to JsonString(target.value),
        "location" to JsonString(location), "nonce" to JsonString(nonce),
    ))
}

internal const val CONTROLLER_CHALLENGE_SCHEMA = "dpai.runner-workspace-challenge.v1"
internal const val CONTROLLER_ATTESTATION_SCHEMA = "dpai.runner-workspace-attestation.v1"

internal data class SignedControllerAttestation(
    val proof: RunnerWorkspaceAttestation,
    val nonce: String,
    val signature: ByteArray,
) {
    fun signingBytes(): ByteArray = CanonicalJson.bytes(payload())

    fun wireBytes(): ByteArray = CanonicalJson.bytes(JsonObject(payload().fields +
        ("signature" to JsonString(Base64.getUrlEncoder().withoutPadding().encodeToString(signature)))))

    fun payload(): JsonObject = JsonObject.of(
        "schema" to JsonString(CONTROLLER_ATTESTATION_SCHEMA),
        "session" to JsonString(proof.session.value),
        "target" to JsonString(proof.target.value),
        "location" to JsonString(proof.location),
        "workDir" to JsonString(proof.workDir),
        "fingerprint" to JsonString(proof.fingerprint),
        "observedAt" to JsonNumber.of(proof.observedAt.epochMillis),
        "expiresAt" to JsonNumber.of(proof.expiresAt.epochMillis),
        "nonce" to JsonString(nonce),
    )
}

/**
 * Проверяет ответ отдельной управляющей стороны. Открытый ключ закрепляется
 * конфигурацией хоста, а не берётся из ответа, ключа SSH или журнала гостя.
 * Транспорт получает только идентификаторы маршрута и случайный вызов.
 */
internal class SignedRunnerAttestationSource(
    private val pinnedKey: ECPublicKey,
    private val exchange: (ControllerChallenge) -> Outcome<SignedControllerAttestation>,
    private val clock: Clock,
    private val random: RandomSource = RandomSource.secure(),
) : RunnerAttestationSource {
    override fun read(session: SessionId, target: ExecutionTargetId, location: String): Outcome<RunnerWorkspaceAttestation?> {
        if (!HASH.matches(location)) return denied()
        val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(random.nextBytes(32))
        val request = ControllerChallenge(session, target, location, nonce)
        val reply = when (val result = exchange(request)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value
        }
        val proof = reply.proof
        val now = clock.now()
        if (reply.nonce != request.nonce || proof.session != session || proof.target != target ||
            proof.location != location || !HASH.matches(proof.fingerprint) ||
            proof.workDir.isBlank() || proof.workDir.length > 4096 || proof.workDir.any(Char::isISOControl) ||
            proof.observedAt > now || proof.expiresAt <= now || reply.signature.size !in 8..72) return denied()
        val lifetime = try {
            Math.subtractExact(proof.expiresAt.epochMillis, proof.observedAt.epochMillis)
        } catch (_: ArithmeticException) {
            return denied()
        }
        if (lifetime !in 1L..60_000L || !verified(reply)) return denied()
        return Outcome.success(proof)
    }

    private fun verified(reply: SignedControllerAttestation): Boolean = try {
        isControllerP256Key(pinnedKey) && Signature.getInstance("SHA256withECDSA").run {
            initVerify(pinnedKey)
            update(reply.signingBytes())
            verify(reply.signature)
        }
    } catch (_: GeneralSecurityException) {
        false
    }

    private fun denied(): Outcome.Failure =
        Outcome.failure(DiagCode.STATE_CONFLICT, "подтверждение контроллера не совпало с запросом или не прошло проверку")

    private companion object {
        val HASH = Regex("[0-9a-f]{64}")
    }
}

internal fun isControllerP256Key(key: ECKey): Boolean {
    val expected = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
        .getParameterSpec(ECParameterSpec::class.java)
    val actual = key.params ?: return false
    return actual.curve == expected.curve && actual.generator == expected.generator &&
        actual.order == expected.order && actual.cofactor == expected.cofactor
}

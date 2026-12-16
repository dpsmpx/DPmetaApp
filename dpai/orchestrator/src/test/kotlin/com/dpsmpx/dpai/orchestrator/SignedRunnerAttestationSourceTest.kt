package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SignedRunnerAttestationSourceTest {
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(501))
    private val session = ids.next(IdKinds.SESSION)
    private val target = ids.next(IdKinds.TARGET)
    private val location = "a".repeat(64)
    private val proof = RunnerWorkspaceAttestation(session, target, location, "/work", "b".repeat(64),
        clock.now(), clock.now() + 30.seconds)
    private val trusted = key()

    private fun key(curve: String = "secp256r1"): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(curve))
    }.generateKeyPair()

    private fun signed(nonce: String, evidence: RunnerWorkspaceAttestation = proof, signer: KeyPair = trusted): SignedControllerAttestation {
        val reply = SignedControllerAttestation(evidence, nonce, byteArrayOf())
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(signer.private)
            update(reply.signingBytes())
            sign()
        }
        return reply.copy(signature = signature)
    }

    private fun source(
        verifier: KeyPair = trusted, respond: (ControllerChallenge) -> Outcome<SignedControllerAttestation>,
    ) = SignedRunnerAttestationSource(verifier.public as ECPublicKey, respond, clock, RandomSource.seeded(502))

    @Test fun acceptsPinnedSignatureAndIssuesUniqueChallenges() {
        val challenges = mutableListOf<ControllerChallenge>()
        val source = source {
            challenges += it
            Outcome.success(signed(it.nonce))
        }
        repeat(2) { assertEquals(proof, source.read(session, target, location).valueOrNull()) }
        assertEquals(2, challenges.size)
        assertEquals(session, challenges[0].session)
        assertEquals(target, challenges[0].target)
        assertEquals(location, challenges[0].location)
        assertNotEquals(challenges[0].nonce, challenges[1].nonce)
    }

    @Test fun rejectsReplayOnAnotherChallengeEvenBeforeExpiry() {
        var replay: SignedControllerAttestation? = null
        val source = source {
            Outcome.success(replay ?: signed(it.nonce).also { first -> replay = first })
        }
        assertEquals(proof, source.read(session, target, location).valueOrNull())
        assertIs<Outcome.Failure>(source.read(session, target, location))
    }

    @Test fun rejectsUntrustedSignerUnsupportedCurveAndEditedPayload() {
        val foreign = key()
        assertIs<Outcome.Failure>(source { Outcome.success(signed(it.nonce, signer = foreign)) }.read(session, target, location))
        val unsupported = key("secp384r1")
        assertIs<Outcome.Failure>(source(unsupported) { Outcome.success(signed(it.nonce)) }.read(session, target, location))
        for (tampered in listOf(proof.copy(workDir = "/other"), proof.copy(fingerprint = "c".repeat(64)),
            proof.copy(expiresAt = clock.now() + 45.seconds))) {
            val source = source { Outcome.success(signed(it.nonce).copy(proof = tampered)) }
            assertIs<Outcome.Failure>(source.read(session, target, location))
        }
    }

    @Test fun evenValidSignatureCannotAuthorizeWrongRouteOrValidityWindow() {
        val invalid = listOf(
            proof.copy(session = ids.next(IdKinds.SESSION)), proof.copy(target = ids.next(IdKinds.TARGET)),
            proof.copy(location = "c".repeat(64)), proof.copy(workDir = ""), proof.copy(fingerprint = "bad"),
            proof.copy(observedAt = clock.now() + 1.seconds), proof.copy(expiresAt = clock.now()),
            proof.copy(expiresAt = clock.now() + 2.minutes), proof.copy(observedAt = Timestamp(Long.MIN_VALUE)),
        )
        for (evidence in invalid) {
            val source = source { Outcome.success(signed(it.nonce, evidence)) }
            assertEquals(DiagCode.STATE_CONFLICT, source.read(session, target, location).errors.single().code)
        }
    }

    @Test fun transportFailureRemainsFailure() {
        val failure = Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "контроллер отозвал подтверждение")
        val source = source { failure }
        assertEquals(failure, source.read(session, target, location))
    }
}

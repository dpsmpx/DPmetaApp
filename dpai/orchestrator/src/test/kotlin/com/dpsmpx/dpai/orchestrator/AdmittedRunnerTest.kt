package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.execution.agent.MockAgentHost
import com.dpsmpx.dpai.execution.claude.ClaudeCodeCliRunner
import com.dpsmpx.dpai.execution.claude.ClaudeRequest
import com.dpsmpx.dpai.execution.claude.ClaudeRunner
import com.dpsmpx.dpai.execution.claude.RunnerState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class AdmittedRunnerTest {
    private val clock = ManualClock()
    private val random = RandomSource.seeded(225)
    private val ids = IdGenerator(clock, random)
    private val host = MockAgentHost(clock, ids)
    private val agent = AgentClient(host, listOf("dpai"), null, "тест")
    private val target = ids.next(IdKinds.TARGET)
    private val model = AiModelRef.native(Executor.CLAUDE, "model-a")
    private val gate = AiAdmission().also { it.configure("unconfigured", AiModePolicy(AiMode.SINGLE, listOf(model)), true) }
    private fun runner(g: AiAdmission = gate) = AdmittedRunner(ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) }), agent, target, g)
    private val request = ClaudeRequest("Проверить проект", model = "model-a", fallbackModel = "other")

    @Test fun cliBlocksCompetingLaunchAndPreservesContinuationAfterNormalExit() {
        val r = runner()
        val session = ids.next(IdKinds.SESSION)
        assertIs<Outcome.Success<*>>(r.start(session, request))
        assertEquals(1, gate.active())
        val command = host.spec(session)!!.command
        assertFalse("--fallback-model" in command)
        assertTrue("Agent" in command)
        val other = ids.next(IdKinds.SESSION)
        assertIs<Outcome.Failure>(r.start(other, request))
        assertEquals(null, host.spec(other))
        host.exit(session, 0)
        r.stream(session)
        assertEquals(0, gate.active())
        assertIs<Outcome.Success<*>>(r.send(session, request))
        assertEquals(2, agent.status(session).valueOrNull()!!.turn)
        assertEquals(1, gate.active())
        r.cancel(session)
        assertEquals(0, gate.active())
    }

    @Test fun preparedSessionIsPromotedBeforeLaunchAndCleanupCannotReleaseIt() {
        val session = ids.next(IdKinds.SESSION)
        val r = runner()
        assertIs<Outcome.Success<*>>(gate.prepareNative(session.value, model, target))
        assertIs<Outcome.Failure>(r.start(ids.next(IdKinds.SESSION), request))
        assertIs<Outcome.Success<*>>(r.start(session, request))
        assertEquals(1, gate.active())
        assertEquals(session.value, gate.snapshot().pending.single().owner)
        assertEquals(1, gate.snapshot().pending.single().turn)
        gate.abandonPreparation(session.value)
        assertEquals(1, gate.active())
        host.exit(session, 0)
        r.stream(session)
        assertEquals(0, gate.active())
    }

    @Test fun failedDurablePromotionDoesNotCallAgentStart() {
        val g = AiAdmission()
        g.install(Outcome.success(gate.snapshot())) {
            Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.STORAGE_IO_FAILED, "disk")
        }
        val session = ids.next(IdKinds.SESSION)
        assertIs<Outcome.Success<*>>(g.prepareNative(session.value, model, target))
        assertIs<Outcome.Failure>(runner(g).start(session, request))
        assertEquals(null, host.spec(session))
        assertEquals(1, g.active())
        g.abandonPreparation(session.value)
        assertEquals(0, g.active())
    }

    @Test fun appRestartKeepsRemoteRunReservedUntilConfirmedExit() {
        val r = runner()
        val session = ids.next(IdKinds.SESSION)
        val started = r.start(session, request).valueOrNull()!!
        val restored = AiAdmission()
        restored.install(Outcome.success(gate.snapshot())) { Outcome.success(Unit) }
        val adopted = runner(restored)
        host.reachable = false
        adopted.adopt(session, started.provider, 0, true)
        assertEquals(1, restored.active())
        assertIs<Outcome.Failure>(adopted.start(ids.next(IdKinds.SESSION), request))
        host.reachable = true
        host.exit(session, 0)
        assertIs<Outcome.Success<*>>(adopted.reconcile(session))
        assertEquals(0, restored.active())
    }

    @Test fun previousExitedTurnDoesNotClearNewUnconfirmedIntent() {
        val r = runner()
        val session = ids.next(IdKinds.SESSION)
        r.start(session, request)
        host.exit(session, 0)
        r.stream(session)
        // Намерение следующего хода записано, но ответа на start пока нет.
        gate.acquire(session.value, model, target, turn = 2, location = com.dpsmpx.dpai.core.hashing.Hashing.sha256(target.value).hex)
        assertIs<Outcome.Success<*>>(r.reconcile(session))
        assertEquals(1, gate.active())
    }

    @Test fun laterExitedTurnCannotReconcileEarlierDurableIntent() {
        val session = ids.next(IdKinds.SESSION)
        val r = runner()
        assertIs<Outcome.Success<*>>(r.start(session, request))
        val earlier = gate.snapshot()
        host.exit(session, 0)
        r.stream(session)
        assertIs<Outcome.Success<*>>(r.send(session, request))
        host.exit(session, 0)
        r.stream(session)
        assertEquals(2, agent.status(session).valueOrNull()!!.turn)

        // Восстановили старый снимок, а на target уже был следующий ход.
        val restored = AiAdmission()
        restored.install(Outcome.success(earlier)) { Outcome.success(Unit) }
        val result = runner(restored).reconcile(session)
        assertIs<Outcome.Failure>(result)
        assertEquals(com.dpsmpx.dpai.core.diagnostics.DiagCode.STATE_CONFLICT, result.errors.first().code)
        assertEquals(earlier, restored.snapshot())
        assertEquals(1, restored.active())
        assertIs<Outcome.Failure>(runner(restored).start(ids.next(IdKinds.SESSION), request))
    }

    @Test fun editingTargetAddressCannotConfirmOldRunOnDifferentHost() {
        val session = ids.next(IdKinds.SESSION)
        val r = runner()
        r.start(session, request)
        host.exit(session, 0)
        val moved = AdmittedRunner(ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) }), agent, target, gate, "b".repeat(64))
        assertIs<Outcome.Failure>(moved.reconcile(session))
        assertEquals(1, gate.active())
        assertIs<Outcome.Success<*>>(r.reconcile(session))
        assertEquals(0, gate.active())
    }

    @Test fun changedAddressBlocksAllOperationsBeforeTouchingDelegate() {
        val session = ids.next(IdKinds.SESSION)
        val r = runner()
        val started = assertIs<Outcome.Success<com.dpsmpx.dpai.execution.claude.RunnerState>>(r.start(session, request)).value
        val before = gate.snapshot()
        val original = ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) })
        val spy = object : com.dpsmpx.dpai.execution.claude.ClaudeRunner by original {
            override fun inspect(session: com.dpsmpx.dpai.core.ids.SessionId): Outcome<com.dpsmpx.dpai.execution.claude.RunnerState> = error("wrong host inspect")
            override fun stream(session: com.dpsmpx.dpai.core.ids.SessionId): Outcome<List<com.dpsmpx.dpai.execution.claude.RunnerUpdate>> = error("wrong host stream")
            override fun cancel(session: com.dpsmpx.dpai.core.ids.SessionId): Outcome<com.dpsmpx.dpai.execution.claude.RunnerState> = error("wrong host cancel")
            override fun pause(session: com.dpsmpx.dpai.core.ids.SessionId): Outcome<com.dpsmpx.dpai.execution.claude.RunnerState> = error("wrong host pause")
            override fun terminate(session: com.dpsmpx.dpai.core.ids.SessionId): Outcome<com.dpsmpx.dpai.execution.claude.RunnerState> = error("wrong host terminate")
            override fun adopt(session: com.dpsmpx.dpai.core.ids.SessionId, provider: ProviderSessionId, afterSequence: Long, turnRunning: Boolean, executor: Executor): Outcome<com.dpsmpx.dpai.execution.claude.RunnerState> = error("wrong host adopt")
        }
        for (moved in listOf(
            AdmittedRunner(spy, agent, target, gate, "b".repeat(64)),
            AdmittedRunner(spy, agent, ids.next(IdKinds.TARGET), gate, before.pending.single().location!!),
        )) {
            val results = listOf(moved.start(session, request), moved.send(session, request),
                moved.resume(session, request), moved.stream(session), moved.inspect(session),
                moved.pause(session), moved.cancel(session), moved.terminate(session),
                moved.adopt(session, started.provider, 0, true), moved.adopt(session, started.provider, 0, false))
            assertTrue(results.all { it.errors.single().code == com.dpsmpx.dpai.core.diagnostics.DiagCode.STATE_CONFLICT })
            assertEquals(before, gate.snapshot())
        }
        assertIs<Outcome.Success<*>>(r.cancel(session))
        assertEquals(0, gate.active())
    }

    @Test fun legacyRunnerCannotTouchStrictPreparationOrRestoredIntent() {
        val session = ids.next(IdKinds.SESSION)
        val fingerprint = "c".repeat(64)
        val location = com.dpsmpx.dpai.core.hashing.Hashing.sha256(target.value).hex
        assertIs<Outcome.Success<*>>(gate.prepareNative(session.value, model, target, environmentFingerprint = fingerprint))
        val r = runner()
        assertIs<Outcome.Failure>(r.start(session, request))
        assertEquals(null, host.spec(session))
        assertEquals(1, gate.active())
        assertIs<Outcome.Success<*>>(gate.acquireNativeTurn(session.value, model, target, 1, location, fingerprint))
        val saved = gate.snapshot()
        val restored = AiAdmission()
        restored.install(com.dpsmpx.dpai.accounts.AiRoutingState.read(saved.json())) { Outcome.success(Unit) }
        val original = ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) })
        val spy = object : com.dpsmpx.dpai.execution.claude.ClaudeRunner by original {
            override fun inspect(session: com.dpsmpx.dpai.core.ids.SessionId): Outcome<com.dpsmpx.dpai.execution.claude.RunnerState> = error("strict inspect")
            override fun cancel(session: com.dpsmpx.dpai.core.ids.SessionId): Outcome<com.dpsmpx.dpai.execution.claude.RunnerState> = error("strict cancel")
        }
        val oldRunner = AdmittedRunner(spy, agent, target, restored)
        assertIs<Outcome.Failure>(oldRunner.inspect(session))
        assertIs<Outcome.Failure>(oldRunner.cancel(session))
        assertIs<Outcome.Failure>(oldRunner.reconcile(session))
        assertEquals(saved, restored.snapshot())
    }

    private fun strictProof(session: SessionId) = RunnerWorkspaceAttestation(
        session, target, Hashing.sha256(target.value).hex, "/work", "c".repeat(64), clock.now(), clock.now() + 1.minutes,
    )

    private fun strictRunner(
        source: RunnerAttestationSource, admission: AiAdmission = gate,
        delegate: ClaudeRunner = ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) }),
    ) = AdmittedRunner(delegate, agent, target, admission, Hashing.sha256(target.value).hex, source, clock)

    @Test fun strictRunnerRequiresFreshProofMatchingSessionAddressAndRequestedDirectory() {
        val session = ids.next(IdKinds.SESSION)
        val proof = strictProof(session)
        assertIs<Outcome.Success<Unit>>(gate.prepareNative(session.value, model, target, environmentFingerprint = proof.fingerprint))
        val real = ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) })
        val spy = object : ClaudeRunner by real {
            override fun inspect(session: SessionId): Outcome<RunnerState> = error("unverified inspect")
        }
        val invalid = listOf(null, proof.copy(session = ids.next(IdKinds.SESSION)), proof.copy(target = ids.next(IdKinds.TARGET)),
            proof.copy(location = "b".repeat(64)), proof.copy(fingerprint = "d".repeat(64)),
            proof.copy(observedAt = clock.now() + 1.minutes), proof.copy(expiresAt = clock.now()))
        for (evidence in invalid) {
            val r = strictRunner(RunnerAttestationSource { _, _, _ -> Outcome.success(evidence) }, delegate = spy)
            assertIs<Outcome.Failure>(r.start(session, request.copy(workDir = proof.workDir)))
        }
        val r = strictRunner(RunnerAttestationSource { _, _, _ -> Outcome.success(proof) }, delegate = spy)
        assertIs<Outcome.Failure>(r.start(session, request.copy(workDir = "/other")))
        assertEquals(1, gate.active())
        assertEquals(emptyList(), gate.snapshot().pending)
    }

    @Test fun strictRunnerPromotesAndRestoredRunnerOnlyReconcilesWithFreshProof() {
        val session = ids.next(IdKinds.SESSION)
        var proof = strictProof(session)
        val source = RunnerAttestationSource { s, t, l ->
            assertEquals(session, s)
            assertEquals(target, t)
            assertEquals(proof.location, l)
            Outcome.success(proof)
        }
        assertIs<Outcome.Success<Unit>>(gate.prepareNative(session.value, model, target, environmentFingerprint = proof.fingerprint))
        val started = assertIs<Outcome.Success<RunnerState>>(strictRunner(source).start(session, request.copy(workDir = proof.workDir))).value
        assertEquals(proof.fingerprint, gate.snapshot().pending.single().environmentFingerprint)
        val restored = AiAdmission()
        restored.install(com.dpsmpx.dpai.accounts.AiRoutingState.read(gate.snapshot().json())) { Outcome.success(Unit) }
        val adopted = strictRunner(source, restored)
        clock.advance(1.minutes)
        assertIs<Outcome.Failure>(adopted.adopt(session, started.provider, 0, true))
        assertEquals(null, adopted.position(session))
        assertEquals(1, restored.active())
        proof = proof.copy(observedAt = clock.now(), expiresAt = clock.now() + 1.minutes)
        assertIs<Outcome.Success<*>>(adopted.adopt(session, started.provider, 0, true))
        host.exit(session, 0)
        assertIs<Outcome.Success<Unit>>(adopted.reconcile(session))
        assertEquals(0, restored.active())
    }

    @Test fun revocationDuringDurableWritePreventsLaunchWithoutDiscardingTheIntent() {
        val session = ids.next(IdKinds.SESSION)
        val proof = strictProof(session)
        var revoked = false
        val g = AiAdmission()
        g.install(Outcome.success(gate.snapshot())) { restored ->
            revoked = restored.pending.isNotEmpty()
            Outcome.success(Unit)
        }
        val source = RunnerAttestationSource { _, _, _ -> Outcome.success(proof.takeUnless { revoked }) }
        assertIs<Outcome.Success<Unit>>(g.prepareNative(session.value, model, target, environmentFingerprint = proof.fingerprint))
        val result = strictRunner(source, g).start(session, request.copy(workDir = proof.workDir))
        assertEquals(DiagCode.RECOVERY_START_UNCONFIRMED, result.errors.single().code)
        assertEquals(null, host.spec(session))
        assertEquals(proof.fingerprint, g.snapshot().pending.single().environmentFingerprint)
    }

    @Test fun recoveryCannotAdoptAnotherBackendEvenForStoppedTurn() {
        val session = ids.next(IdKinds.SESSION)
        val r = runner()
        val started = assertIs<Outcome.Success<com.dpsmpx.dpai.execution.claude.RunnerState>>(r.start(session, request)).value
        val before = gate.snapshot()
        for (running in listOf(false, true)) {
            val result = r.adopt(session, started.provider, 0, running, Executor.CODEX)
            assertEquals(com.dpsmpx.dpai.core.diagnostics.DiagCode.STATE_CONFLICT, result.errors.single().code)
            assertEquals(before, gate.snapshot())
        }
        assertIs<Outcome.Success<*>>(r.cancel(session))
    }

    @Test fun positionDoesNotConsultDelegateOnChangedAddress() {
        val session = ids.next(IdKinds.SESSION)
        val r = runner()
        assertIs<Outcome.Success<*>>(r.start(session, request))
        val original = ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) })
        val spy = object : com.dpsmpx.dpai.execution.claude.ClaudeRunner by original {
            override fun position(session: com.dpsmpx.dpai.core.ids.SessionId): Long? = error("wrong host position")
        }
        val moved = AdmittedRunner(spy, agent, target, gate, "b".repeat(64))
        assertEquals(null, moved.position(session))
        assertEquals(1, gate.active())
        assertIs<Outcome.Success<*>>(r.cancel(session))
    }

    @Test fun invalidModelDoesNotInspectOrReserve() {
        val session = ids.next(IdKinds.SESSION)
        val r = runner()
        val result = r.start(session, request.copy(model = "bad model"))
        assertEquals(com.dpsmpx.dpai.core.diagnostics.DiagCode.VALUE_INVALID, result.errors.single().code)
        assertEquals(null, host.spec(session))
        assertEquals(0, gate.active())
    }

    @Test fun admittedCodexAndGeminiUseTheExactModelWithoutDelegation() {
        for (executor in listOf(Executor.CODEX, Executor.GEMINI)) {
            val selected = AiModelRef.native(executor, "model-a")
            val g = AiAdmission()
            g.configure("unconfigured", AiModePolicy(AiMode.SINGLE, listOf(selected)), true)
            val session = ids.next(IdKinds.SESSION)
            val r = runner(g)
            assertIs<Outcome.Failure>(r.start(session, request.copy(executor = executor, model = "other")))
            assertEquals(null, host.spec(session))
            assertIs<Outcome.Success<*>>(r.start(session, request.copy(executor = executor, model = null)))
            val args = host.spec(session)!!.command
            assertTrue(args.zipWithNext().contains("-m" to "model-a"))
            if (executor == Executor.CODEX) {
                assertTrue("features.multi_agent=false" in args)
                assertTrue("features.multi_agent_v2=false" in args)
            }
            else {
                assertTrue(args.zipWithNext().contains("--extensions" to "none"))
                assertTrue(args.any { "enableAgents: false" in it && "GEMINI_CLI_SYSTEM_SETTINGS_PATH" in it })
            }
            assertIs<Outcome.Success<*>>(r.cancel(session))
        }
    }
}

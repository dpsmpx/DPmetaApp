package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.execution.agent.MockAgentHost
import com.dpsmpx.dpai.execution.claude.ClaudeCodeCliRunner
import com.dpsmpx.dpai.execution.claude.ClaudeRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import com.dpsmpx.dpai.execution.target.EnvironmentKind
import com.dpsmpx.dpai.execution.target.EnvironmentObservation
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.git.Worktree
import com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.hashing.Hashing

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

    /** Источник наблюдений в тесте — локальный fixture, не реальная изоляция. */
    private inner class StrictFixture(val session: SessionId = ids.next(IdKinds.SESSION)) {
        val repository = Repository(ids.next(IdKinds.REPOSITORY), target, "/repo")
        val tree = Worktree(ids.next(IdKinds.WORKTREE), repository.id, "/work/task", "task/1")
        var current = tree.copy(owner = session)
        val policy = EnvironmentRequirements.Required("project-1", setOf(EnvironmentKind.VM), setOf("proxy-only"))
        var environment: EnvironmentObservation? = EnvironmentObservation(target, "guest", "generation-1", "ssh-1", "rules-1",
            EnvironmentKind.VM, setOf("proxy-only"), true, clock.now(), clock.now() + 1.minutes)
        var mount: WorkspaceObservation? = WorkspaceObservation(target, "guest", "generation-1", "ssh-1", "rules-1",
            repository.id, tree.id, tree.path, tree.branch, "mount-1", true, clock.now(), clock.now() + 1.minutes)
        val location = Hashing.sha256(target.value).hex
        val route = RouteDecision("model-a", null, null, false, "test")
        val exactRequest = request.copy(workDir = tree.path)
        fun select() = CliRouteCandidates.select(listOf(target),
            CliEnvironmentAdmission({ policy }, { environment }, clock::now, { mount })).accepted.single()
        fun evidence(selected: CliRouteCandidate, owner: SessionId? = null): CliLaunchEvidence {
            val bound = selected.bindWorkspace(repository, false, tree.copy(owner = owner), owner).valueOrNull()!!
            return CliLaunchEvidence(selected, bound, session, session) { current }
        }
        fun prepare(g: AiAdmission = gate): CliLaunchEvidence {
            val selected = select()
            val evidence = evidence(selected)
            assertIs<Outcome.Success<*>>(TaskLaunchAdmission.prepareSelected(g, session, Executor.CLAUDE, route, selected, evidence))
            return evidence
        }
        fun runner(evidence: CliLaunchEvidence, g: AiAdmission = gate) = AdmittedRunner(
            ClaudeCodeCliRunner(agent, { ProviderSessionId.newUuid(random) }), agent, target, g, location,
            { id -> evidence.takeIf { id == session } },
        )
    }

    @Test fun strictRunnerPromotesCombinedProofAndRestoresOnlySameBinding() {
        val f = StrictFixture()
        val proof = f.prepare()
        val r = f.runner(proof)
        val started = assertIs<Outcome.Success<com.dpsmpx.dpai.execution.claude.RunnerState>>(r.start(f.session, f.exactRequest)).value
        val saved = gate.snapshot()
        assertEquals(proof.verify(target, f.session).valueOrNull(), saved.pending.single().environmentFingerprint)
        val restored = AiAdmission()
        restored.install(com.dpsmpx.dpai.accounts.AiRoutingState.read(saved.json())) { Outcome.success(Unit) }
        val originalMount = f.mount!!
        f.mount = originalMount.copy(mountRevision = "mount-2")
        val changed = f.runner(f.evidence(f.select(), f.session), restored)
        assertIs<Outcome.Failure>(changed.adopt(f.session, started.provider, 0, true))
        assertIs<Outcome.Failure>(changed.cancel(f.session))
        assertEquals(saved, restored.snapshot())
        f.mount = originalMount
        val resumed = f.runner(f.evidence(f.select(), f.session), restored)
        assertIs<Outcome.Success<*>>(resumed.adopt(f.session, started.provider, 0, true))
        host.exit(f.session, 0)
        assertIs<Outcome.Success<*>>(resumed.reconcile(f.session))
        assertEquals(0, restored.active())
    }

    @Test fun strictRunnerRejectsUnboundRequestPathsAndExternalMcpBeforeLaunch() {
        val f = StrictFixture()
        val r = f.runner(f.prepare())
        for (invalid in listOf(f.exactRequest.copy(workDir = null), f.exactRequest.copy(workDir = "/other"),
            f.exactRequest.copy(addDirs = listOf("/other")),
            f.exactRequest.copy(mcpConfig = com.dpsmpx.dpai.core.serialization.JsonObject.of()))) {
            assertIs<Outcome.Failure>(r.start(f.session, invalid))
            assertEquals(null, host.spec(f.session))
            assertEquals(1, gate.active())
            assertEquals(emptyList(), gate.snapshot().pending)
        }
        assertIs<Outcome.Success<*>>(r.start(f.session, f.exactRequest))
        assertIs<Outcome.Success<*>>(r.cancel(f.session))
        assertEquals(0, gate.active())
    }

    @Test fun strictEvidenceRevokedDuringDurableWritePreventsExternalEffect() {
        val f = StrictFixture()
        val g = AiAdmission()
        g.install(Outcome.success(gate.snapshot())) { next ->
            if (next.pending.isNotEmpty()) f.environment = null
            Outcome.success(Unit)
        }
        val proof = f.prepare(g)
        val r = f.runner(proof, g)
        assertIs<Outcome.Failure>(r.start(f.session, f.exactRequest))
        assertEquals(null, host.spec(f.session))
        assertEquals(1, g.active())
        assertEquals(1, g.snapshot().pending.size)
        assertIs<Outcome.Failure>(r.reconcile(f.session))
        assertEquals(1, g.active())
    }

    @Test fun strictRunnerDoesNotTreatExpiredEvidenceAsLegacyOrReleasePending() {
        val f = StrictFixture()
        val proof = f.prepare()
        val r = f.runner(proof)
        assertIs<Outcome.Success<*>>(r.start(f.session, f.exactRequest))
        val before = gate.snapshot()
        clock.advance(1.minutes)
        assertIs<Outcome.Failure>(r.inspect(f.session))
        assertIs<Outcome.Failure>(r.cancel(f.session))
        assertIs<Outcome.Failure>(r.reconcile(f.session))
        assertEquals(before, gate.snapshot())
        f.environment = f.environment!!.copy(observedAt = clock.now(), expiresAt = clock.now() + 1.minutes)
        f.mount = f.mount!!.copy(observedAt = clock.now(), expiresAt = clock.now() + 1.minutes)
        assertIs<Outcome.Success<*>>(r.cancel(f.session))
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

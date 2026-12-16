package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.git.Worktree
import com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision
import com.dpsmpx.dpai.execution.target.EnvironmentKind
import com.dpsmpx.dpai.execution.target.EnvironmentObservation
import kotlin.time.Duration.Companion.minutes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class TaskLaunchAdmissionTest {
    private fun route(model: String?) = RouteDecision(model, null, null, false, "test")
    private fun configured(executor: Executor = Executor.CLAUDE): AiAdmission = AiAdmission().also {
        assertIs<Outcome.Success<*>>(it.configure("unconfigured", AiModePolicy(AiMode.SINGLE,
            listOf(AiModelRef.native(executor, "opus"))), true))
    }

    @Test fun exactModelAllowedButAliasesAndUnspecifiedModelAreNot() {
        val gate = configured()
        assertIs<Outcome.Success<*>>(TaskLaunchAdmission.check(gate, Executor.CLAUDE, route("opus")))
        for (model in listOf("sonnet", "opus-latest", null)) {
            val result = TaskLaunchAdmission.check(gate, Executor.CLAUDE, route(model))
            assertEquals(DiagCode.OPERATION_NOT_ALLOWED, result.errors.single().code)
        }
        assertEquals(0, gate.active())
    }

    @Test fun activeReservationBlocksWithoutTakingAnother() {
        val gate = configured()
        assertIs<Outcome.Success<*>>(gate.acquire("existing", AiModelRef.native(Executor.CLAUDE, "opus")))
        assertEquals(DiagCode.RUNNER_TURN_ACTIVE,
            TaskLaunchAdmission.check(gate, Executor.CLAUDE, route("opus")).errors.single().code)
        assertEquals(1, gate.active())
    }

    @Test fun exactConfiguredNativeExecutorAdmitsAndSuppliesTheUnpinnedModel() {
        for (executor in Executor.entries) {
            val gate = configured(executor)
            val bound = TaskLaunchAdmission.resolve(gate, executor, route(null))
            assertEquals("opus", bound.model)
            assertIs<Outcome.Success<*>>(TaskLaunchAdmission.check(gate, executor, bound))
            val explicit = TaskLaunchAdmission.resolve(gate, executor, route("other"))
            assertEquals("other", explicit.model)
            assertIs<Outcome.Failure>(TaskLaunchAdmission.check(gate, executor, explicit))
        }
    }

    @Test fun invalidModelDoesNotThrow() {
        assertEquals(DiagCode.VALUE_INVALID, TaskLaunchAdmission.check(configured(), Executor.CLAUDE, route("bad model")).errors.single().code)
    }

    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(18))
    private val target = ids.next(IdKinds.TARGET)
    private val session = ids.next(IdKinds.SESSION)
    private val required = EnvironmentRequirements.Required("project-1", setOf(EnvironmentKind.VM), setOf("proxy-only"))
    private val observation = EnvironmentObservation(target, "guest", "generation-1", "ssh-1", "rules-1",
        EnvironmentKind.VM, setOf("proxy-only"), true, clock.now(), clock.now() + 1.minutes)

    private val repository = Repository(ids.next(IdKinds.REPOSITORY), target, "/repo")
    private val tree = Worktree(ids.next(IdKinds.WORKTREE), repository.id, "/work", "task/1")
    private fun workspace() = WorkspaceObservation(target, observation.instance, observation.generation,
        observation.bindingRevision, observation.rulesRevision, repository.id, tree.id, tree.path, tree.branch,
        "mount-1", true, clock.now(), clock.now() + 1.minutes)

    private fun prepare(gate: AiAdmission, route: RouteDecision, source: CliEnvironmentAdmission): Outcome<TaskLaunchAdmission.Prepared> {
        val selection = CliRouteCandidates.select(listOf(target), source)
        val candidate = selection.accepted.singleOrNull() ?: return checkNotNull(selection.firstFailure)
        return when (val bound = candidate.bindWorkspace(repository, false, tree, null)) {
            is Outcome.Failure -> bound
            is Outcome.Success -> TaskLaunchAdmission.prepareSelected(gate, session, Executor.CLAUDE, route, candidate, bound.value)
        }
    }

    @Test fun legacyDoesNotConsultObservationAndKeepsExistingReservation() {
        val gate = configured()
        val source = CliEnvironmentAdmission(observation = { error("legacy must not consult source") })
        val prepared = assertIs<Outcome.Success<TaskLaunchAdmission.Prepared>>(
            prepare(gate, route("opus"), source)).value
        assertEquals(1, gate.active())
        assertIs<Outcome.Success<*>>(prepared.recheck())
        gate.abandonPreparation(session.value)
        assertEquals(0, gate.active())
    }

    @Test fun strictRouteRequiresTrustedFreshEvidenceWithMatchingTargetAndCapabilities() {
        val gate = configured()
        val other = ids.next(IdKinds.TARGET)
        for (invalid in listOf(null, observation.copy(trustedHost = false), observation.copy(target = other),
            observation.copy(kind = EnvironmentKind.CONTAINER), observation.copy(confirmedCapabilities = emptySet()),
            observation.copy(expiresAt = clock.now()), observation.copy(observedAt = clock.now() + 1.minutes))) {
            val source = CliEnvironmentAdmission({ required }, { invalid }, clock::now, { workspace() })
            val result = prepare(gate, route("opus"), source)
            assertEquals(DiagCode.OPERATION_NOT_ALLOWED, result.errors.single().code)
            assertEquals(0, gate.active())
        }
        val unavailable = CliEnvironmentAdmission({ EnvironmentRequirements.Unavailable }, { observation }, clock::now, { workspace() })
        assertIs<Outcome.Failure>(prepare(gate, route("opus"), unavailable))
        assertEquals(0, gate.active())
    }

    @Test fun preparedRouteRejectsChangedGenerationPolicyAndExpiredEvidence() {
        val gate = configured()
        var facts = observation
        var policy: EnvironmentRequirements = required
        val source = CliEnvironmentAdmission({ policy }, { facts }, clock::now, { workspace() })
        val prepared = assertIs<Outcome.Success<TaskLaunchAdmission.Prepared>>(
            prepare(gate, route("opus"), source)).value
        assertIs<Outcome.Success<*>>(prepared.recheck())
        facts = observation.copy(generation = "generation-2")
        assertEquals(DiagCode.STATE_CONFLICT, prepared.recheck().errors.single().code)
        facts = observation.copy(rulesRevision = "rules-2")
        assertIs<Outcome.Failure>(prepared.recheck())
        facts = observation
        policy = required.copy(revision = "project-2")
        assertIs<Outcome.Failure>(prepared.recheck())
        policy = required
        clock.advance(1.minutes)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, prepared.recheck().errors.single().code)
        gate.abandonPreparation(session.value)
        assertEquals(0, gate.active())
    }

    @Test fun strictEvidenceDoesNotOverrideDeniedModelOrExistingReservation() {
        val gate = configured()
        val source = CliEnvironmentAdmission({ required }, { observation }, clock::now, { workspace() })
        val denied = prepare(gate, route("other"), source)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, denied.errors.single().code)
        assertEquals(0, gate.active())
        assertIs<Outcome.Success<*>>(gate.acquire("existing", AiModelRef.native(Executor.CLAUDE, "opus")))
        val before = gate.snapshot()
        assertEquals(listOf("existing"), before.pending.map { it.owner })
        val busy = prepare(gate, route("opus"), source)
        assertEquals(DiagCode.RUNNER_TURN_ACTIVE, busy.errors.single().code)
        assertEquals(1, gate.active())
        assertEquals(before.pending, gate.snapshot().pending)
    }

    @Test fun recheckRejectsLostCapabilityAndUntrustedObservation() {
        val gate = configured()
        var facts = observation
        val source = CliEnvironmentAdmission({ required }, { facts }, clock::now, { workspace() })
        val prepared = assertIs<Outcome.Success<TaskLaunchAdmission.Prepared>>(
            prepare(gate, route("opus"), source)).value
        facts = observation.copy(confirmedCapabilities = emptySet())
        assertIs<Outcome.Failure>(prepared.recheck())
        facts = observation.copy(trustedHost = false)
        assertIs<Outcome.Failure>(prepared.recheck())
        gate.abandonPreparation(session.value)
        assertEquals(0, gate.active())
    }

    @Test fun fingerprintIsCanonicalAndBindsEveryEnvironmentIdentityField() {
        val policy = required.copy(kinds = linkedSetOf(EnvironmentKind.VM, EnvironmentKind.CONTAINER),
            capabilities = linkedSetOf("proxy-only", "network"))
        val facts = observation.copy(confirmedCapabilities = policy.capabilities)
        val proof = EnvironmentAdmission.evaluate(policy, target, facts, clock.now()).valueOrNull()!!
        val reordered = policy.copy(kinds = linkedSetOf(EnvironmentKind.CONTAINER, EnvironmentKind.VM),
            capabilities = linkedSetOf("network", "proxy-only"))
        assertEquals(proof.fingerprint(), proof.copy(requirements = reordered).fingerprint())
        val variants = listOf(proof.copy(target = ids.next(IdKinds.TARGET)),
            proof.copy(instance = "other"), proof.copy(generation = "other"), proof.copy(bindingRevision = "other"),
            proof.copy(rulesRevision = "other"), proof.copy(kind = EnvironmentKind.CONTAINER),
            proof.copy(requirements = policy.copy(revision = "other")),
            proof.copy(requirements = policy.copy(capabilities = setOf("proxy-only"))))
        assertEquals(variants.size, variants.map { it.fingerprint() }.distinct().size)
        for (variant in variants) kotlin.test.assertNotEquals(proof.fingerprint(), variant.fingerprint())
    }

    @Test fun switchingBetweenTwoAllowedEnvironmentKindsRequiresNewAdmission() {
        val gate = configured()
        var facts = observation
        val policy = required.copy(kinds = setOf(EnvironmentKind.VM, EnvironmentKind.CONTAINER))
        val source = CliEnvironmentAdmission({ policy }, { facts }, clock::now, { workspace() })
        val prepared = assertIs<Outcome.Success<TaskLaunchAdmission.Prepared>>(
            prepare(gate, route("opus"), source)).value
        facts = observation.copy(kind = EnvironmentKind.CONTAINER)
        assertEquals(DiagCode.STATE_CONFLICT, prepared.recheck().errors.single().code)
        gate.abandonPreparation(session.value)
        assertEquals(0, gate.active())
    }

    @Test fun changedObservationDuringReservationAbandonsOnlyPreparation() {
        val gate = configured()
        var reads = 0
        val source = CliEnvironmentAdmission({ required }, {
            if (++reads <= 2) observation else observation.copy(bindingRevision = "ssh-2")
        }, clock::now, { workspace() })
        val result = prepare(gate, route("opus"), source)
        assertEquals(DiagCode.STATE_CONFLICT, result.errors.single().code)
        assertEquals(0, gate.active())
        assertEquals(emptyList(), gate.snapshot().pending)
    }
}

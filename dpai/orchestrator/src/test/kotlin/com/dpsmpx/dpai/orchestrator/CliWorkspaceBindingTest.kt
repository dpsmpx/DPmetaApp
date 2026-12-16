package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.target.EnvironmentKind
import com.dpsmpx.dpai.execution.target.EnvironmentObservation
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.git.Worktree
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class CliWorkspaceBindingTest {
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(522))
    private val target = ids.next(IdKinds.TARGET)
    private val repository = Repository(ids.next(IdKinds.REPOSITORY), target, "/repo")
    private val tree = Worktree(ids.next(IdKinds.WORKTREE), repository.id, "/work/task", "task/1")
    private val session = ids.next(IdKinds.SESSION)
    private val required = EnvironmentRequirements.Required("project-1", setOf(EnvironmentKind.VM), setOf("proxy-only"))
    private val observed = EnvironmentObservation(target, "guest", "generation-1", "ssh-1", "rules-1",
        EnvironmentKind.VM, setOf("proxy-only"), true, clock.now(), clock.now() + 1.minutes)
    private val workspace = WorkspaceObservation(target, "guest", "generation-1", "ssh-1", "rules-1",
        repository.id, tree.id, tree.path, tree.branch, "mount-1", true, clock.now(), clock.now() + 1.minutes)
    private fun candidate(read: () -> WorkspaceObservation?) =
        CliRouteCandidates.select(listOf(target),
            CliEnvironmentAdmission({ required }, { observed }, clock::now, { read() })).accepted.single()

    @Test fun legacyDoesNotConsultWorkspaceObservation() {
        val selected = CliRouteCandidates.select(listOf(target),
            CliEnvironmentAdmission(workspace = { error("legacy workspace read") })).accepted.single()
        assertNull(assertIs<Outcome.Success<CliWorkspaceBinding?>>(selected.bindWorkspace(null, true, null, null)).value)
    }

    @Test fun noEvidenceCannotBeTreatedAsLegacy() {
        assertIs<Outcome.Failure>(candidate { null }.bindWorkspace(repository, false, tree, null))
    }

    @Test fun remoteMissingRemovedAndForeignTreesAreDeniedWithoutObservation() {
        val selected = candidate { error("invalid route workspace read") }
        val other = repository.copy(target = ids.next(IdKinds.TARGET))
        val unrelated = repository.copy(id = ids.next(IdKinds.REPOSITORY))
        for (result in listOf(
            selected.bindWorkspace(repository, true, tree, null),
            selected.bindWorkspace(null, false, tree, null),
            selected.bindWorkspace(repository, false, null, null),
            selected.bindWorkspace(other, false, tree, null),
            selected.bindWorkspace(unrelated, false, tree, null),
            selected.bindWorkspace(repository, false, tree.copy(removed = true), null),
            selected.bindWorkspace(repository, false, tree.copy(owner = session), null),
        )) assertEquals(DiagCode.OPERATION_NOT_ALLOWED, result.errors.single().code)
    }

    @Test fun trustedObservationMustMatchAllEnvironmentAndTreeIdentifiers() {
        for (facts in listOf(workspace.copy(trustedHost = false), workspace.copy(target = ids.next(IdKinds.TARGET)),
            workspace.copy(instance = "other"), workspace.copy(generation = "other"), workspace.copy(bindingRevision = "other"),
            workspace.copy(rulesRevision = "other"), workspace.copy(repository = ids.next(IdKinds.REPOSITORY)),
            workspace.copy(tree = ids.next(IdKinds.WORKTREE)), workspace.copy(path = "/other"),
            workspace.copy(branch = "task/2"), workspace.copy(mountRevision = ""),
            workspace.copy(expiresAt = clock.now()), workspace.copy(observedAt = clock.now() + 1.minutes))) {
            assertIs<Outcome.Failure>(candidate { facts }.bindWorkspace(repository, false, tree, null))
        }
    }

    @Test fun boundTreeMayBeClaimedByExpectedSessionButNotReplaced() {
        val binding = assertIs<Outcome.Success<CliWorkspaceBinding?>>(candidate { workspace }
            .bindWorkspace(repository, false, tree, null)).value!!
        assertIs<Outcome.Success<*>>(binding.recheck(tree.copy(owner = session), session, tree.path))
        assertIs<Outcome.Success<*>>(binding.recheck(tree, null, tree.path))
        for (current in listOf(null, tree, tree.copy(owner = ids.next(IdKinds.SESSION)),
            tree.copy(id = ids.next(IdKinds.WORKTREE), owner = session), tree.copy(removed = true, owner = session),
            tree.copy(branch = "other", owner = session), tree.copy(path = "/other", owner = session))) {
            assertEquals(DiagCode.STATE_CONFLICT, binding.recheck(current, session, tree.path).errors.single().code)
        }
        assertIs<Outcome.Failure>(binding.recheck(tree.copy(owner = session), session, "/other"))
    }

    @Test fun refreshingEvidenceIsAllowedButMountReplacementIsNot() {
        var facts = workspace
        val binding = assertIs<Outcome.Success<CliWorkspaceBinding?>>(candidate { facts }
            .bindWorkspace(repository, false, tree, null)).value!!
        clock.advance(1.minutes)
        facts = workspace.copy(observedAt = clock.now(), expiresAt = clock.now() + 1.minutes)
        assertIs<Outcome.Success<*>>(binding.recheck(tree, null, tree.path))
        facts = facts.copy(mountRevision = "mount-2")
        assertEquals(DiagCode.STATE_CONFLICT, binding.recheck(tree, null, tree.path).errors.single().code)
    }

    @Test fun fingerprintSurvivesFreshObservationAndExpectedOwnershipChange() {
        val selected = candidate { workspace }
        val original = assertIs<Outcome.Success<CliWorkspaceBinding?>>(selected
            .bindWorkspace(repository, false, tree, null)).value!!.fingerprint
        val renewed = workspace.copy(expiresAt = clock.now() + 2.minutes)
        val owned = assertIs<Outcome.Success<CliWorkspaceBinding?>>(candidate { renewed }
            .bindWorkspace(repository, false, tree.copy(owner = session), session)).value!!
        assertTrue(original.matches(Regex("[0-9a-f]{64}")))
        assertEquals(original, owned.fingerprint)
    }

    @Test fun fingerprintSeparatesEveryWorkspaceIdentityComponent() {
        val proof = assertIs<Outcome.Success<EnvironmentProof?>>(EnvironmentAdmission
            .evaluate(required, target, observed, clock.now())).value!!
        fun fingerprint(t: Worktree, o: WorkspaceObservation, p: EnvironmentProof = proof): String =
            assertIs<Outcome.Success<CliWorkspaceBinding?>>(CliWorkspaceBinding.bind(p, t, o, { o }, clock::now))
                .value!!.fingerprint
        val baseline = fingerprint(tree, workspace)
        val otherRepository = ids.next(IdKinds.REPOSITORY)
        val otherTree = ids.next(IdKinds.WORKTREE)
        val alternatives = listOf(
            fingerprint(tree.copy(repository = otherRepository), workspace.copy(repository = otherRepository)),
            fingerprint(tree.copy(id = otherTree), workspace.copy(tree = otherTree)),
            fingerprint(tree.copy(path = "/work/other"), workspace.copy(path = "/work/other")),
            fingerprint(tree.copy(branch = "task/2"), workspace.copy(branch = "task/2")),
            fingerprint(tree, workspace.copy(mountRevision = "mount-2")),
            fingerprint(tree, workspace.copy(generation = "generation-2"), proof.copy(generation = "generation-2")),
            fingerprint(tree, workspace, proof.copy(requirements = required.copy(revision = "project-2"))),
        )
        for (alternate in alternatives) assertNotEquals(baseline, alternate)
        assertEquals(alternatives.size, alternatives.toSet().size)
        assertNotEquals(proof.fingerprint(), baseline)
    }

    @Test fun finalLegacyCheckNeverReadsTreeButRejectsPolicyUpgrade() {
        var policy: EnvironmentRequirements = EnvironmentRequirements.Legacy
        val source = CliEnvironmentAdmission({ policy }, { observed }, clock::now)
        val route = CliRouteCandidates.select(listOf(target), source).accepted.single()
        assertIs<Outcome.Success<Unit>>(route.recheckBeforeDriver(null, { error("legacy tree read") }, null, null))
        policy = required
        assertEquals(DiagCode.STATE_CONFLICT,
            route.recheckBeforeDriver(null, { error("legacy tree read") }, null, null).errors.single().code)
    }

    @Test fun finalCheckRequiresTreeEvidenceForTheExactSelectedEnvironment() {
        val route = candidate { workspace }
        val foreign = workspace.copy(generation = "generation-2")
        val alternate = CliEnvironmentAdmission({ required }, { observed.copy(generation = foreign.generation) },
            clock::now, { foreign })
        val otherRoute = CliRouteCandidates.select(listOf(target), alternate).accepted.single()
        val otherBinding = otherRoute.bindWorkspace(repository, false, tree, null).valueOrNull()!!
        for (binding in listOf(null, otherBinding)) {
            val result = route.recheckBeforeDriver(binding, { error("unbound tree read") }, null, tree.path)
            assertEquals(DiagCode.STATE_CONFLICT, result.errors.single().code)
        }
    }

    @Test fun finalCheckSharesOwnershipRulesForWorkAndReview() {
        val route = candidate { workspace }
        val binding = route.bindWorkspace(repository, false, tree, null).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(route.recheckBeforeDriver(binding, { tree }, null, tree.path))
        assertIs<Outcome.Success<Unit>>(route.recheckBeforeDriver(binding, { tree.copy(owner = session) }, session, tree.path))
        assertIs<Outcome.Failure>(route.recheckBeforeDriver(binding, { tree.copy(owner = session) }, null, tree.path))
        assertIs<Outcome.Failure>(route.recheckBeforeDriver(binding, { tree }, session, tree.path))
        assertIs<Outcome.Failure>(route.recheckBeforeDriver(binding, { tree }, null, "/other"))
    }

    @Test fun finalCheckRejectsReplacedMountAndEnvironmentRevokedDuringWorkspaceRead() {
        var facts = workspace
        var live = observed
        var revokeOnRead = false
        val source = CliEnvironmentAdmission({ required }, { live }, clock::now, {
            if (revokeOnRead) live = observed.copy(trustedHost = false)
            facts
        })
        val route = CliRouteCandidates.select(listOf(target), source).accepted.single()
        val binding = route.bindWorkspace(repository, false, tree, null).valueOrNull()!!
        facts = workspace.copy(mountRevision = "mount-2")
        assertEquals(DiagCode.STATE_CONFLICT,
            route.recheckBeforeDriver(binding, { tree }, null, tree.path).errors.single().code)
        facts = workspace
        revokeOnRead = true
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED,
            route.recheckBeforeDriver(binding, { tree }, null, tree.path).errors.single().code)
    }

    @Test fun expiredOrRevokedWorkspaceEvidenceStopsBeforeLaunch() {
        var facts: WorkspaceObservation? = workspace
        val binding = assertIs<Outcome.Success<CliWorkspaceBinding?>>(candidate { facts }
            .bindWorkspace(repository, false, tree, null)).value!!
        facts = null
        assertIs<Outcome.Failure>(binding.recheck(tree, null, tree.path))
        facts = workspace.copy(trustedHost = false)
        assertIs<Outcome.Failure>(binding.recheck(tree, null, tree.path))
        facts = workspace
        clock.advance(1.minutes)
        assertIs<Outcome.Failure>(binding.recheck(tree, null, tree.path))
    }
}

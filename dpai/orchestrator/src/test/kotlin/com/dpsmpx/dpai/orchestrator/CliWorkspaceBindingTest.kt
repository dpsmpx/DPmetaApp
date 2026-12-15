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
import kotlin.test.assertNull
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

    @Test fun combinedFingerprintBindsSessionOwnerTreeAndMountButNotObservationTime() {
        val selected = candidate { workspace }
        val original = selected.bindWorkspace(repository, false, tree, null).valueOrNull()!!
        val otherSession = ids.next(IdKinds.SESSION)
        val first = original.launchFingerprint(session, session)
        kotlin.test.assertNotEquals(first, original.launchFingerprint(otherSession, otherSession))
        kotlin.test.assertNotEquals(first, original.launchFingerprint(session, null))
        val moved = candidate { workspace.copy(mountRevision = "mount-2") }
            .bindWorkspace(repository, false, tree, null).valueOrNull()!!
        kotlin.test.assertNotEquals(first, moved.launchFingerprint(session, session))
        val otherTree = tree.copy(id = ids.next(IdKinds.WORKTREE))
        val rebound = candidate { workspace.copy(tree = otherTree.id) }
            .bindWorkspace(repository, false, otherTree, null).valueOrNull()!!
        kotlin.test.assertNotEquals(first, rebound.launchFingerprint(session, session))
        clock.advance(1.minutes)
        val fresh = workspace.copy(observedAt = clock.now(), expiresAt = clock.now() + 1.minutes)
        val newProof = CliRouteCandidates.select(listOf(target),
            CliEnvironmentAdmission({ required }, { observed.copy(observedAt = clock.now(), expiresAt = clock.now() + 1.minutes) },
                clock::now, { fresh })).accepted.single()
        assertEquals(first, newProof.bindWorkspace(repository, false, tree, null).valueOrNull()!!.launchFingerprint(session, session))
    }

    @Test fun launchEvidenceRejectsOtherSessionCandidateTargetAndUnclaimedTree() {
        val selected = candidate { workspace }
        val bound = selected.bindWorkspace(repository, false, tree, null).valueOrNull()!!
        var current = tree
        val evidence = CliLaunchEvidence(selected, bound, session, session) { current }
        assertIs<Outcome.Failure>(evidence.fingerprintFor(candidate { workspace }, session))
        assertIs<Outcome.Failure>(evidence.fingerprintFor(selected, ids.next(IdKinds.SESSION)))
        assertIs<Outcome.Failure>(evidence.verify(target, session, tree.path, true))
        current = tree.copy(owner = session)
        val fingerprint = evidence.fingerprintFor(selected, session).valueOrNull()
        assertEquals(fingerprint, evidence.verify(target, session, tree.path, true).valueOrNull())
        assertIs<Outcome.Failure>(evidence.verify(ids.next(IdKinds.TARGET), session))
        assertIs<Outcome.Failure>(evidence.verify(target, session, null, true))
        assertIs<Outcome.Failure>(evidence.verify(target, session, "/other", true))
        current = current.copy(removed = true)
        assertIs<Outcome.Failure>(evidence.verify(target, session))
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

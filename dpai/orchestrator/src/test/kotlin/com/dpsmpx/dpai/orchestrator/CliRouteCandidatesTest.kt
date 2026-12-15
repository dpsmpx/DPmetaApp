package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.target.EnvironmentKind
import com.dpsmpx.dpai.execution.target.EnvironmentObservation
import com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

class CliRouteCandidatesTest {
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(518))
    private val first = ids.next(IdKinds.TARGET)
    private val second = ids.next(IdKinds.TARGET)
    private val third = ids.next(IdKinds.TARGET)
    private val session = ids.next(IdKinds.SESSION)
    private val required = EnvironmentRequirements.Required("project-1", setOf(EnvironmentKind.VM), setOf("proxy-only"))
    private val route = RouteDecision("opus", null, null, false, "test")
    private val observation = EnvironmentObservation(first, "guest", "generation-1", "ssh-1", "rules-1",
        EnvironmentKind.VM, setOf("proxy-only"), true, clock.now(), clock.now() + 1.minutes)

    private fun gate() = AiAdmission().also {
        assertIs<Outcome.Success<*>>(it.configure("unconfigured", AiModePolicy(AiMode.SINGLE,
            listOf(AiModelRef.native(Executor.CLAUDE, "opus"))), true))
    }

    @Test fun legacyPreservesOrderAndDoesNotReadObservation() {
        val source = CliEnvironmentAdmission(observation = { error("legacy observation") })
        val selection = CliRouteCandidates.select(listOf(second, first, third, first), source)
        assertEquals(listOf(second, first, third), selection.accepted.map { it.target })
        assertNull(selection.firstFailure)
        val admission = gate()
        val prepared = assertIs<Outcome.Success<TaskLaunchAdmission.Prepared>>(
            TaskLaunchAdmission.prepareSelected(admission, session, Executor.CLAUDE, route, selection.accepted.first())).value
        assertEquals(1, admission.active())
        assertEquals(emptyList(), admission.snapshot().pending)
        assertEquals(DiagCode.STATE_CONFLICT,
            admission.acquireNativeTurn(session.value, AiModelRef.native(Executor.CLAUDE, "opus"), first, 1, "/work").errors.single().code)
        assertEquals(1, admission.active())
        assertIs<Outcome.Success<*>>(prepared.recheck())
        admission.abandonPreparation(session.value)
        assertEquals(0, admission.active())
    }

    @Test fun rejectedTargetsNeverEnterCandidateOrder() {
        val reads = mutableListOf<com.dpsmpx.dpai.core.ids.ExecutionTargetId>()
        val source = CliEnvironmentAdmission({ required }, {
            reads += it
            when (it) {
                first -> observation.copy(trustedHost = false)
                second -> observation.copy(target = second)
                else -> observation.copy(target = third)
            }
        }, clock::now)
        val selection = CliRouteCandidates.select(listOf(first, third, second, first), source)
        assertEquals(listOf(first, third, second), reads)
        assertEquals(listOf(third, second), selection.accepted.map { it.target })
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, selection.firstFailure?.errors?.single()?.code)
    }

    @Test fun pinnedOrPollTargetCannotBeReplacedByAnotherTarget() {
        val source = CliEnvironmentAdmission({ required }, {
            if (it == second) observation.copy(target = second) else null
        }, clock::now)
        val selection = CliRouteCandidates.select(listOf(first), source)
        assertEquals(emptyList(), selection.accepted)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, selection.firstFailure?.errors?.single()?.code)
    }

    @Test fun unavailablePolicyRejectsEveryCandidateAndEmptyInputDoesNotConsultSource() {
        val source = CliEnvironmentAdmission({ EnvironmentRequirements.Unavailable }, { observation }, clock::now)
        val selection = CliRouteCandidates.select(listOf(first, second), source)
        assertEquals(emptyList(), selection.accepted)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, selection.firstFailure?.errors?.single()?.code)
        val empty = CliRouteCandidates.select(emptyList(), CliEnvironmentAdmission({ error("no requirements read") }))
        assertEquals(emptyList(), empty.accepted)
        assertNull(empty.firstFailure)
    }

    @Test fun changeBetweenSelectionAndReservationDoesNotTakePermit() {
        val admission = gate()
        var facts = observation
        val source = CliEnvironmentAdmission({ required }, { facts }, clock::now)
        val selected = CliRouteCandidates.select(listOf(first), source).accepted.single()
        facts = observation.copy(generation = "generation-2")
        val result = TaskLaunchAdmission.prepareSelected(admission, session, Executor.CLAUDE, route, selected)
        assertEquals(DiagCode.STATE_CONFLICT, result.errors.single().code)
        assertEquals(0, admission.active())
        assertEquals(emptyList(), admission.snapshot().pending)
    }

    @Test fun policyChangeFromLegacyToRequiredRequiresNewSelection() {
        var policy: EnvironmentRequirements = EnvironmentRequirements.Legacy
        val source = CliEnvironmentAdmission({ policy }, { observation }, clock::now)
        val selected = CliRouteCandidates.select(listOf(first), source).accepted.single()
        policy = required
        val admission = gate()
        assertEquals(DiagCode.STATE_CONFLICT,
            TaskLaunchAdmission.prepareSelected(admission, session, Executor.CLAUDE, route, selected).errors.single().code)
        assertEquals(0, admission.active())
    }

    @Test fun changeDuringReservationReleasesOnlyTheNewPreparation() {
        val admission = gate()
        var reads = 0
        val source = CliEnvironmentAdmission({ required }, {
            if (++reads <= 2) observation else observation.copy(bindingRevision = "ssh-2")
        }, clock::now)
        val selected = CliRouteCandidates.select(listOf(first), source).accepted.single()
        val result = TaskLaunchAdmission.prepareSelected(admission, session, Executor.CLAUDE, route, selected)
        assertEquals(DiagCode.STATE_CONFLICT, result.errors.single().code)
        assertEquals(3, reads)
        assertEquals(0, admission.active())
        assertEquals(emptyList(), admission.snapshot().pending)
    }

    @Test fun selectedProofIsStillCheckedBeforeExternalLaunch() {
        val admission = gate()
        val source = CliEnvironmentAdmission({ required }, { observation }, clock::now)
        val selected = CliRouteCandidates.select(listOf(first), source).accepted.single()
        val prepared = assertIs<Outcome.Success<TaskLaunchAdmission.Prepared>>(
            TaskLaunchAdmission.prepareSelected(admission, session, Executor.CLAUDE, route, selected)).value
        clock.advance(1.minutes)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, prepared.recheck().errors.single().code)
        admission.abandonPreparation(session.value)
        assertEquals(0, admission.active())
    }
}

package com.dpsmpx.dpai.verification

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.process.Completed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class VerificationPipelineTest {
    private val clock = ManualClock()
    private val project = IdGenerator(clock, RandomSource.seeded(73)).next(IdKinds.PROJECT)
    private val calls = mutableListOf<String>()
    private val verifier = Verifier(StepRunner { argv, _, _ ->
        val name = argv.single()
        calls += name
        when (name) {
            "timeout" -> Outcome.failure(DiagCode.PROCESS_TIMEOUT, "timeout")
            "fails" -> Outcome.success(Completed(1, emptyList(), listOf("assertion failed")))
            else -> Outcome.success(Completed(0, listOf("ok"), emptyList()))
        }
    }, clock)

    @Test
    fun ordersStagesKeepsEvidenceAndRequiresARealMandatoryCheck() {
        val optional = VerifyStep("device", listOf("fails"), required = false, stage = VerifyStage.SPECIALIZED)
        val mechanics = VerifyStep("format", listOf("format"), stage = VerifyStage.MECHANICAL)
        val tools = VerifyStep("tests", listOf("tests"))
        fun run(vararg steps: VerifyStep) =
            verifier.verify(VerificationProfile(project, mapOf(VerifyLevel.NORMAL to steps.toList())), VerifyLevel.NORMAL, ".", "head")

        val report = run(optional, tools, mechanics)
        assertEquals(listOf("format", "tests", "fails"), calls)
        assertEquals(Verdict.PASSED, report.verdict)
        assertEquals(VerifyStage.entries, report.steps.map { it.stage })
        assertEquals(StepResult.FAILED, report.steps.last().result)
        assertNotNull(report.steps.last().outputHash)
        assertEquals(Verdict.INCOMPLETE, run(optional).verdict)
        assertEquals(Verdict.INCOMPLETE, run(mechanics.copy(command = listOf("timeout"))).verdict)
        assertEquals(Verdict.FAILED, run(mechanics.copy(command = listOf("timeout")), optional.copy(required = true)).verdict)
    }

    @Test
    fun failureIdentitySurvivesNewCommitAndTimestamp() {
        val step = VerifyStep("тест", listOf("fails"))
        val profile = VerificationProfile(project, mapOf(VerifyLevel.NORMAL to listOf(step)))
        val first = verifier.verify(profile, VerifyLevel.NORMAL, "/a", "base")
        clock.advance(10.seconds)
        val second = verifier.verify(profile, VerifyLevel.NORMAL, "/b", "changed")
        assertNotEquals(first.hash, second.hash)
        assertEquals(first.failureFingerprint("/a"), second.failureFingerprint("/b"))
    }

    private val failingStep = VerifyStep("check", listOf("fails"))
    private fun profile(step: VerifyStep = failingStep, level: VerifyLevel = VerifyLevel.NORMAL) =
        VerificationProfile(project, mapOf(level to listOf(step)))

    private fun baseline(step: VerifyStep = failingStep, commit: String? = "base") =
        verifier.baseline(profile(step), VerifyLevel.NORMAL, ".", commit)

    private fun checked(step: VerifyStep, baseline: Baseline, level: VerifyLevel = VerifyLevel.NORMAL) =
        verifier.verify(profile(step, level), level, ".", "head", baseline)

    @Test
    fun identicalObservedFailureIsStillPreExisting() {
        val report = checked(failingStep, baseline())
        assertEquals(Verdict.PASSED, report.verdict)
        assertEquals(StepResult.PRE_EXISTING, report.steps.single().result)
        assertTrue(report.diagnostics.any { it.code == DiagCode.VERIFICATION_BASELINE_FAILURE })
    }

    @Test
    fun nameOnlyBaselineCannotExemptFailure() {
        assertEquals(Verdict.FAILED, checked(failingStep, Baseline("base", setOf("check"))).verdict)
    }

    @Test
    fun unknownBaselineCommitCannotExemptFailure() {
        for (commit in listOf(null, "", " ")) {
            assertEquals(Verdict.FAILED, checked(failingStep, baseline(commit = commit)).verdict)
        }
    }

    @Test
    fun sameNameDifferentCommandIsNewFailure() {
        val runner = Verifier(StepRunner { _, _, _ ->
            Outcome.success(Completed(1, emptyList(), listOf("same failure")))
        }, clock)
        val old = runner.baseline(profile(), VerifyLevel.NORMAL, ".", "base")
        val changed = failingStep.copy(command = listOf("another"))
        assertEquals(Verdict.FAILED, runner.verify(profile(changed), VerifyLevel.NORMAL, ".", "head", old).verdict)
    }

    @Test
    fun changedTimeoutIsNotExempt() {
        assertEquals(Verdict.FAILED, checked(failingStep.copy(timeout = 1.seconds), baseline()).verdict)
    }

    @Test
    fun changedStageIsNotExempt() {
        assertEquals(Verdict.FAILED, checked(failingStep.copy(stage = VerifyStage.SPECIALIZED), baseline()).verdict)
    }

    @Test
    fun optionalBaselineCannotExemptMandatoryCheck() {
        assertEquals(Verdict.FAILED, checked(failingStep, baseline(failingStep.copy(required = false))).verdict)
    }

    @Test
    fun differentLevelCannotReuseBaseline() {
        assertEquals(Verdict.FAILED, checked(failingStep, baseline(), VerifyLevel.FULL).verdict)
    }

    @Test
    fun differentProjectCannotReuseBaseline() {
        val other = IdGenerator(clock, RandomSource.seeded(74)).next(IdKinds.PROJECT)
        val foreign = VerificationProfile(other, mapOf(VerifyLevel.NORMAL to listOf(failingStep)))
        val report = verifier.verify(foreign, VerifyLevel.NORMAL, ".", "head", baseline())
        assertEquals(Verdict.FAILED, report.verdict)
    }

    @Test
    fun changedExitCodeOrOutputIsNewFailure() {
        var exit = 1
        var output = "first failure"
        val runner = Verifier(StepRunner { _, _, _ ->
            Outcome.success(Completed(exit, emptyList(), listOf(output)))
        }, clock)
        val old = runner.baseline(profile(), VerifyLevel.NORMAL, ".", "base")
        exit = 2
        assertEquals(Verdict.FAILED, runner.verify(profile(), VerifyLevel.NORMAL, ".", "head", old).verdict)
        exit = 1
        output = "second failure"
        assertEquals(Verdict.FAILED, runner.verify(profile(), VerifyLevel.NORMAL, ".", "head", old).verdict)
    }

    @Test
    fun unavailableOrSuccessfulBaselineIsNotAnExemption() {
        for (command in listOf("timeout", "ok")) {
            val old = baseline(failingStep.copy(command = listOf(command)))
            assertTrue(old.evidence.isEmpty())
            assertEquals(Verdict.FAILED, checked(failingStep, old).verdict)
        }
    }

    @Test
    fun truncatedOutputCannotProveSameFailure() {
        var truncated = true
        val runner = Verifier(StepRunner { _, _, _ ->
            Outcome.success(Completed(1, emptyList(), listOf("failure"), truncated))
        }, clock)
        val incomplete = runner.baseline(profile(), VerifyLevel.NORMAL, ".", "base")
        assertTrue(incomplete.evidence.isEmpty())
        truncated = false
        assertEquals(Verdict.FAILED, runner.verify(profile(), VerifyLevel.NORMAL, ".", "head", incomplete).verdict)
        val complete = runner.baseline(profile(), VerifyLevel.NORMAL, ".", "base")
        truncated = true
        assertEquals(Verdict.FAILED, runner.verify(profile(), VerifyLevel.NORMAL, ".", "head", complete).verdict)
    }

    @Test
    fun movedOutputBetweenStreamsIsNewFailure() {
        var stderr = true
        val runner = Verifier(StepRunner { _, _, _ ->
            val lines = listOf("failure")
            Outcome.success(if (stderr) Completed(1, emptyList(), lines) else Completed(1, lines, emptyList()))
        }, clock)
        val old = runner.baseline(profile(), VerifyLevel.NORMAL, ".", "base")
        stderr = false
        assertEquals(Verdict.FAILED, runner.verify(profile(), VerifyLevel.NORMAL, ".", "head", old).verdict)
    }
}

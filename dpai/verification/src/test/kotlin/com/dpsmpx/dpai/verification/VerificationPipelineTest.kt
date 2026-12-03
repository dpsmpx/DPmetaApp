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
}

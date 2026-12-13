package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatToolCall
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentEvaluationTest {
    private val profile = ContextProfile(mode = ContextMode.SCOPED, roots = listOf("src"))
    private val scope = setOf("src/app")
    private val source = "src/app/Main.kt | class Main\nsrc/app/Main.kt | fun start"
    private val command = ChatToolCall("test", null, true, ChatToolState.FINISHED, exitCode = 0)
    private val tools = ChatTools(0, 1, listOf(command))
    private val work = ChatWork(ChatTokens(220), 400, tools)
    private val trial = AgentTrial("Build", "a", "success", work, true, 1)

    @Test fun acceptanceUsesOneBoundedReadAndRequiresEveryLiteral() {
        var count = 0
        val verified = AgentChecks.verify(source, scope, profile) { path, limit ->
            count++
            assertEquals("src/app/Main.kt", path)
            assertEquals(256L * 1024, limit)
            Outcome.success("class Main { fun start() }".toByteArray())
        }
        assertIs<Outcome.Success<Unit>>(verified)
        assertEquals(1, count)
        for (data in listOf("class Main".toByteArray(), byteArrayOf(0), ByteArray(262145)))
            assertIs<Outcome.Failure>(AgentChecks.verify(source, scope, profile) { _, _ -> Outcome.success(data) })
    }

    @Test fun invalidRulesRefuseBeforeAnyRead() {
        for (bad in listOf("src/app/../file|x", "src/app/.env|x", "src/application/File|x", "src/app/a|", "no", "src/app/a|x\n".repeat(9)))
            assertIs<Outcome.Failure>(AgentChecks.verify(bad, scope, profile) { _, _ -> error("read") })
        assertFalse(AgentChecks.valid("out/file|x", emptySet(), profile))
    }

    @Test fun qualityUsesRecordedOutcomesAndExactFragments() {
        val score = trial.evaluate(listOf("success", "passed"), true)
        assertEquals(5, score.passed)
        assertEquals(6, score.total)
        assertEquals(0, score.unknown)
        assertEquals(false, score.fragments["passed"])
        val broken = trial.copy(work = work.copy(tools = tools.copy(calls = listOf(command.copy(exitCode = 1)))))
        assertEquals(false, broken.evaluate(emptyList(), true).toolsClean)
        assertEquals(false, broken.evaluate(emptyList(), true).command)
        assertNull(trial.copy(work = work.copy(tools = tools.copy(partial = true))).evaluate(emptyList(), false).toolsClean)
        assertEquals(false, trial.copy(finished = false).evaluate(emptyList(), false).completed)
    }

    @Test fun comparesOnlyEqualPromptsWithCompleteMeasurements() {
        assertNull(trial.copy(prompt = "other").compareToBaseline(trial))
        assertEquals(AgentDelta(-150, 5), trial.copy(work = ChatWork(ChatTokens(225), 250)).compareToBaseline(trial))
        assertEquals(AgentDelta(null, null), trial.copy(work = ChatWork(ChatTokens(100, true), null)).compareToBaseline(trial))
        assertEquals(AgentDelta(null, null), trial.copy(work = null).compareToBaseline(trial))
    }

    @Test fun terminalEventsNeverMixThinkingOrAnotherSessionIntoAnswer() {
        val lines = listOf(ChatLine("Build", "", mine = true), ChatLine("secret", "", thinking = true),
            ChatLine("OK", ""), ChatLine("!", ""), ChatLine("", "", event = true, work = work),
            ChatLine("other", "", mine = true, here = false), ChatLine("", "", event = true, work = work))
        val result = cliTrials(lines, "CLI").single()
        assertEquals("OK!", result.answer)
        assertTrue(result.work == work)
        assertNull(result.finished)
    }
}

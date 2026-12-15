package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.chat.PollQuestion
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatToolCall
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.claude.TurnStatus
import com.dpsmpx.dpai.orchestrator.TaskPoll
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

    @Test fun missingCommandEvidenceIsCountedOnlyWhenRequired() {
        for (history in listOf(null, tools.copy(partial = true, calls = emptyList()),
            tools.copy(calls = emptyList()), tools.copy(calls = listOf(command.copy(exitCode = null))),
            tools.copy(calls = listOf(command.copy(state = ChatToolState.UNKNOWN))))) {
            val attempt = trial.copy(work = work.copy(tools = history))
            val optional = attempt.evaluate(emptyList(), false)
            assertNull(optional.commandEvidence)
            assertEquals(3, optional.total)
            val required = attempt.evaluate(emptyList(), true)
            assertEquals(CommandEvidence.UNKNOWN, required.commandEvidence)
            assertNull(required.command)
            assertEquals(4, required.total)
            assertEquals(optional.unknown + 1, required.unknown)
            val row = agentSeries(listOf(attempt), emptyList(), true).single()
            assertEquals(1, row.inconclusive)
            assertEquals(0, row.accepted)
            assertEquals(TrialMedian(null, 0), row.acceptedDurationMs)
        }
    }

    @Test fun commandEvidenceCountsTurnsAndSeparatesFailuresFromMissingCommands() {
        val read = command.copy(command = false)
        val stopped = command.copy(state = ChatToolState.STOPPED, exitCode = null)
        val failed = command.copy(exitCode = 3)
        val histories = listOf(
            ChatTools(1, 0, listOf(read)), ChatTools(2, 0, listOf(read)),
            ChatTools(0, 1, listOf(stopped)), ChatTools(0, 1, listOf(failed)),
            ChatTools(0, 2, listOf(failed, command)), ChatTools(0, 2, listOf(command, command)),
            ChatTools(0, 1, listOf(command), partial = true), ChatTools(0, 2, listOf(failed)),
        )
        val attempts = histories.map { trial.copy(work = work.copy(tools = it)) }
        val row = agentSeries(attempts, emptyList(), true).single()
        assertEquals(mapOf(CommandEvidence.SUCCESS to 3, CommandEvidence.FAILED to 2,
            CommandEvidence.ABSENT to 2, CommandEvidence.UNKNOWN to 1), row.commands)
        assertEquals(1, row.accepted)
        assertEquals(1, row.inconclusive)
        assertEquals(TrialMedian(220, 1), row.acceptedTokens)
        val mixed = attempts[4].evaluate(emptyList(), true)
        assertEquals(true, mixed.command)
        assertEquals(false, mixed.toolsClean)
        assertTrue(agentSeries(attempts, emptyList(), false).single().commands.isEmpty())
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

    @Test fun inferredGoalCannotSupplyAMissingQuestion() {
        val goal = ChatLine("исходная задача", "", mine = true, inferredGoal = true)
        val lines = listOf(goal, ChatLine("OK", ""), ChatLine("", "", event = true, work = work))
        assertTrue(cliTrials(lines, "CLI").isEmpty())
    }

    @Test fun cliSeriesCountsOnlyConfirmedCompletionsAndKeepsLegacyTurnsUnknown() {
        val lines = listOf(TurnStatus.COMPLETED, TurnStatus.INCOMPLETE, TurnStatus.FAILED, null).flatMap {
            listOf(ChatLine("Build", "", mine = true), ChatLine("OK", ""),
                ChatLine("COMPLETED", "", event = true, work = work, turnStatus = it))
        }
        val trials = cliTrials(lines, "CLI")
        val result = agentSeries(trials, listOf("OK"), true).single()
        assertEquals(4, result.attempts)
        assertEquals(1, result.completed)
        assertEquals(1, result.completionUnknown)
        assertEquals(1, result.accepted)
        assertEquals(1, result.inconclusive)
        assertEquals(3, result.pollSamples)
    }

    @Test fun separatePollCardDoesNotCloseTheTaskOrLeakIntoTheNextTrial() {
        val ids = IdGenerator(ManualClock(), RandomSource.seeded(49))
        val poll = TaskPoll(ids.next(IdKinds.OPERATION), PollQuestion("Which?", listOf("A", "B"), false), Executor.CODEX)
        val question = ChatLine("Build", "", mine = true)
        val finish = ChatLine("", "", event = true, work = work, turnStatus = TurnStatus.COMPLETED)
        val card = ChatLine("", "", poll = poll)
        val answer = ChatLine("OK", "")
        val lines = listOf(question, answer, finish, card, question, answer, finish, card.copy(here = false))
        val trials = cliTrials(lines, "CLI")
        assertEquals(listOf(TrialPoll.OPEN, TrialPoll.NONE), trials.map { it.poll })
        assertEquals(listOf(false, true), trials.map { it.finished })
        val old = cliTrials(listOf(question, card.copy(poll = poll.copy(answer = "B")), finish.copy(turnStatus = null)), "CLI").single()
        assertEquals(TrialPoll.ANSWERED, old.poll)
        assertEquals(false, old.finished)
    }

    @Test fun seriesKeepsFailuresAndSeparatesUnknownEvidenceFromFailures() {
        val attempts = listOf(trial, trial.copy(finished = false, work = null),
            trial.copy(work = ChatWork(ChatTokens(90, true), 100)),
            trial.copy(work = work.copy(durationMs = 900, tokens = ChatTokens(0))))
        val row = agentSeries(attempts, listOf("success"), false).single()
        assertEquals(4, row.attempts)
        assertEquals(3, row.completed)
        assertEquals(2, row.accepted)
        assertEquals(1, row.inconclusive)
        assertEquals(TrialMedian(400, 3), row.durationMs)
        assertEquals(TrialMedian(110, 2), row.tokens)
        assertEquals(0, row.pollSamples)
        assertEquals(0, agentSeries(attempts, listOf("missing"), false).single().inconclusive)
        assertEquals(1, agentSeries(attempts, emptyList(), true).single().inconclusive)
    }

    @Test fun acceptedMediansFollowCriteriaAndKeepMeasurementSamplesIndependent() {
        val fast = trial.copy(answer = "partial", work = work.copy(durationMs = 10, tokens = ChatTokens(10)))
        val interrupted = fast.copy(finished = false, answer = "success")
        val unknown = fast.copy(finished = null, answer = "success")
        val lowerBound = trial.copy(work = work.copy(durationMs = 600, tokens = ChatTokens(1000, true)))
        val noTime = trial.copy(work = work.copy(durationMs = null, tokens = ChatTokens(0)))
        val attempts = listOf(trial, fast, interrupted, unknown, lowerBound, noTime)
        val strict = agentSeries(attempts, listOf("success"), true).single()
        assertEquals(3, strict.accepted)
        assertEquals(1, strict.inconclusive)
        assertEquals(TrialMedian(10, 5), strict.durationMs)
        assertEquals(TrialMedian(10, 5), strict.tokens)
        assertEquals(TrialMedian(500, 2), strict.acceptedDurationMs)
        assertEquals(TrialMedian(110, 2), strict.acceptedTokens)
        val relaxed = agentSeries(attempts, emptyList(), true).single()
        assertEquals(TrialMedian(400, 3), relaxed.acceptedDurationMs)
        assertEquals(TrialMedian(10, 3), relaxed.acceptedTokens)
        val none = agentSeries(attempts, listOf("missing"), false).single()
        assertEquals(TrialMedian(null, 0), none.acceptedDurationMs)
        assertEquals(TrialMedian(null, 0), none.acceptedTokens)
    }

    @Test fun acceptedMediansRequireCommandEvidenceWhenSelectedAndStayWithinExecutor() {
        val other = trial.copy(identity = TrialExecutor("api", "b", "B"),
            work = work.copy(durationMs = 50, tokens = ChatTokens(20)))
        val noCommand = trial.copy(work = work.copy(tools = ChatTools(0, 0, emptyList()), durationMs = 2))
        val attempts = listOf(trial, other, noCommand)
        val (first, second) = agentSeries(attempts, emptyList(), true)
        assertEquals(TrialMedian(400, 1), first.acceptedDurationMs)
        assertEquals(TrialMedian(50, 1), second.acceptedDurationMs)
        assertEquals(second.tokens, second.acceptedTokens)
        val relaxed = agentSeries(attempts, emptyList(), false).first()
        assertEquals(TrialMedian(201, 2), relaxed.acceptedDurationMs)
        assertEquals(relaxed.tokens, relaxed.acceptedTokens)
    }

    @Test fun seriesRequiresExactPromptAndUsesCompleteMeasurementsWithoutOverflow() {
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            agentSeries(listOf(trial, trial.copy(prompt = "Build ")), emptyList(), false)
        }
        val high = trial.copy(work = work.copy(tokens = ChatTokens(Long.MAX_VALUE)))
        val lower = high.copy(work = work.copy(tokens = ChatTokens(Long.MAX_VALUE - 3)))
        assertEquals(TrialMedian(Long.MAX_VALUE - 2, 2), agentSeries(listOf(high, lower), emptyList(), true).single().tokens)
        val missing = agentSeries(listOf(trial.copy(finished = null, work = null)), emptyList(), false).single()
        assertEquals(1, missing.completionUnknown)
        assertEquals(TrialMedian(null, 0), missing.tokens)
        assertEquals(TrialMedian(null, 0), missing.durationMs)
    }
}

package com.dpsmpx.dpai.tasks

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Исполнитель задачи и ревью в политике (D-100): `dpai.tasks-state` v8, прежние записи — Claude. */
class TaskExecutorTest {
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(7))

    private fun state(policy: TaskPolicy): TasksState {
        val id = ids.next(IdKinds.TASK)
        val events = Tasks().create(TasksState(), id, "задача", "цель", Priority.NORMAL, clock.now(), taskPolicy = policy).valueOrNull()!!
        return Tasks.applyAll(TasksState(), events)
    }

    @Test
    fun policyRoundTrip() {
        val p = TaskPolicy(executor = Executor.CODEX, reviewExecutor = Executor.GEMINI, reviews = setOf(ReviewRole.CODE))
        assertEquals(Executor.GEMINI, p.reviewer)
        assertEquals(Executor.CODEX, TaskPolicy(executor = Executor.CODEX).reviewer, "ревьюер по умолчанию — исполнитель задачи")
        val s = state(p)
        val json = TaskCodec.encodeState(s)
        assertEquals(s, TaskCodec.decodeState(json).valueOrNull())
        val claude = TaskCodec.encodeState(state(TaskPolicy())).toString()
        assertFalse("executor" in claude, "Claude не пишется: записи до D-100 читаются как Claude")
    }

    @Test
    fun minimumDifficultySurvivesSnapshotAndOldDefaultIsReadable() {
        val explicit = state(TaskPolicy(minimumDifficulty = TaskDifficulty.CRITICAL))
        val encoded = TaskCodec.encodeState(explicit)
        assertEquals(explicit, TaskCodec.decodeState(encoded).valueOrNull())
        val old = state(TaskPolicy())
        val legacy = TaskCodec.encodeState(old)
        assertFalse("minimumDifficulty" in legacy.toString())
        assertEquals(old, TaskCodec.decodeState(legacy).valueOrNull())
        val bad = encoded.toString().replace("\"CRITICAL\"", "\"UNKNOWN_DIFFICULTY\"")
        assertIs<Outcome.Failure>(TaskCodec.decodeState(JsonParser().parse(bad).valueOrNull() as JsonObject))
    }

    @Test
    fun routingEstimatesSurviveSnapshotAndAreReassessedAgainstFreshFacts() {
        val draft = TaskFactsDraft(changedLines = 12, dependencies = 0, securitySensitive = false)
        val p = TaskPolicy(minimumDifficulty = TaskDifficulty.COMPLEX, routingFacts = draft)
        val s = state(p)
        val restored = TaskCodec.decodeState(TaskCodec.encodeState(s)).valueOrNull()!!.tasks.values.single().policy
        assertEquals(p, restored)
        val fresh = TaskFacts(securitySensitive = com.dpsmpx.dpai.core.measure.Measure.observed(true))
        assertEquals(TaskDifficulty.CRITICAL, restored.routingAssessment(fresh).difficulty)
        assertTrue(restored.routingAssessment(fresh).confirmation)
        assertEquals(TaskDifficulty.COMPLEX, restored.routingAssessment().difficulty)
        val invalid = TaskCodec.encodeState(s).toString().replace("\"changedLines\":12", "\"changedLines\":-1")
        assertIs<Outcome.Failure>(TaskCodec.decodeState(JsonParser().parse(invalid).valueOrNull() as JsonObject))
    }

    @Test
    fun unknownExecutorRefused() {
        val json = TaskCodec.encodeState(state(TaskPolicy(executor = Executor.GEMINI))).toString().replace("\"gemini\"", "\"copilot\"")
        val r = TaskCodec.decodeState(JsonParser().parse(json).valueOrNull() as JsonObject)
        assertIs<Outcome.Failure>(r)
        assertTrue(r.errors.any { "copilot" in it.message })
    }
}

package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.tasks.TaskClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Окно «Новая задача» (D-42, п. 1): поля разбираются в команду, неверное — отказ с полем. */
class NewTaskFormTest {
    private val dep = IdGenerator(ManualClock(), RandomSource.seeded(42)).next(IdKinds.TASK)

    private fun code(o: Outcome<*>) = (o as Outcome.Failure).diagnostics.first().code

    @Test
    fun everythingSetAtCreation() {
        val c = NewTaskForm.command(
            " Сборка ", " починить ", "k-1", Priority.HIGH, TaskClass.TRIVIAL, " haiku ", "low", "0,25", "src/a, docs\nREADME.md\n\n", setOf(dep),
        ).valueOrNull()!!
        assertEquals("Сборка", c.title)
        assertEquals("починить", c.objective)
        assertEquals(Priority.HIGH, c.priority)
        assertEquals(TaskClass.TRIVIAL, c.policy.taskClass)
        assertEquals("haiku", c.policy.model)
        assertEquals(25L, c.policy.maxBudgetUsdCents)
        assertEquals(setOf("src/a", "docs", "README.md"), c.scope)
        assertEquals(setOf(dep), c.dependencies)
        assertEquals("k-1", c.key)
    }

    @Test
    fun explicitMinimumSurvivesCommandTransport() {
        val minimum = com.dpsmpx.dpai.tasks.TaskDifficulty.COMPLEX
        val command = NewTaskForm.command("t", "o", "k", minimumDifficulty = minimum).valueOrNull()!!
        assertEquals(minimum, command.policy.minimumDifficulty)
        val codec = com.dpsmpx.dpai.orchestrator.control.CommandCodec
        val decoded = codec.decode(codec.encode(command), "test").valueOrNull()!!.command
        assertEquals(command, decoded)
    }

    @Test
    fun routingFactsSurviveCommandAndUnknownFieldsAreRefused() {
        val facts = com.dpsmpx.dpai.tasks.TaskFactsDraft(changedLines = 40, securitySensitive = false)
        val command = NewTaskForm.command("t", "o", "k", routingFacts = facts).valueOrNull()!!
        val codec = com.dpsmpx.dpai.orchestrator.control.CommandCodec
        val encoded = codec.encode(command)
        assertEquals(command, codec.decode(encoded, "test").valueOrNull()!!.command)
        val obj = com.dpsmpx.dpai.core.serialization.JsonObject(encoded.fields + ("routingFacts" to
            com.dpsmpx.dpai.core.serialization.JsonObject.of("confirmed" to com.dpsmpx.dpai.core.serialization.JsonBool(true))))
        kotlin.test.assertIs<Outcome.Failure>(codec.decode(obj, "test"))
    }

    @Test
    fun emptyFieldsAreDefaultsAndBadOnesAreRefused() {
        val c = NewTaskForm.command("t", "o", "k").valueOrNull()!!
        assertNull(c.policy.model)
        assertNull(c.policy.maxBudgetUsdCents)
        assertEquals(emptySet(), c.scope)
        assertEquals(DiagCode.VALUE_INVALID, code(NewTaskForm.command(" ", "o", "k")))
        assertEquals(DiagCode.VALUE_INVALID, code(NewTaskForm.command("t", "o", "k", budget = "-1")))
        assertEquals(DiagCode.VALUE_INVALID, code(NewTaskForm.command("t", "o", "k", budget = "много")))
        assertEquals(DiagCode.VALUE_INVALID, code(NewTaskForm.command("t", "o", "k", model = "opus; rm -rf")))
        // Дробь цента и переполнение — отказ, а не округление; путь области — правилом оркестратора.
        assertEquals(DiagCode.VALUE_INVALID, code(NewTaskForm.command("t", "o", "k", budget = "0.129")))
        assertEquals(DiagCode.VALUE_INVALID, code(NewTaskForm.command("t", "o", "k", budget = "184467440737095516.17")))
        assertEquals(DiagCode.VALUE_INVALID, code(NewTaskForm.command("t", "o", "k", scope = "src, ../etc")))
        assertEquals(DiagCode.VALUE_INVALID, code(NewTaskForm.command("t", "o", "k", scope = "/abs")))
    }
}

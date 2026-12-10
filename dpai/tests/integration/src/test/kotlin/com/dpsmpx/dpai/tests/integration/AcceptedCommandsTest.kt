package com.dpsmpx.dpai.tests.integration

import com.dpsmpx.dpai.accounts.AccountsState
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.events.EventType
import com.dpsmpx.dpai.core.events.EventEnvelope
import com.dpsmpx.dpai.core.events.StreamRef
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.operation.OperationStatus
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.agent.MockAgentHost
import com.dpsmpx.dpai.execution.claude.MockRunner
import com.dpsmpx.dpai.execution.claude.MockScenario
import com.dpsmpx.dpai.execution.process.Completed
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.orchestrator.Orchestrator
import com.dpsmpx.dpai.orchestrator.ProjectConfig
import com.dpsmpx.dpai.orchestrator.TargetSlot
import com.dpsmpx.dpai.orchestrator.commands.AcceptedProjection
import com.dpsmpx.dpai.orchestrator.commands.AcceptedCommand
import com.dpsmpx.dpai.orchestrator.commands.AcceptedState
import com.dpsmpx.dpai.orchestrator.commands.OperationRecord
import com.dpsmpx.dpai.orchestrator.commands.OperationsProjection
import com.dpsmpx.dpai.orchestrator.commands.OperationsState
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import com.dpsmpx.dpai.storage.journal.EventJournal
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.verification.Verifier
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

/**
 * Принятая команда — в журнале (D-94; аудит надёжности 2 ноября 2026,
 * A-2, A-3): пока такт занят, команда пишется `COMMAND_ACCEPTED`; процесс
 * умер до исполнения — после перезапуска она исполняется, и ровно один раз;
 * закрытый журнал (контур пересобран) записей не принимает.
 */
class AcceptedCommandsTest {
    @TempDir
    lateinit var dir: Path

    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(941))
    private val host = MockAgentHost(clock, IdGenerator(clock, RandomSource.seeded(942)))
    private val targets = listOf(TargetSlot(ids.next(IdKinds.TARGET), emptySet(), maxSessions = 1))
    private val project = ids.next(IdKinds.PROJECT)
    private val repository = Repository(ids.next(IdKinds.REPOSITORY), targets.single().id, "/repo")

    private lateinit var journal: EventJournal

    /** Контур поверх журнала на диске — «запуск приложения». */
    private fun boot(repository: Repository? = null): Orchestrator {
        journal = (EventJournal.open(NioVfs(dir), "journal.log") as Outcome.Success).value
        val runner = MockRunner.create(clock, RandomSource.seeded(1), host) { _, _ -> MockScenario.SLOW_OUTPUT }
        return Orchestrator(
            clock, ids, RandomSource.seeded(943), journal, runner, ProjectConfig(project, repository, dir.toString(), null), targets, null,
            Verifier({ _, _, _ -> Outcome.success(Completed(0, emptyList(), emptyList())) }, clock), AccountsState.EMPTY,
        )
    }

    private fun types() = journal.records(journal.activeFrom).map { it.event.type }

    @Test
    fun acceptedCommandSurvivesRestartAndRunsOnce() {
        val first = boot()
        // Такт занят: команда принята в журнал, но не исполнена — и процесс умер.
        val f = assertIs<Outcome.Success<*>>(first.accept(Command.AddTask("из очереди", "цель")))
        assertTrue(EventType.COMMAND_ACCEPTED in types())
        assertEquals(1, first.accepted.pending.size)
        assertEquals(0, first.tasks.tasks.size, "ещё не исполнена")
        assertTrue(!(f.value as java.util.concurrent.CompletableFuture<*>).isDone)

        val second = boot()
        assertEquals(1, second.accepted.pending.size, "принятая команда — из журнала")
        assertEquals(1, second.inbox.size, "снова в очереди")
        assertEquals(1, second.runCommands())
        assertEquals(listOf("из очереди"), second.tasks.tasks.values.map { it.title })
        assertEquals(0, second.accepted.pending.size)
        assertTrue(EventType.COMMAND_SETTLED in types())
        // Ключом стал id операции: повтор того же ключа второго действия не делает (ТЗ, §5.4).
        val key = second.operations.byKey.keys.single()
        assertTrue(key.startsWith("op_"), key)

        val third = boot()
        assertEquals(0, third.inbox.size, "исполненная — второй раз не исполняется")
        assertEquals(1, third.tasks.tasks.size)
        assertEquals(OperationStatus.SUCCEEDED, third.operations.byKey.getValue(key).status)
    }

    @Test
    fun acceptedPlanReplaysCompletelyAndReusesItsReceipt() {
        val first = boot(repository)
        val plan = Command.AddTaskPlan(project, Command.AddTask("План", "Исправить и проверить", scope = setOf("src/app.kt", "test/AppTest.kt")),
            listOf(TaskPlan.Step("verify", "Добавить проверку", setOf("test/AppTest.kt"), setOf("fix")),
                TaskPlan.Step("fix", "Исправить реализацию", setOf("src/app.kt"), emptySet())), "task-plan-restart")
        assertIs<Outcome.Success<*>>(first.accept(plan))
        assertTrue(first.tasks.tasks.isEmpty())
        journal.close()

        val second = boot(repository)
        assertEquals(1, second.runCommands())
        val fix = second.tasks.tasks.values.single { it.title == "Исправить реализацию" }
        val verify = second.tasks.tasks.values.single { it.title == "Добавить проверку" }
        assertEquals(setOf(fix.id), verify.dependencies)
        assertEquals(setOf("src/app.kt"), fix.scope)
        assertEquals(setOf("test/AppTest.kt"), verify.scope)
        assertEquals(1, types().count { it == EventType.TASK_PLAN_CREATED })
        val receipt = second.operations.byKey.getValue(plan.key)
        assertEquals("${fix.id.value},${verify.id.value}", receipt.value)
        journal.close()

        val third = boot(repository)
        assertEquals(second.tasks, third.tasks)
        assertEquals(receipt, third.operations.byKey[plan.key])
        val again = third.execute(plan)
        assertEquals(OperationStatus.SUCCEEDED, again.status)
        assertEquals(receipt.value, again.value)
        assertEquals(2, third.tasks.tasks.size)
        assertEquals(1, types().count { it == EventType.TASK_PLAN_CREATED })
    }

    @Test
    fun planValidationDoesNotLeavePartialTasks() {
        val o = boot(repository)
        val base = Command.AddTask("План", "Исправить", scope = setOf("src/app.kt"))
        val first = TaskPlan.Step("fix", "Исправить реализацию", setOf("src/app.kt"), emptySet())
        val second = TaskPlan.Step("verify", "Добавить проверку", setOf("test/AppTest.kt"), setOf("fix"))
        val plan = Command.AddTaskPlan(project, base, listOf(first, second), "task-plan-denied")
        val denied = o.execute(plan)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, denied.diagnostics.first().code)
        val another = o.execute(plan.copy(project = ids.next(IdKinds.PROJECT), key = "task-plan-other-project"))
        assertEquals(DiagCode.STATE_CONFLICT, another.diagnostics.first().code)
        assertTrue(o.tasks.tasks.isEmpty())
        assertTrue(EventType.TASK_PLAN_CREATED !in types())
    }

    @Test
    fun planOnlyParallelizesKnownDisjointWork() {
        val steps = listOf(
            TaskPlan.Step("ui", "Изменить экран", setOf("app/ui/Home.kt"), emptySet()),
            TaskPlan.Step("docs", "Написать справку", setOf("docs/SCHEDULER.md"), emptySet()),
            TaskPlan.Step("tests", "Дополнить проверку", setOf("app/ui"), emptySet()),
            TaskPlan.Step("build", "Обновить сборку", setOf("build.gradle.kts"), emptySet()),
        )
        val sequential = TaskPlan.schedule(steps, emptySet(), false).valueOrNull()!!.associate { it.slug to it.after }
        assertEquals(setOf("ui"), sequential["docs"])
        val parallel = TaskPlan.schedule(steps, emptySet(), true).valueOrNull()!!.associate { it.slug to it.after }
        assertEquals(emptySet(), parallel["docs"])
        assertEquals(setOf("ui"), parallel["tests"])
        assertEquals(setOf("ui", "docs", "tests"), parallel["build"])
        val cycles = listOf(steps[0].copy(after = setOf("docs")), steps[1].copy(after = setOf("ui")))
        assertEquals(DiagCode.DEPENDENCY_CYCLE, TaskPlan.schedule(cycles, emptySet(), true).diagnostics.first().code)
    }

    @Test
    fun modelSuggestionMustBeAValidDraft() {
        val draft = "fix | Обновить справку | README.md |\nverify | Проверить ссылки | docs/SCHEDULER.md | fix"
        assertEquals(draft, TaskPlan.suggestion("```text\n$draft\n```").valueOrNull())
        assertEquals("достаточно изменить строку", TaskPlan.suggestion("ONE | достаточно изменить строку").diagnostics.first().message)
        assertIs<Outcome.Failure>(TaskPlan.suggestion(draft.replace("| fix", "| missing")))
    }


    @Test
    fun planReportsOriginalLineAfterBlankLines() {
        val result = TaskPlan.parse("fix | Исправить | src/app.kt |\n\nневерная строка")
        assertIs<Outcome.Failure>(result)
        assertTrue(result.diagnostics.first().message.contains("строка 3:"))
    }

    @Test
    fun planRejectsInvalidInheritedPathBeforePreview() {
        val steps = TaskPlan.parse("fix | Исправить | |\ncheck | Проверить | | fix").valueOrNull()!!
        assertEquals(DiagCode.VALUE_INVALID, TaskPlan.schedule(steps, setOf("../outside"), false).diagnostics.first().code)
    }

    @Test
    fun planRejectsOversizedInheritedScope() {
        val steps = TaskPlan.parse("fix | Исправить | |\ncheck | Проверить | | fix").valueOrNull()!!
        val scope = (1..501).map { "src/f$it.kt" }.toSet()
        assertIs<Outcome.Failure>(TaskPlan.schedule(steps, scope, false))
    }

    @Test
    fun planAllowsInheritedScopeUpToTaskLimit() {
        val steps = TaskPlan.parse("fix | Исправить | |\ncheck | Проверить | | fix").valueOrNull()!!
        val scope = (1..500).map { "src/f$it.kt" }.toSet()
        val result = TaskPlan.schedule(steps, scope, true).valueOrNull()!!
        assertEquals(scope, result.first().scope)
        assertEquals(setOf("fix"), result.last().after)
    }

    @Test
    fun planRejectsExplicitPathOutsideApprovedScopeInPreview() {
        val steps = TaskPlan.parse("fix | Исправить | src/app.kt |\ncheck | Проверить | test/AppTest.kt | fix").valueOrNull()!!
        for (parallel in listOf(false, true)) {
            assertEquals(DiagCode.OPERATION_NOT_ALLOWED,
                TaskPlan.schedule(steps, setOf("src/app.kt"), parallel).diagnostics.first().code)
        }
    }

    @Test
    fun modelCannotExpandApprovedScope() {
        val draft = "fix | Исправить | src/app.kt |\ncheck | Проверить | test/AppTest.kt | fix"
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED,
            TaskPlan.suggestion(draft, setOf("src/app.kt")).diagnostics.first().code)
    }

    @Test
    fun modelSuggestionPreservesAllowedScopeAndDependencies() {
        val draft = "fix | Исправить | src/app.kt |\ncheck | Проверить | | fix"
        val scope = setOf("src/app.kt", "test/AppTest.kt")
        assertEquals(draft, TaskPlan.suggestion(draft, scope).valueOrNull())
        val steps = TaskPlan.parse(draft).valueOrNull()!!
        val result = TaskPlan.schedule(steps, scope, true).valueOrNull()!!
        assertEquals(setOf("src/app.kt"), result.first().scope)
        assertEquals(scope, result.last().scope)
        assertEquals(setOf("fix"), result.last().after)
    }

    @Test
    fun modelSuggestionWithoutScopeDoesNotInventPermission() {
        val draft = "fix | Исправить | |\ncheck | Проверить | | fix"
        assertEquals(draft, TaskPlan.suggestion(draft).valueOrNull())
        val result = TaskPlan.schedule(TaskPlan.parse(draft).valueOrNull()!!, emptySet(), true).valueOrNull()!!
        assertTrue(result.all { it.scope.isEmpty() })
        assertEquals(setOf("fix"), result.last().after)
    }

    @Test
    fun scheduleCopiesMutableInheritedScope() {
        val steps = TaskPlan.parse("fix | Исправить | |\ncheck | Проверить | | fix").valueOrNull()!!
        val scope = mutableSetOf("src/app.kt", "test/AppTest.kt")
        val result = TaskPlan.schedule(steps, scope, false).valueOrNull()!!
        scope.add("README.md")
        assertTrue(result.all { "README.md" !in it.scope })
    }

    @Test
    fun modelSuggestionDoesNotTreatDirectoryAsFileGrant() {
        val draft = "fix | Исправить | src/app.kt |\ncheck | Проверить | src/app.kt | fix"
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, TaskPlan.suggestion(draft, setOf("src")).diagnostics.first().code)
    }


    private fun acceptedFixture() = AcceptedCommand(ids.next(IdKinds.OPERATION), "автор",
        JsonObject.of("kind" to JsonString("fixture")), clock.now())

    private fun receiptFixture() = OperationRecord("fixture-key", "task.add", OperationStatus.SUCCEEDED, "task", null, clock.now())

    private fun envelope(type: EventType, stream: StreamRef, payload: JsonObject) =
        EventEnvelope(ids.next(IdKinds.EVENT), type, stream, 1, clock.now(), clock.now(), payload = payload)

    private fun changed(json: JsonObject, name: String, value: com.dpsmpx.dpai.core.serialization.JsonValue) =
        JsonObject(json.fields + (name to value))

    @Test
    fun acceptedSnapshotRejectsDuplicateIds() {
        val record = acceptedFixture()
        val snapshot = AcceptedProjection.encode(AcceptedState(mapOf(record.id to record)))
        val items = (snapshot["pending"] as JsonArray).items
        assertIs<Outcome.Failure>(AcceptedProjection.decode(changed(snapshot, "pending", JsonArray(items + items))))
    }

    @Test
    fun operationsSnapshotRejectsDuplicateKeys() {
        val record = receiptFixture()
        val snapshot = OperationsProjection.encode(OperationsState(mapOf(record.key to record)))
        val items = (snapshot["operations"] as JsonArray).items
        assertIs<Outcome.Failure>(OperationsProjection.decode(changed(snapshot, "operations", JsonArray(items + items))))
    }

    @Test
    fun acceptedReplayPreservesExactDuplicateAndRejectsConflict() {
        val record = acceptedFixture()
        val state = AcceptedProjection.accepted(AcceptedState.EMPTY, record)
        assertEquals(state, AcceptedProjection.accepted(state, record.copy()))
        assertFailsWith<IllegalStateException> {
            AcceptedProjection.accepted(state, record.copy(by = "другой автор"))
        }
        assertEquals(record, state.pending[record.id])
    }

    @Test
    fun operationReplayPreservesExactDuplicateAndRejectsConflict() {
        val record = receiptFixture()
        val state = OperationsProjection.applyRecord(OperationsState.EMPTY, record)
        assertEquals(state, OperationsProjection.applyRecord(state, record.copy()))
        assertFailsWith<IllegalStateException> {
            OperationsProjection.applyRecord(state, record.copy(value = "другая задача"))
        }
        assertEquals(record, state.byKey[record.key])
    }

    @Test
    fun acceptedReplayRejectsForeignStream() {
        val record = acceptedFixture()
        val event = envelope(EventType.COMMAND_ACCEPTED, StreamRef.of(ids.next(IdKinds.OPERATION)), AcceptedProjection.payload(record))
        assertFailsWith<IllegalStateException> { AcceptedProjection.apply(AcceptedState.EMPTY, event) }
    }

    @Test
    fun acceptedReplayRejectsUnknownFields() {
        val record = acceptedFixture()
        val payload = changed(AcceptedProjection.payload(record), "unexpected", JsonString("x"))
        val event = envelope(EventType.COMMAND_ACCEPTED, StreamRef.of(record.id), payload)
        assertFailsWith<IllegalStateException> { AcceptedProjection.apply(AcceptedState.EMPTY, event) }
    }

    @Test
    fun settlementRejectsForeignStream() {
        val record = acceptedFixture()
        val state = AcceptedProjection.accepted(AcceptedState.EMPTY, record)
        val event = envelope(EventType.COMMAND_SETTLED, StreamRef.of(ids.next(IdKinds.OPERATION)),
            AcceptedProjection.settledPayload(record.id, "SUCCEEDED"))
        assertFailsWith<IllegalStateException> { AcceptedProjection.apply(state, event) }
        assertEquals(record, state.pending[record.id])
    }

    @Test
    fun settlementRejectsMissingUnknownAndExtraFields() {
        val record = acceptedFixture()
        val state = AcceptedProjection.accepted(AcceptedState.EMPTY, record)
        val payload = AcceptedProjection.settledPayload(record.id, "SUCCEEDED")
        for (invalid in listOf(JsonObject(payload.fields - "status"), changed(payload, "status", JsonString("UNKNOWN")),
            changed(payload, "unexpected", JsonString("x")))) {
            val event = envelope(EventType.COMMAND_SETTLED, StreamRef.of(record.id), invalid)
            assertFailsWith<IllegalStateException> { AcceptedProjection.apply(state, event) }
        }
        for (status in listOf("SUCCEEDED", "SUCCEEDED_WITH_WARNINGS", "FAILED", "UNREADABLE")) {
            val event = envelope(EventType.COMMAND_SETTLED, StreamRef.of(record.id), AcceptedProjection.settledPayload(record.id, status))
            assertEquals(AcceptedState.EMPTY, AcceptedProjection.apply(state, event))
        }
    }

    @Test
    fun operationReplayRejectsMalformedPayloadAndForeignStream() {
        val record = receiptFixture()
        val payload = OperationsProjection.payload(record)
        val invalid = listOf(
            envelope(EventType.OPERATION_RECORDED, StreamRef.SYSTEM, changed(payload, "unexpected", JsonString("x"))),
            envelope(EventType.OPERATION_RECORDED, StreamRef.of(ids.next(IdKinds.OPERATION)), payload),
            envelope(EventType.OPERATION_RECORDED, StreamRef.SYSTEM, changed(payload, "status", JsonString("UNKNOWN"))),
        )
        for (event in invalid) {
            assertFailsWith<IllegalStateException> { OperationsProjection.apply(OperationsState.EMPTY, event) }
        }
    }

    @Test
    fun operationSnapshotRejectsBlankKeysAndNames() {
        for (record in listOf(receiptFixture().copy(key = ""), receiptFixture().copy(operation = " "))) {
            val state = OperationsState(mapOf(record.key to record))
            assertIs<Outcome.Failure>(OperationsProjection.decode(OperationsProjection.encode(state)))
        }
    }

    @Test
    fun answerAndFactOfShowingAreNotRekeyed() {
        val o = boot()
        // Факт показа запроса — не решение человека: в журнал как принятая не пишется.
        assertIs<Outcome.Success<*>>(o.accept(Command.Delivered(ids.next(IdKinds.REQUEST), "notification")))
        assertTrue(EventType.COMMAND_ACCEPTED !in types())
        // Ответ на запрос — без ключа: повтор и так без действия (D-44).
        assertIs<Outcome.Success<*>>(o.accept(Command.AnswerRequest("dpai://answer/x/y?hash=sha256:00", null, "автор", "notification")))
        val a = o.accepted.pending.values.single()
        assertTrue("key" !in a.command.fields, a.command.toString())
        // Снимок — тот же порядок и содержимое.
        assertEquals(o.accepted, AcceptedProjection.decode(AcceptedProjection.encode(o.accepted)).valueOrNull())
    }

    /**
     * Аудит надёжности, A-4: журнал закрылся после отказа записи (кончилось
     * место) — контур не делает внешних действий: команды — отказ с причиной,
     * такт — ничего; оживляет его оболочка, открыв журнал заново.
     */
    @Test
    fun brokenJournalStopsActions() {
        var full = false
        val vfs = object : com.dpsmpx.dpai.storage.vfs.Vfs by NioVfs(dir) {
            override fun appendDurably(path: String, bytes: ByteArray) {
                if (full) throw java.io.IOException("No space left on device")
                NioVfs(dir).appendDurably(path, bytes)
            }
        }
        journal = (EventJournal.open(vfs, "journal.log") as Outcome.Success).value
        val runner = MockRunner.create(clock, RandomSource.seeded(1), host) { _, _ -> MockScenario.SLOW_OUTPUT }
        val o = Orchestrator(
            clock, ids, RandomSource.seeded(944), journal, runner, ProjectConfig(project, null, dir.toString(), null), targets, null,
            Verifier({ _, _, _ -> Outcome.success(Completed(0, emptyList(), emptyList())) }, clock), AccountsState.EMPTY,
        )
        val task = o.addTask("задача", "цель").valueOrNull()!!
        full = true
        runCatching { o.addTask("вторая", "цель") }
        assertTrue(o.storageBroken, "отказ записи закрыл журнал")
        full = false
        val r = o.execute(Command.Cancel(task))
        assertEquals(DiagCode.STORAGE_UNAVAILABLE, r.diagnostics.first().code, "действие — не без записи итога")
        o.tick()
        assertTrue(host.runIds().isEmpty(), "ни одного хода, пока журнал не открыт заново")
    }

    @Test
    fun closedJournalAcceptsNothing() {
        val o = boot()
        journal.close()
        val r = o.accept(Command.Hold(ids.next(IdKinds.TASK)))
        assertEquals(DiagCode.STORAGE_UNAVAILABLE, (r as Outcome.Failure).errors.first().code, "не принято — честно, без обещания")
        assertEquals(0, o.inbox.size)
        assertEquals(0, o.accepted.pending.size)
        assertEquals(0L, journal.position, "закрытый журнал не дописан")
    }
}

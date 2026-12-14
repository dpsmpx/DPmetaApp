package com.dpsmpx.dpai.tests.integration

import com.dpsmpx.dpai.accounts.Accounts
import com.dpsmpx.dpai.accounts.AccountsState
import com.dpsmpx.dpai.accounts.AuthStatus
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.operation.OperationResult
import com.dpsmpx.dpai.core.operation.OperationStatus
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.execution.agent.MockAgentHost
import com.dpsmpx.dpai.execution.claude.MockRunner
import com.dpsmpx.dpai.execution.claude.MockScenario
import com.dpsmpx.dpai.execution.process.Completed
import com.dpsmpx.dpai.orchestrator.Intervention
import com.dpsmpx.dpai.orchestrator.taskInterventions
import com.dpsmpx.dpai.orchestrator.Orchestrator
import com.dpsmpx.dpai.orchestrator.ChatRole
import com.dpsmpx.dpai.orchestrator.ProjectConfig
import com.dpsmpx.dpai.orchestrator.QueuedMessage
import com.dpsmpx.dpai.orchestrator.QueuedMessages
import com.dpsmpx.dpai.orchestrator.TaskChat
import com.dpsmpx.dpai.orchestrator.TargetSlot
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.journal.EventJournal
import com.dpsmpx.dpai.storage.snapshot.SnapshotStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.sessions.PromptMode
import com.dpsmpx.dpai.tasks.TaskPolicy
import com.dpsmpx.dpai.ui.Screens
import com.dpsmpx.dpai.ui.TrialPoll
import com.dpsmpx.dpai.ui.cliTaskTrials
import com.dpsmpx.dpai.ui.taskChat
import com.dpsmpx.dpai.ui.cliTrials
import com.dpsmpx.dpai.verification.VerificationProfile
import com.dpsmpx.dpai.verification.Verifier
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.verification.VerifyStep
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import org.junit.jupiter.api.io.TempDir

/**
 * Действия человека с сессиями (D-42, п. 3): остановить ход; запрос —
 * новый ход той же сессии провайдера с текстом, моделью и усилием;
 * свежая сессия с handoff; живой вид хода; в идущий ход не пишут.
 */
class SessionCommandsTest {
    @TempDir
    lateinit var dir: Path

    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(342))
    // Перезапуск контроллера не должен выдавать повторно первый UUID провайдера.
    private val providerIds = RandomSource.seeded(344)
    private val host = MockAgentHost(clock, IdGenerator(clock, RandomSource.seeded(343)))
    private val targets = List(1) { TargetSlot(ids.next(IdKinds.TARGET), emptySet(), maxSessions = 2) }
    private val login = AuthStatus(true, AuthStatus.CLAUDE_AI, AuthStatus.FIRST_PARTY, AuthStatus.fingerprint("org", "a@example.org"), "max")
    private val accounts: AccountsState = run {
        val logic = Accounts()
        var acc = AccountsState.EMPTY
        val sub = ids.next(IdKinds.SUBSCRIPTION)
        acc = Accounts.applyAll(acc, logic.registerSubscription(acc, sub, "основная", clock.now(), maxParallelSessions = 8).valueOrNull()!!)
        val slot = ids.next(IdKinds.ACCOUNT)
        acc = Accounts.applyAll(acc, logic.registerSlot(acc, slot, sub, targets[0].id, "/c/0", clock.now()).valueOrNull()!!)
        Accounts.applyAll(acc, logic.observeAuthStatus(acc, slot, login, clock.now()).valueOrNull()!!)
    }
    private val project = ids.next(IdKinds.PROJECT)
    private var scenario: MockScenario = MockScenario.SUCCESS

    private fun boot(): Pair<Orchestrator, MockRunner> {
        val vfs = NioVfs(dir)
        val journal = (EventJournal.open(vfs, "journal.log") as Outcome.Success).value
        val runner = MockRunner.create(clock, RandomSource.seeded(clock.now().epochMillis), host) { _, _ -> scenario }
        val profile = VerificationProfile(project, mapOf(VerifyLevel.NORMAL to listOf(VerifyStep("ок", listOf("ok")))))
        val o = Orchestrator(
            clock, ids, providerIds, journal, runner, ProjectConfig(project, null, dir.toString(), profile), targets, null,
            Verifier({ _, _, _ -> Outcome.success(Completed(0, emptyList(), emptyList())) }, clock), accounts,
            documents = DocumentStore(vfs, "docs"),
        )
        o.recover { AgentClient(host, listOf("dpai"), null, "target mock") }
        return o to runner
    }

    private fun Orchestrator.run(c: Command): OperationResult<*> = submit(c).also { runCommands() }.get()

    private fun advance(o: Orchestrator, runner: MockRunner, ticks: Int) = repeat(ticks) {
        o.tick()
        for (s in host.runIds()) while (runner.advance(s)) continue
        o.tick()
        assertEquals(emptyList(), o.invariants())
        clock.advance(1.minutes)
    }

    private fun sessionsOf(o: Orchestrator, t: TaskId) = o.sessions.sessions.values.filter { it.task == t }.sortedBy { it.createdAt.epochMillis }

    @Test
    fun cliPollHoldsTheQueueAndResumesTheOriginalProviderSessionAfterRestart() {
        scenario = MockScenario.CHAT_POLL
        val (o, runner) = boot()
        val t = o.addTask("задача", "цель").valueOrNull()!!
        o.tick()
        val origin = sessionsOf(o, t).single()
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.SendToSession(origin.id, "отложенный запрос", afterCurrent = true)).status)
        repeat(2) {
            assertTrue(runner.advance(origin.id))
            o.tick()
        }
        assertEquals(null, o.openPoll(origin.id), "ответ ещё идёт")
        advance(o, runner, 2)
        assertEquals(TaskState.WAITING, o.tasks.tasks.getValue(t).state)
        val id = o.openPoll(origin.id)!!
        assertEquals(listOf("отложенный запрос"), o.queued(t).map { it.text })
        assertEquals(1, sessionsOf(o, t).size, "очередь ждёт опрос")

        val (restored, _) = boot()
        fun trial(system: Orchestrator) = cliTrials(Screens.chat(system.chat(t), origin.id, clock.now()), "CLI").single()
        assertEquals(false, trial(restored).finished)
        assertEquals(TrialPoll.OPEN, trial(restored).poll)
        assertEquals(id, restored.openPoll(origin.id))
        assertEquals(DiagCode.REQUEST_ANSWER_INVALID, restored.run(Command.AnswerChatPoll(origin.id, id, 9, null)).diagnostics.single().code)
        assertEquals(OperationStatus.SUCCEEDED, restored.run(Command.AnswerChatPoll(origin.id, id, 1, null)).status)
        assertEquals(DiagCode.REQUEST_NOT_PENDING, restored.run(Command.AnswerChatPoll(origin.id, id, 0, null)).diagnostics.single().code)
        assertEquals(1L, restored.taskInterventions(t).valueOrNull()!!.getValue(Intervention.POLL_REPLY))
        assertEquals("Тесты", restored.chat(t).single { it.poll?.id == id }.poll?.answer)
        assertEquals(listOf("отложенный запрос"), restored.queued(t).map { it.text })

        scenario = MockScenario.SLOW_OUTPUT
        val (resumed, _) = boot()
        assertEquals(TrialPoll.ANSWERED, trial(resumed).poll)
        assertEquals(false, trial(resumed).finished)
        assertEquals(OperationStatus.SUCCEEDED, resumed.run(Command.SetSlotEnabled(requireNotNull(origin.slot), false)).status)
        resumed.tick()
        assertEquals(1, sessionsOf(resumed, t).size, "ответ ждёт исходный слот")
        assertEquals(OperationStatus.SUCCEEDED, resumed.run(Command.SetSlotEnabled(requireNotNull(origin.slot), true)).status)
        resumed.commitAccounts(Accounts().observeAuthStatus(resumed.accounts, requireNotNull(origin.slot), login, clock.now()).valueOrNull()!!)
        resumed.tick()
        val next = sessionsOf(resumed, t).last()
        assertEquals(origin.id, next.continues, resumed.waitingReason(t))
        assertEquals(origin.provider, next.provider)
        assertEquals(origin.slot, next.slot)
        assertEquals("Ответ на вопрос «Что проверить?»:\nТесты", resumed.lastContext(t)?.nextAction)
        assertEquals(listOf("отложенный запрос"), resumed.queued(t).map { it.text })
    }

    @Test
    fun sendContinuesSameProviderSessionWithTextModelAndEffort() {
        val (o, runner) = boot()
        val t = o.addTask("задача", "цель").valueOrNull()!!
        advance(o, runner, 3)
        assertEquals(TaskState.DONE, o.tasks.tasks.getValue(t).state)
        val first = sessionsOf(o, t).last()
        assertEquals(DiagCode.VALUE_INVALID, o.run(Command.SendToSession(first.id, "  ")).diagnostics.single().code, "запрос без текста")
        val limit = com.dpsmpx.dpai.notifications.UserRequest.MAX_TEXT
        val before = o.chat(t)
        assertEquals(DiagCode.VALUE_INVALID, o.run(Command.SendToSession(first.id, "я".repeat(limit + 1))).diagnostics.single().code)
        assertEquals(before, o.chat(t))
        assertEquals(TaskState.DONE, o.tasks.tasks.getValue(t).state)
        assertEquals(1, sessionsOf(o, t).size)
        val policyBefore = o.tasks.tasks.getValue(t).policy
        for (invalid in listOf(
            Command.SendToSession(first.id, "не отправлять", model = "bad model"),
            Command.SendToSession(first.id, "не отправлять", effort = "bad effort", fresh = true),
        )) {
            assertEquals(DiagCode.VALUE_INVALID, o.run(invalid).diagnostics.single().code)
            assertEquals(before, o.chat(t))
            assertEquals(TaskState.DONE, o.tasks.tasks.getValue(t).state)
            assertEquals(policyBefore, o.tasks.tasks.getValue(t).policy)
            assertTrue(o.queued(t).isEmpty())
            o.tick()
            assertEquals(1, sessionsOf(o, t).size, "отказ не планирует следующий ход")
        }
        val r = o.run(Command.SendToSession(first.id, "добавь ещё одну проверку", model = "haiku", effort = "low"))
        assertEquals(OperationStatus.SUCCEEDED, r.status, r.diagnostics.toString())
        advance(o, runner, 3)
        val second = sessionsOf(o, t).last()
        assertTrue(second.id != first.id)
        val timeline = taskChat(o, t, first.id, clock.now())
        assertEquals(listOf("задача\n\nцель", "добавь ещё одну проверку"), cliTaskTrials(timeline).map { it.prompt })
        assertEquals("добавь ещё одну проверку", cliTrials(taskChat(o, t, second.id, clock.now()), "CLI").single().prompt)
        assertEquals(1, timeline.count { it.mine && it.text == "добавь ещё одну проверку" })
        assertEquals(first.provider, second.provider, "новый ход той же сессии провайдера (--resume)")
        assertEquals("haiku", second.usage.lastPrompt?.model)
        assertEquals("low", second.usage.lastPrompt?.effort)
        assertTrue(o.lastContext(t)!!.sources.any { "добавь ещё одну проверку" in it.content }, "текст запроса — в контексте хода")
        assertEquals(TaskState.DONE, o.tasks.tasks.getValue(t).state)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, o.run(Command.SendToSession(first.id, "в старую")).diagnostics.single().code, "запрос — в последнюю сессию")
    }

    @Test
    fun onlyTheLastExplicitHandoffIsComparedAfterRestart() {
        val (o, runner) = boot()
        val task = o.addTask("цель", "цель").valueOrNull()!!
        advance(o, runner, 3)
        val first = sessionsOf(o, task).single().id
        for (text in listOf("первый", "второй"))
            assertEquals(OperationStatus.SUCCEEDED, o.run(Command.SendToSession(first, text, fresh = true)).status)
        val (restored, next) = boot()
        advance(restored, next, 3)
        val session = sessionsOf(restored, task).last()
        assertEquals(2, sessionsOf(restored, task).size)
        assertEquals(PromptMode.CHECKPOINT, session.usage.lastPrompt?.mode)
        assertTrue(session.provider != sessionsOf(restored, task).first().provider)
        val trials = cliTaskTrials(taskChat(boot().first, task, session.id, clock.now()))
        assertEquals(listOf("цель", "второй"), trials.map { it.prompt })
    }

    @Test
    fun oneTrialForTheWholeQueueWithDuplicatePartsAndNoWithdrawnText() {
        scenario = MockScenario.SLOW_OUTPUT
        val (o, runner) = boot()
        val task = o.addTask("цель", "цель").valueOrNull()!!
        o.tick()
        val first = sessionsOf(o, task).single().id
        val messages = listOf("первый", "повтор", "повтор")
        for (text in messages + "удалить")
            assertEquals(OperationStatus.SUCCEEDED, o.run(Command.SendToSession(first, text, afterCurrent = true)).status)
        val revision = QueuedMessages.revision(o.queued(task))
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.WithdrawQueuedMessage(first, revision, 3)).status)
        scenario = MockScenario.SUCCESS
        advance(o, runner, 5)
        val restored = boot().first
        val last = sessionsOf(restored, task).last().id
        assertTrue(last != first)
        val lines = taskChat(restored, task, last, clock.now())
        assertEquals(listOf("цель") + messages, lines.filter { it.mine }.map { it.text })
        val prompt = messages.joinToString("\n\n")
        assertEquals(listOf("цель", prompt), cliTaskTrials(lines).map { it.prompt })
        assertEquals(prompt, cliTrials(lines, "CLI").single().prompt)
        val tail = lines.dropWhile { it.request?.part != 2 }
        assertTrue(cliTaskTrials(tail).isEmpty(), "часть очереди выпала из ленты")
        val missing = lines.filterNot { it.request?.part == 2 }
        assertEquals(listOf("цель"), cliTaskTrials(missing).map { it.prompt })
    }

    @Test
    fun redactedMessageCannotBeComparedAsTheOriginalPrompt() {
        val (o, runner) = boot()
        val task = o.addTask("цель", "цель").valueOrNull()!!
        advance(o, runner, 3)
        val first = sessionsOf(o, task).single().id
        val secret = "sk-ant-" + "api03-" + "A".repeat(40)
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.SendToSession(first, "текст $secret")).status)
        advance(o, runner, 3)
        val lines = taskChat(o, task, sessionsOf(o, task).last().id, clock.now())
        assertTrue(lines.none { secret in it.text })
        assertEquals(listOf("цель"), cliTaskTrials(lines).map { it.prompt })
    }

    @Test
    fun freshSessionUsesHandoffInsteadOfResume() {
        val (o, runner) = boot()
        val t = o.addTask("задача", "цель").valueOrNull()!!
        advance(o, runner, 3)
        val first = sessionsOf(o, t).last()
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.SendToSession(first.id, null, fresh = true)).status)
        advance(o, runner, 3)
        val second = sessionsOf(o, t).last()
        assertTrue(first.provider != second.provider, "свежая сессия провайдера")
        assertEquals(1, cliTaskTrials(taskChat(o, t, second.id, clock.now())).size, "без запроса нет новой попытки сравнения")
        assertEquals(PromptMode.CHECKPOINT, second.usage.lastPrompt?.mode)
    }

    /** В идущий ход не пишут (D-04): сообщение ждёт в очереди его конца, ход не прерывается (D-60). */
    @Test
    fun messageDuringRunningTurnIsQueuedNotWritten() {
        scenario = MockScenario.SLOW_OUTPUT
        val (o, runner) = boot()
        val t = o.addTask("долгая", "цель").valueOrNull()!!
        o.tick()
        val s = sessionsOf(o, t).last()
        val run = host.runIds().single()
        repeat(2) { runner.advance(run) }
        o.tick()
        val limit = com.dpsmpx.dpai.notifications.UserRequest.MAX_TEXT
        val before = o.chat(t)
        assertEquals(DiagCode.VALUE_INVALID, o.run(Command.SendToSession(s.id, "я".repeat(limit + 1), afterCurrent = true)).diagnostics.single().code)
        assertEquals(before, o.chat(t))
        assertTrue(o.queued(t).isEmpty())
        val policyBefore = o.tasks.tasks.getValue(t).policy
        for (invalid in listOf(
            Command.SendToSession(s.id, "не ставить в очередь", model = "bad model", afterCurrent = true),
            Command.SendToSession(s.id, "не ставить в очередь", effort = "bad effort", afterCurrent = true),
        )) {
            assertEquals(DiagCode.VALUE_INVALID, o.run(invalid).diagnostics.single().code)
            assertEquals(before, o.chat(t))
            assertEquals(policyBefore, o.tasks.tasks.getValue(t).policy)
            assertTrue(o.queued(t).isEmpty())
            assertEquals(setOf(run), host.runIds())
        }
        val boundary = "я".repeat(limit - 1) + "!"
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.SendToSession(s.id, boundary, afterCurrent = true)).status)
        assertEquals(listOf(boundary), o.queued(t).map { it.text })
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.WithdrawQueuedMessage(s.id, QueuedMessages.revision(o.queued(t)), 0)).status)
        val queued = o.run(Command.SendToSession(s.id, "ещё"))
        assertEquals(OperationStatus.SUCCEEDED, queued.status, queued.diagnostics.toString())
        assertEquals(listOf("ещё"), o.queued(t).map { it.text }, "сообщение — в очереди задачи")
        assertEquals(setOf(run), host.runIds(), "процесс хода тот же: ход не прерван, нового запуска нет")
        assertTrue(o.live(s.id) != null, "ход идёт")
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, o.run(Command.SendToSession(s.id, null, fresh = true)).diagnostics.single().code, "свежая сессия — после хода")
    }

    @Test
    fun unreadableQueueIsNotOverwrittenByANewMessageAfterRestart() {
        scenario = MockScenario.SLOW_OUTPUT
        val (first, _) = boot()
        val task = first.addTask("долгая", "цель").valueOrNull()!!
        first.tick()
        val session = sessionsOf(first, task).single().id
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.SendToSession(session, "сохранённый вопрос", afterCurrent = true)).status)
        val store = DocumentStore(NioVfs(dir), "docs")
        val key = store.keys().single { it.startsWith("queued") }
        val original = store.read(key).valueOrNull()!!.content
        val future = JsonObject(original.fields + ("version" to JsonNumber.of(QueuedMessages.VERSION + 1)))
        assertTrue(store.write(key, future).isSuccess)
        val (restored, _) = boot()
        assertTrue(restored.queued(task).isEmpty())
        assertTrue(restored.queueUnavailableFor(session))
        val result = restored.run(Command.SendToSession(session, "не заменять очередь", afterCurrent = true))
        assertEquals(DiagCode.FORMAT_VERSION_NEWER, result.diagnostics.single().code)
        assertEquals(future, store.read(key).valueOrNull()!!.content)
        assertEquals(null, restored.queueRecoveryFor(session))
    }

    @Test
    fun recoveredOlderQueueDoesNotReplayAWithdrawnMessage() {
        scenario = MockScenario.SLOW_OUTPUT
        val (first, _) = boot()
        val task = first.addTask("долгая", "цель").valueOrNull()!!
        first.tick()
        val session = sessionsOf(first, task).single().id
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.SendToSession(session, "отозванный вопрос", afterCurrent = true)).status)
        val revision = QueuedMessages.revision(first.queued(task))
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.WithdrawQueuedMessage(session, revision, 0)).status)
        val store = DocumentStore(NioVfs(dir), "docs")
        val key = "queued-${task.value.lowercase()}"
        val primary = dir.resolve("docs").resolve(key)
        java.nio.file.Files.writeString(primary, "broken")
        assertTrue(store.read(key).valueOrNull()!!.fromLastKnownGood)
        val (restored, runner) = boot()
        assertTrue(restored.queueUnavailableFor(session))
        assertTrue(restored.queued(task).isEmpty())
        val result = restored.run(Command.SendToSession(session, "не заменять", afterCurrent = true))
        assertEquals(DiagCode.STORAGE_CORRUPTED, result.diagnostics.single().code)
        assertEquals("broken", java.nio.file.Files.readString(primary))
        scenario = MockScenario.SUCCESS
        advance(restored, runner, 4)
        assertFalse(restored.chat(task).any { it.role == ChatRole.USER && "отозванный вопрос" in it.text })
        assertEquals(1, sessionsOf(restored, task).size)
    }

    @Test
    fun recoveredQueueCanBeReviewedAndArchivedWithoutReplayingMessages() {
        scenario = MockScenario.SLOW_OUTPUT
        val (first, _) = boot()
        val task = first.addTask("долгая", "цель").valueOrNull()!!
        first.tick()
        val session = sessionsOf(first, task).single().id
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.SendToSession(session, "старый вопрос", afterCurrent = true)).status)
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.WithdrawQueuedMessage(session, QueuedMessages.revision(first.queued(task)), 0)).status)
        val primary = dir.resolve("docs").resolve("queued-${task.value.lowercase()}")
        java.nio.file.Files.writeString(primary, "broken")
        assertEquals(DiagCode.STORAGE_CORRUPTED, first.run(Command.SendToSession(session, "не заменять", afterCurrent = true)).diagnostics.single().code)
        val before = first.queueRecoveryFor(session)!!
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, first.run(Command.AcknowledgeQueueRecovery(session, before.revision)).diagnostics.single().code)
        assertEquals("broken", java.nio.file.Files.readString(primary))
        val (restored, runner) = boot()
        val review = restored.queueRecoveryFor(session)!!
        assertEquals(before, review)
        assertEquals(listOf("старый вопрос"), review.messages.map { it.text })
        assertTrue(restored.queued(task).isEmpty())
        scenario = MockScenario.SUCCESS
        advance(restored, runner, 4)
        assertEquals(1, sessionsOf(restored, task).size)
        assertEquals(DiagCode.STATE_CONFLICT, restored.run(Command.AcknowledgeQueueRecovery(session, "0".repeat(64))).diagnostics.single().code)
        assertEquals(OperationStatus.SUCCEEDED, restored.run(Command.AcknowledgeQueueRecovery(session, review.revision)).status)
        assertFalse(restored.queueUnavailableFor(session))
        assertEquals(null, restored.queueRecoveryFor(session))
        val archive = primary.resolveSibling(primary.fileName.toString() + ".recovery-" + review.revision)
        assertEquals("broken", java.nio.file.Files.readString(archive.resolve("main")))
        val (again, nextRunner) = boot()
        assertTrue(again.queued(task).isEmpty())
        assertFalse(again.queueUnavailableFor(session))
        advance(again, nextRunner, 2)
        assertFalse(again.chat(task).any { it.role == ChatRole.USER && "старый вопрос" in it.text })
        assertEquals(1, sessionsOf(again, task).size)
    }

    @Test
    fun unreadableQueueIsArchivedOnlyAfterExplicitReview() {
        scenario = MockScenario.SLOW_OUTPUT
        val (first, _) = boot()
        val task = first.addTask("долгая", "цель").valueOrNull()!!
        first.tick()
        val session = sessionsOf(first, task).single().id
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.SendToSession(session, "старый вопрос", afterCurrent = true)).status)
        val primary = dir.resolve("docs").resolve("queued-${task.value.lowercase()}")
        java.nio.file.Files.write(primary, byteArrayOf(1, 2, 3))
        val (restored, runner) = boot()
        val review = restored.queueRecoveryFor(session)!!
        assertTrue(review.rawOnly)
        assertTrue(review.messages.isEmpty())
        assertEquals(listOf(3, null, null), review.rawSizes)
        assertTrue(restored.queued(task).isEmpty())
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, restored.run(Command.AcknowledgeQueueRecovery(session, review.revision)).diagnostics.single().code)
        scenario = MockScenario.SUCCESS
        advance(restored, runner, 4)
        assertEquals(1, sessionsOf(restored, task).size)
        assertEquals(DiagCode.STATE_CONFLICT, restored.run(Command.AcknowledgeQueueRecovery(session, "0".repeat(64))).diagnostics.single().code)
        assertEquals(OperationStatus.SUCCEEDED, restored.run(Command.AcknowledgeQueueRecovery(session, review.revision)).status)
        val archive = primary.resolveSibling(primary.fileName.toString() + ".recovery-" + review.revision)
        assertTrue(byteArrayOf(1, 2, 3).contentEquals(java.nio.file.Files.readAllBytes(archive.resolve("main"))))
        val (again, nextRunner) = boot()
        advance(again, nextRunner, 2)
        assertFalse(again.queueUnavailableFor(session))
        assertTrue(again.queued(task).isEmpty())
        assertFalse(again.chat(task).any { it.role == ChatRole.USER && it.text == "старый вопрос" })
        assertEquals(1, sessionsOf(again, task).size)
    }

    @Test
    fun pendingQueueMarkerCannotBeReadAsActiveMessages() {
        val message = QueuedMessage("вопрос", clock.now(), id = ids.next(IdKinds.OPERATION))
        val marked = QueuedMessages.toJson(listOf(message), deliveryPending = true)
        assertTrue(QueuedMessages.isDeliveryPending(marked))
        assertEquals(listOf(message), QueuedMessages.readForRecovery(marked).valueOrNull())
        assertFalse(QueuedMessages.fromJson(marked).isSuccess)
        assertFalse(QueuedMessages.isDeliveryPending(QueuedMessages.toJson(listOf(message))))
        assertEquals(listOf(message), QueuedMessages.fromJson(QueuedMessages.toJson(listOf(message))).valueOrNull())
    }

    @Test
    fun malformedDeliveryMarkersAreNotRecoverable() {
        val message = QueuedMessage("вопрос", clock.now())
        val marked = QueuedMessages.toJson(listOf(message), deliveryPending = true)
        val invalid = listOf(
            JsonObject(marked.fields - "delivery"),
            JsonObject(marked.fields + ("delivery" to com.dpsmpx.dpai.core.serialization.JsonString("unknown"))),
            JsonObject(marked.fields + ("version" to JsonNumber.of(3))),
            QueuedMessages.toJson(emptyList(), deliveryPending = true),
        )
        for (doc in invalid) {
            assertFalse(QueuedMessages.fromJson(doc).isSuccess)
            assertFalse(QueuedMessages.isDeliveryPending(doc))
        }
    }

    @Test
    fun pendingDeliveryAfterRestartRequiresExplicitReviewAndNeverRequeues() {
        scenario = MockScenario.SLOW_OUTPUT
        val (first, _) = boot()
        val task = first.addTask("долгая", "цель").valueOrNull()!!
        first.tick()
        val session = sessionsOf(first, task).single().id
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.SendToSession(session, "возможно отправлен", afterCurrent = true)).status)
        val messages = first.queued(task)
        val key = "queued-${task.value.lowercase()}"
        val store = DocumentStore(NioVfs(dir), "docs")
        val marker = QueuedMessages.toJson(messages, deliveryPending = true)
        assertTrue(store.write(key, marker).isSuccess)
        assertFalse(store.reviewLastKnownGood(key).isSuccess, "здоровый конверт нельзя архивировать без условия")
        val (restored, runner) = boot()
        assertTrue(restored.queueUnavailableFor(session))
        assertTrue(restored.queued(task).isEmpty())
        val review = restored.queueRecoveryFor(session)!!
        assertEquals(messages, review.messages)
        assertEquals(DiagCode.STATE_CONFLICT, restored.run(Command.SendToSession(session, "не заменять", afterCurrent = true)).diagnostics.single().code)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, restored.run(Command.AcknowledgeQueueRecovery(session, review.revision)).diagnostics.single().code)
        scenario = MockScenario.SUCCESS
        advance(restored, runner, 4)
        assertEquals(1, sessionsOf(restored, task).size)
        assertEquals(marker, store.read(key).valueOrNull()!!.content)
        assertEquals(DiagCode.STATE_CONFLICT, restored.run(Command.AcknowledgeQueueRecovery(session, "0".repeat(64))).diagnostics.single().code)
        assertEquals(OperationStatus.SUCCEEDED, restored.run(Command.AcknowledgeQueueRecovery(session, review.revision)).status)
        assertFalse(restored.queueUnavailableFor(session))
        val archive = dir.resolve("docs").resolve("$key.recovery-${review.revision}")
        assertTrue(java.nio.file.Files.exists(archive.resolve("main")))
        val (again, nextRunner) = boot()
        advance(again, nextRunner, 2)
        assertTrue(again.queued(task).isEmpty())
        assertFalse(again.queueUnavailableFor(session))
        assertFalse(again.chat(task).any { it.role == ChatRole.USER && it.text == messages.single().text })
        assertEquals(1, sessionsOf(again, task).size)
    }

    @Test
    fun withdrawnMessageSurvivesRestartOnlyAsAnEventAndNeverReachesTheNextTurn() {
        scenario = MockScenario.SLOW_OUTPUT
        val (first, _) = boot()
        val task = first.addTask("долгая", "цель").valueOrNull()!!
        first.tick()
        val session = sessionsOf(first, task).single().id
        assertEquals(DiagCode.STATE_CONFLICT, first.run(Command.SendToSession(session, "сразу", afterCurrent = false)).diagnostics.single().code)
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.SendToSession(session, "отозванный вопрос", model = "haiku", afterCurrent = true)).status)
        val before = QueuedMessages.revision(first.queued(task))
        val followUp = "следующий вопрос"
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.SendToSession(session, followUp, afterCurrent = true)).status)
        val revision = QueuedMessages.revision(first.queued(task))
        assertEquals(DiagCode.STATE_CONFLICT, first.run(Command.WithdrawQueuedMessage(session, before, 0)).diagnostics.single().code)
        assertFalse(first.chat(task).any { it.text == followUp }, "ожидающий текст ещё не в истории")
        assertEquals(OperationStatus.SUCCEEDED, first.run(Command.WithdrawQueuedMessage(session, revision, 0)).status)
        assertEquals(1, host.runIds().size, "отмена вопроса не прерывает ход")

        val (restored, runner) = boot()
        assertEquals(listOf(followUp), restored.queuedFor(session).map { it.text })
        scenario = MockScenario.SUCCESS
        advance(restored, runner, 4)
        assertTrue(restored.queued(task).isEmpty())
        assertTrue(restored.chat(task).any { it.text == followUp })
        assertFalse(restored.chat(task).any { "отозванный вопрос" in it.text })
        val next = sessionsOf(restored, task).last()
        assertTrue(restored.lastContext(task)!!.sources.any { followUp in it.content })
        assertFalse(restored.lastContext(task)!!.sources.any { "отозванный вопрос" in it.content })
        assertFalse(next.usage.lastPrompt?.model == "haiku")
        assertEquals(DiagCode.STATE_CONFLICT, restored.run(Command.SendToSession(next.id, "поздняя очередь", afterCurrent = true)).diagnostics.single().code)
    }

    @Test
    fun withdrawAlsoRemovesTheLegacyV1EchoFromTheTranscript() {
        scenario = MockScenario.SLOW_OUTPUT
        val (first, _) = boot()
        val task = first.addTask("долгая", "цель").valueOrNull()!!
        first.tick()
        val session = sessionsOf(first, task).single().id
        val old = QueuedMessage("старое ожидающее сообщение", clock.now())
        val legacy = JsonObject(QueuedMessages.toJson(listOf(old)).fields + ("version" to JsonNumber.of(1)))
        val documents = DocumentStore(NioVfs(dir), "docs")
        assertTrue(documents.write("queued-${task.value.lowercase()}", legacy) is Outcome.Success)
        val history = first.chat(task) + listOf(
            TaskChat.entry(clock.now(), ChatRole.USER, old.text, session),
            TaskChat.entry(clock.now(), ChatRole.EVENT, "в очереди: уйдёт в сессию после текущего хода, ход не прерывается", session),
        )
        assertTrue(documents.write("chat-${task.value.lowercase()}", TaskChat.toJson(history)) is Outcome.Success)

        val (second, _) = boot()
        val pending = second.queuedFor(session)
        assertEquals(listOf(old), pending)
        assertEquals(OperationStatus.SUCCEEDED, second.run(Command.WithdrawQueuedMessage(session, QueuedMessages.revision(pending), 0)).status)
        val (restored, _) = boot()
        assertTrue(restored.queuedFor(session).isEmpty())
        assertFalse(restored.chat(task).any { it.text == old.text })
    }

    @Test
    fun activityIgnoresReplayAndNoOpsAndNeverReplacesACorruptSummary() {
        val (o, _) = boot()
        val task = o.addTask("секрет", "описание").valueOrNull()!!
        assertEquals(Outcome.success(null), o.taskInterventions(task))
        val pause = Command.Hold(task, key = "test.pause")
        assertEquals(OperationStatus.SUCCEEDED, o.run(pause).status)
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.Resume(task)).status)
        o.run(Command.Resume(task))
        assertEquals(OperationStatus.SUCCEEDED, o.run(pause).status)
        assertFalse(o.tasks.tasks.getValue(task).held)
        repeat(2) { assertEquals(OperationStatus.SUCCEEDED, o.run(Command.MoveTask(task, targets.first().id)).status) }
        val counts = o.taskInterventions(task).valueOrNull()!!
        assertEquals(mapOf(Intervention.PAUSE to 1L, Intervention.RESUME to 1L, Intervention.TRANSFER to 1L),
            counts.filterValues { it != 0L })
        val file = dir.resolve("docs").resolve("interventions-${task.value.lowercase()}").toFile()
        assertFalse(file.readText().contains("секрет"))
        file.writeText("broken")
        assertEquals(DiagCode.STORAGE_CORRUPTED, o.taskInterventions(task).diagnostics.single().code)
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.Hold(task)).status)
        assertTrue(o.tasks.tasks.getValue(task).held)
        assertEquals("broken", file.readText())
    }

    @Test
    fun runningTurnCanBeStoppedAndContinued() {
        scenario = MockScenario.SLOW_OUTPUT
        val (o, runner) = boot()
        val t = o.addTask("долгая", "цель").valueOrNull()!!
        o.tick()
        val s = sessionsOf(o, t).last()
        val run = host.runIds().single()
        repeat(2) { runner.advance(run) }
        o.tick()
        assertTrue(o.live(s.id) != null, "живой вид хода")
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.SendToSession(s.id, "вопрос после хода")).status)
        val stop = o.run(Command.StopSession(s.id))
        assertEquals(OperationStatus.SUCCEEDED, stop.status, stop.diagnostics.toString())
        assertTrue(o.tasks.tasks.getValue(t).held)
        assertEquals(SessionState.CANCELLED, o.sessions.sessions.getValue(s.id).state)
        o.tick()
        assertTrue(o.tasks.tasks.getValue(t).held, "ожидающий вопрос не снимает ручную паузу")
        assertEquals(listOf("вопрос после хода"), o.queued(t).map { it.text })
        // После остановки — запрос: та же сессия провайдера, задача снова в плане и не удержана.
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.SendToSession(s.id, "продолжай короче")).status)
        assertTrue(!o.tasks.tasks.getValue(t).held)
        o.tick()
        val resumed = sessionsOf(o, t).last()
        assertEquals(DiagCode.STATE_CONFLICT, o.run(Command.StopSession(s.id)).diagnostics.single().code)
        assertFalse(o.tasks.tasks.getValue(t).held)
        assertFalse(o.sessions.sessions.getValue(resumed.id).terminal)
        assertTrue(o.lastContext(t)!!.sources.any { "продолжай короче" in it.content }, "очередь не подменяет явный запрос")
        assertFalse(o.lastContext(t)!!.sources.any { "вопрос после хода" in it.content }, "очередь ждёт нового ответа")
        assertEquals(OperationStatus.SUCCEEDED, o.run(Command.WithdrawQueuedMessage(resumed.id, QueuedMessages.revision(o.queued(t)), 0)).status)
        scenario = MockScenario.SUCCESS
        advance(o, runner, 3)
        assertEquals(s.provider, sessionsOf(o, t).last().provider)
        assertEquals(TaskState.DONE, o.tasks.tasks.getValue(t).state)
        val counts = boot().first.taskInterventions(t).valueOrNull()!!
        assertEquals(mapOf(Intervention.PAUSE to 1L, Intervention.QUEUE to 1L,
            Intervention.RESUME to 1L, Intervention.WITHDRAW to 1L), counts.filterValues { it != 0L })
    }

    /** Итоги ходов задачи (D-42) — в документе задачи: целиком и после перезапуска. */
    @Test
    fun turnMessagesSurviveRestart() {
        val (o, runner) = boot()
        val inherited = com.dpsmpx.dpai.core.measure.ChatTokens(8_000)
        val t = o.addTask("задача", "цель", earlierChatTokens = inherited).valueOrNull()!!
        advance(o, runner, 3)
        val first = o.turnMessages(t)
        assertEquals(1, first.size, first.toString())
        assertTrue(first.single().text.isNotBlank())
        assertEquals("COMPLETED", first.single().status)
        val work = o.chat(t).mapNotNull { it.work }.single()
        assertEquals(inherited + work.tokens, o.chatTokens(t))
        val (second, _) = boot()
        assertEquals(first, second.turnMessages(t), "итоги ходов пережили перезапуск")
        assertEquals(work, second.chat(t).mapNotNull { it.work }.single())
        val session = sessionsOf(second, t).single().id
        val result = cliTrials(Screens.chat(second.chat(t), session, clock.now()), "CLI").single()
        assertEquals(true, result.finished)
        assertEquals(TrialPoll.NONE, result.poll)
        assertEquals(o.chatTokens(t), second.chatTokens(t))
    }
}

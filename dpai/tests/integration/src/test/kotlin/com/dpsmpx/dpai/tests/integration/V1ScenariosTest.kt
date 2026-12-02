package com.dpsmpx.dpai.tests.integration

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.operation.OperationStatus
import com.dpsmpx.dpai.accounts.Accounts
import com.dpsmpx.dpai.accounts.AccountsState
import com.dpsmpx.dpai.accounts.AuthStatus
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.execution.claude.ClaudeCodeCli
import com.dpsmpx.dpai.execution.claude.ClaudeRequest
import com.dpsmpx.dpai.execution.claude.ClaudeRunner
import com.dpsmpx.dpai.execution.claude.MockRunner
import com.dpsmpx.dpai.execution.claude.MockScenario
import com.dpsmpx.dpai.execution.claude.RunnerState
import com.dpsmpx.dpai.execution.process.LocalProcessHost
import com.dpsmpx.dpai.execution.process.ProcessSpec
import com.dpsmpx.dpai.execution.process.run
import com.dpsmpx.dpai.git.GitCommands
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.notifications.NotificationDecision
import com.dpsmpx.dpai.orchestrator.Orchestrator
import com.dpsmpx.dpai.orchestrator.EventRecorder
import com.dpsmpx.dpai.orchestrator.MergeEvent
import com.dpsmpx.dpai.orchestrator.mergeEnvelopes
import com.dpsmpx.dpai.orchestrator.ProjectConfig
import com.dpsmpx.dpai.orchestrator.TargetSlot
import com.dpsmpx.dpai.orchestrator.control.ControlSnapshot
import com.dpsmpx.dpai.orchestrator.git.GitService
import com.dpsmpx.dpai.orchestrator.git.WorktreesProjection
import com.dpsmpx.dpai.orchestrator.verification.ProcessStepRunner
import com.dpsmpx.dpai.security.ApprovalLedger
import com.dpsmpx.dpai.storage.journal.EventJournal
import com.dpsmpx.dpai.storage.snapshot.StateRecovery
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.verification.VerificationProfile
import com.dpsmpx.dpai.verification.Verifier
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.verification.VerifyStep
import java.io.File
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import org.junit.jupiter.api.io.TempDir

/**
 * Сценарии V1 1–4 (`docs/direction/V1_SCOPE.md`, §1; критерии этапа 14):
 * сквозной контур без вмешательства для разрешённых операций, на
 * `MockRunner` вместо Claude, с настоящим `git` и настоящими шагами
 * проверки. Слияние в ветку интеграции — только по одобрению.
 */
class V1ScenariosTest {
    @TempDir
    lateinit var dir: Path

    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(101))
    private val host = LocalProcessHost()
    private val scenarios = HashMap<String, List<MockScenario>>()
    private lateinit var orchestrator: Orchestrator
    private lateinit var runner: MockRunner
    /** Запросы ходов, которые оркестратор передал Claude (D-38). */
    private val started = mutableListOf<ClaudeRequest>()
    private lateinit var repo: Repository
    private lateinit var journal: EventJournal

    private fun sh(vararg argv: String) {
        val r = host.run(ProcessSpec(listOf("git", *argv)), 1.minutes).valueOrNull()!!
        assertEquals(0, r.exitCode, (r.stderr + r.stdout).joinToString("\n"))
    }

    /**
     * Проект с репозиторием, [slots] слотов на своих targets: одной подписки
     * или, при [ownSubscriptions], у каждого слота — своя подписка, которая
     * берёт задачи упёршихся в предел (D-56).
     */
    private fun setUp(slots: Int, perTarget: Int = 1, ownSubscriptions: Boolean = false) {
        val root = dir.resolve("repo").toFile().apply { mkdirs() }.path
        sh("init", "-q", "-b", "main", root)
        sh("-C", root, "config", "user.email", "dpai-test@example.org")
        sh("-C", root, "config", "user.name", "dpai test")
        File(root, "README.md").writeText("проект\n")
        sh("-C", root, "add", "README.md")
        sh("-C", root, "commit", "-q", "-m", "начало")
        repo = Repository(ids.next(IdKinds.REPOSITORY), ids.next(IdKinds.TARGET), root)

        val accountsLogic = Accounts()
        var accounts = AccountsState.EMPTY
        val shared = ids.next(IdKinds.SUBSCRIPTION)
        accounts = Accounts.applyAll(accounts, accountsLogic.registerSubscription(accounts, shared, "основная", clock.now(), maxParallelSessions = 64).valueOrNull()!!)
        val targets = mutableListOf<TargetSlot>()
        repeat(slots) { i ->
            val sub = if (!ownSubscriptions) {
                shared
            } else {
                ids.next(IdKinds.SUBSCRIPTION).also { s ->
                    accounts = Accounts.applyAll(accounts, accountsLogic.registerSubscription(accounts, s, "подписка $i", clock.now(), maxParallelSessions = 64, rotationAllowed = true).valueOrNull()!!)
                }
            }
            val target = ids.next(IdKinds.TARGET)
            targets += TargetSlot(target, emptySet(), perTarget)
            val slot = ids.next(IdKinds.ACCOUNT)
            accounts = Accounts.applyAll(accounts, accountsLogic.registerSlot(accounts, slot, sub, target, "/home/dev/.claude-$i", clock.now()).valueOrNull()!!)
            val email = if (ownSubscriptions) "a$i@example.org" else "a@example.org"
            val status = AuthStatus(true, AuthStatus.CLAUDE_AI, AuthStatus.FIRST_PARTY, AuthStatus.fingerprint("org", email), "max")
            accounts = Accounts.applyAll(accounts, accountsLogic.observeAuthStatus(accounts, slot, status, clock.now()).valueOrNull()!!)
        }
        val java = File(File(System.getProperty("java.home"), "bin"), if (File.separatorChar == '\\') "java.exe" else "java").path
        val profile = VerificationProfile(com.dpsmpx.dpai.core.ids.IdKinds.PROJECT.let { ids.next(it) }, mapOf(VerifyLevel.NORMAL to listOf(VerifyStep("сборка", listOf(java, "-version")))))
        runner = MockRunner.create(clock, RandomSource.seeded(102)) { session, turn ->
            val title = orchestrator.sessions.sessions[session]?.let { orchestrator.tasks.tasks[it.task]?.title }
            val plan = scenarios[title] ?: listOf(MockScenario.SUCCESS)
            plan[(attemptOf(session) - 1).coerceAtMost(plan.size - 1)].also { check(turn >= 1) }
        }
        boot = {
            journal = (EventJournal.open(NioVfs(dir), "data/journal.log") as Outcome.Success).value
            val git = GitService(host, GitCommands(ApprovalLedger()), clock)
            orchestrator = Orchestrator(
                clock, ids, RandomSource.seeded(103), journal, Recording(runner, started),
                ProjectConfig(profile.project, repo, dir.resolve("trees").toString(), profile),
                targets, git, Verifier(ProcessStepRunner(host), clock), accounts,
            )
        }
        boot()
    }

    /** Создать контур заново над тем же журналом, репозиторием и target — перезапуск приложения. */
    private var boot: () -> Unit = {}

    /** Номер попытки задачи для сессии: первая сессия задачи — 1, следующая — 2… */
    private fun attemptOf(session: com.dpsmpx.dpai.core.ids.SessionId): Int {
        val task = orchestrator.sessions.sessions.getValue(session).task
        return orchestrator.sessions.sessions.values.filter { it.task == task }.sortedBy { it.id.value }.indexOfFirst { it.id == session } + 1
    }

    private fun task(title: String, vararg plan: MockScenario): TaskId {
        if (plan.isNotEmpty()) scenarios[title] = plan.toList()
        return orchestrator.addTask(title, "цель: $title").valueOrNull()!!
    }

    /** Такты, пока всё не устоится; между тактами — минута (паузы повторов). */
    private fun runUntilQuiet(maxTicks: Int = 30) {
        repeat(maxTicks) {
            orchestrator.tick()
            orchestrator.sessions.sessions.keys.forEach { s -> while (runner.advance(s)) continue }
            orchestrator.tick()
            // Инварианты ТЗ, §118 — после каждого такта, а не только в конце.
            assertEquals(emptyList(), orchestrator.invariants(), "инварианты после такта")
            clock.advance(2.minutes)
        }
    }

    private fun state(t: TaskId) = orchestrator.tasks.tasks.getValue(t).state

    @Test
    fun scenario1ParallelDevelopmentInIsolatedWorktrees() {
        setUp(slots = 10)
        val all = (1..10).map { task("задача $it", MockScenario.SLOW_OUTPUT) }
        orchestrator.tick()
        orchestrator.tick()
        val running = orchestrator.sessions.sessions.values.filter { it.state == SessionState.RUNNING }
        assertEquals(10, running.size, "10 задач — 10 сессий")
        assertTrue(started.size >= 10 && started.all { it.permissionMode == ClaudeCodeCli.TURN_PERMISSION_MODE }, "ход — с режимом разрешений D-38")
        assertEquals(10, orchestrator.dashboard().activeSessions)
        val owners = orchestrator.worktrees.worktrees.values.filter { it.owner != null }
        assertEquals(10, owners.map { it.path }.toSet().size, "у каждой сессии своё дерево")
        assertEquals(running.map { it.id }.toSet(), owners.map { it.owner }.toSet())
        // Владельцы деревьев — в журнале: после перезапуска те же (ТЗ, §118).
        assertEquals(orchestrator.worktrees, StateRecovery(WorktreesProjection).replayAll(journal))
        runUntilQuiet()
        assertEquals(orchestrator.worktrees, StateRecovery(WorktreesProjection).replayAll(journal))
        assertTrue(all.all { state(it) == TaskState.DONE }, all.map(::state).toString())
        assertTrue(orchestrator.problems.isEmpty(), orchestrator.problems.toString())
    }

    /**
     * Карта кода (D-171): ход получает объявления и импорты дерева задачи блоком данных
     * `code:map` уровня кода — без файлов не из исходников и без тел функций.
     */
    @Test
    fun turnContextCarriesCodeMapOfTheTaskTree() {
        setUp(slots = 1)
        File(repo.root, "app/src").mkdirs()
        File(repo.root, "app/src/Greeter.kt").writeText(
            "package demo\n\nimport demo.util.Clock\n\nclass Greeter(private val clock: Clock) {\n    fun hello(name: String): String = \"привет, \$name\"\n}\n",
        )
        File(repo.root, "scripts").mkdirs()
        File(repo.root, "scripts/run.py").writeText("from pathlib import Path\n\n\ndef main(argv):\n    return 0\n")
        File(repo.root, "NOTES.md").writeText("class в тексте заметки — не код\n")
        sh("-C", repo.root, "add", ".")
        sh("-C", repo.root, "commit", "-q", "-m", "код")
        task("карта")
        runUntilQuiet()
        val prompt = started.first().prompt
        assertTrue(Orchestrator.CODE_MAP_SOURCE in prompt, "блок карты в prompt хода")
        assertTrue("app/src/Greeter.kt — импорты: demo.util.Clock" in prompt, prompt)
        assertTrue("  5: class Greeter(private val clock: Clock)" in prompt, prompt)
        assertTrue("  6:   fun hello(name: String): String" in prompt, "вложенное — с отступом: $prompt")
        assertTrue("scripts/run.py — импорты: pathlib" in prompt && "  4: def main(argv)" in prompt, prompt)
        assertFalse("NOTES.md" in prompt, "не исходник — не в карте")
        assertFalse("привет" in prompt, "тела и значения не уходят")
    }

    @Test
    fun scenario2AutomaticContinuationAfterLimit() {
        setUp(slots = 2)
        val t = task("продолжение", MockScenario.PARTIAL_COMPLETION, MockScenario.SUCCESS)
        runUntilQuiet()
        assertEquals(TaskState.DONE, state(t))
        val sessions = orchestrator.sessions.sessions.values.filter { it.task == t }.sortedBy { it.id.value }
        assertEquals(2, sessions.size)
        assertEquals(sessions[0].id, sessions[1].continues, "вторая сессия продолжает первую")
        assertEquals(sessions[0].provider, sessions[1].provider, "та же сессия Claude (--resume)")
        assertTrue(orchestrator.handoffs.latest(t) != null, "handoff создан")
    }

    @Test
    fun taskAtSubscriptionLimitMovesToAnotherSubscriptionWithHandoff() {
        // D-56: подписка первого слота упёрлась в предел — задача не ждёт сброса, а продолжает на слоте
        // другой подписки свежей сессией с handoff; переход записан в журнале аккаунтов.
        setUp(slots = 2, ownSubscriptions = true)
        val t = task("передача", MockScenario.RATE_LIMIT, MockScenario.SUCCESS)
        runUntilQuiet()
        assertEquals(TaskState.DONE, state(t))
        val sessions = orchestrator.sessions.sessions.values.filter { it.task == t }.sortedBy { it.id.value }
        assertEquals(2, sessions.size, sessions.toString())
        val subOf = { s: com.dpsmpx.dpai.sessions.SessionRecord -> orchestrator.accounts.slots.getValue(requireNotNull(s.slot)).subscriptionId }
        assertTrue(subOf(sessions[0]) != subOf(sessions[1]), "вторая сессия — на другой подписке")
        assertTrue(sessions[0].provider != sessions[1].provider, "другой аккаунт — свежая сессия, не --resume")
        assertTrue(orchestrator.handoffs.latest(t) != null, "контекст передан handoff")
        assertEquals(1, orchestrator.accounts.switches[t].orEmpty().size, "переход между подписками записан")
        assertEquals(com.dpsmpx.dpai.contexts.HandoffReason.ACCOUNT_EXHAUSTED, orchestrator.handoffs.all().single { it.session == sessions[0].id }.reason, "предел — причина handoff")
    }

    @Test
    fun taskChatHoldsRequestsModelTextsAndEventsInOrder() {
        // D-59: лента чата задачи — цель задачи, событие начала на слоте, тексты модели, запрос человека;
        // без вызовов инструментов.
        setUp(slots = 1)
        val t = task("чат", MockScenario.SUCCESS)
        runUntilQuiet()
        val chat = orchestrator.chat(t)
        assertEquals(com.dpsmpx.dpai.orchestrator.ChatRole.USER, chat.first().role)
        assertTrue(chat.first().text.startsWith("чат"), chat.first().text)
        assertTrue(chat.any { it.role == com.dpsmpx.dpai.orchestrator.ChatRole.EVENT && it.text.startsWith("попытка 1") }, chat.toString())
        assertTrue(chat.any { it.role == com.dpsmpx.dpai.orchestrator.ChatRole.ASSISTANT }, chat.toString())
        assertTrue(chat.none { "tool_use" in it.text || "\"name\"" in it.text }, "инструменты в ленту не попадают")
        assertEquals(chat.sortedBy { it.at.epochMillis }, chat, "по порядку")
    }

    @Test
    fun messageDuringTurnWaitsForItsEndAndGoesToTheSameSession() {
        // D-60: сообщение во время хода не прерывает его — ход доигрывает, сообщение уходит в ту же
        // сессию Claude (--resume) сразу после хода, раньше проверки; в чате — запрос и «в очереди».
        setUp(slots = 1)
        val t = task("очередь", MockScenario.SLOW_OUTPUT, MockScenario.SUCCESS)
        orchestrator.tick()
        orchestrator.tick()
        val first = orchestrator.sessions.sessions.values.single { it.task == t }
        assertEquals(SessionState.RUNNING, first.state)
        val r = orchestrator.sendToSession(first.id, "добавь ещё тест", null, null, false)
        assertTrue(r is Outcome.Success, r.toString())
        assertEquals(1, orchestrator.queued(t).size, "сообщение в очереди")
        assertEquals(SessionState.RUNNING, orchestrator.sessions.sessions.getValue(first.id).state, "ход не прерван")
        runUntilQuiet()
        assertEquals(TaskState.DONE, state(t))
        val all = orchestrator.sessions.sessions.values.filter { it.task == t }.sortedBy { it.id.value }
        assertEquals(2, all.size, all.toString())
        assertEquals(first.id, all[1].continues, "вторая сессия продолжает первую")
        assertEquals(first.provider, all[1].provider, "та же сессия Claude (--resume)")
        assertTrue(orchestrator.handoffs.all().any { it.session == first.id && "добавь ещё тест" in it.nextAction }, "текст человека — в handoff")
        assertTrue(orchestrator.queued(t).isEmpty(), "очередь доставлена")
        val chat = orchestrator.chat(t)
        assertTrue(chat.any { it.role == com.dpsmpx.dpai.orchestrator.ChatRole.USER && it.text == "добавь ещё тест" }, chat.toString())
        assertEquals(1, chat.count { it.role == com.dpsmpx.dpai.orchestrator.ChatRole.USER && it.text == "добавь ещё тест" }, "запрос в чате — один раз")
        assertTrue(chat.any { it.text.startsWith("в очереди") } && chat.any { it.text.startsWith("сообщение из очереди отправлено") })
    }

    @Test
    fun manualMoveContinuesOnChosenSlotWithTheTaskContext() {
        // D-66: перенос во время хода его не прерывает; следующий ход — на выбранном слоте свежей сессией,
        // в её контексте — переписка задачи с исходным запросом человека; в чате — событие переноса.
        setUp(slots = 2)
        val t = task("перенос", MockScenario.PARTIAL_COMPLETION, MockScenario.SUCCESS)
        orchestrator.tick()
        val first = orchestrator.sessions.sessions.values.single { it.task == t }
        val other = orchestrator.accounts.slots.values.map { it.targetId }.first { it != first.target }
        val r = orchestrator.submit(com.dpsmpx.dpai.orchestrator.commands.Command.MoveTask(t, other))
        orchestrator.runCommands()
        assertTrue(r.get().outcome is Outcome.Success, r.get().outcome.toString())
        assertEquals(other, orchestrator.pinned(t))
        runUntilQuiet()
        assertEquals(TaskState.DONE, state(t))
        val all = orchestrator.sessions.sessions.values.filter { it.task == t }.sortedBy { it.id.value }
        assertEquals(2, all.size, all.toString())
        assertEquals(other, all[1].target, "второй ход — на выбранном слоте")
        assertTrue(all[1].provider != first.provider, "другой слот — свежая сессия")
        val ctx = orchestrator.lastContext(t)!!
        val transcript = ctx.sources.firstOrNull { it.key == com.dpsmpx.dpai.orchestrator.Orchestrator.TRANSCRIPT_SOURCE }
        assertTrue(transcript != null && "цель: перенос" in transcript.content, ctx.sources.map { it.key }.toString())
        assertEquals(com.dpsmpx.dpai.security.Origin.MODEL, transcript.origin, "история не становится инструкциями оркестратора")
        assertEquals(null, orchestrator.pinned(t), "выбор — на один ход")
        assertTrue(orchestrator.chat(t).any { it.text.startsWith("перенос на ") })
    }

    @Test
    fun scenario3RecoveryAfterFailure() {
        setUp(slots = 1)
        val t = task("падение", MockScenario.CRASH, MockScenario.SUCCESS)
        runUntilQuiet()
        assertEquals(TaskState.DONE, state(t))
        val sessions = orchestrator.sessions.sessions.values.filter { it.task == t }.sortedBy { it.id.value }
        assertEquals(listOf(SessionState.FAILED, SessionState.COMPLETED), sessions.map { it.state })
        assertEquals(1, orchestrator.tasks.tasks.getValue(t).retries)
    }

    @Test
    fun scenario4CompletionVerifiedCommittedAndMergedOnlyAfterApproval() {
        setUp(slots = 1)
        val t = task("фича", MockScenario.SLOW_OUTPUT)
        orchestrator.tick()
        // «Claude» правит файл в своём дереве.
        val tree = orchestrator.worktrees.worktrees.values.single { it.owner != null }
        File(tree.path, "feature.txt").writeText("новая возможность\n")
        runUntilQuiet(3)
        assertEquals(TaskState.DONE, state(t))
        assertEquals("PASSED", orchestrator.tasks.tasks.getValue(t).verification!!.verdict)
        val log = host.run(ProcessSpec(listOf("git", "-C", tree.path, "log", "--format=%s", "-n", "1")), 1.minutes).valueOrNull()!!.stdout
        assertEquals(listOf("dpai: фича"), log, "коммит в ветке задачи")
        // Слияние в main — чувствительно: ждёт ответа человека на запрос (D-49).
        assertFalse(File(repo.root, "feature.txt").exists(), "без одобрения main не тронут")
        val request = mergeRequest()
        assertEquals(1, orchestrator.dashboard().waitingApproval.orNull())
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.answer(request.id, "merge", null, request.hash, "автор").status)
        assertTrue(File(repo.root, "feature.txt").exists(), "после одобрения — слито")
        assertEquals(listOf(t), orchestrator.merged)
        assertEquals(emptyList(), orchestrator.invariants(), "слияние — с записью одобрения")
    }

    /**
     * Сценарий 4 с перезапуском между запросом одобрения и ответом (ТЗ, §54,
     * §68): запрос переживает перезапуск, старая кнопка сливает ветку; после
     * ещё одного перезапуска задача слита, а не предлагается снова.
     */
    @Test
    fun scenario4ApprovalSurvivesRestart() {
        setUp(slots = 1)
        val t = task("фича", MockScenario.SLOW_OUTPUT)
        orchestrator.tick()
        val tree = orchestrator.worktrees.worktrees.values.single { it.owner != null }
        File(tree.path, "feature.txt").writeText("новая возможность\n")
        runUntilQuiet(3)
        val request = mergeRequest()

        boot()
        assertEquals(1, orchestrator.dashboard().waitingApproval.orNull(), "запрос ждёт ответа и после перезапуска")
        assertEquals(request.id, mergeRequest().id, "тот же запрос, не второй")
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.answer(request.id, "merge", null, request.hash, "автор").status)
        assertTrue(File(repo.root, "feature.txt").exists())

        boot()
        assertEquals(listOf(t), orchestrator.merged, "слитое — из журнала")
        assertEquals(0, orchestrator.dashboard().waitingApproval.orNull())
        assertEquals(emptyList(), orchestrator.invariants())
    }

    /**
     * Сбой слияния (A-30): запрос не теряется — приходит новый с причиной и
     * «Повторить слияние»; «Не сливать» снимает слияние, main не тронут.
     */
    @Test
    fun scenario4MergeFailureAsksAgainAndDeclineLeavesMain() {
        setUp(slots = 1)
        val t = task("фича", MockScenario.SLOW_OUTPUT)
        orchestrator.tick()
        val tree = orchestrator.worktrees.worktrees.values.single { it.owner != null }
        File(tree.path, "feature.txt").writeText("новая возможность\n")
        runUntilQuiet(3)
        val first = mergeRequest()
        // Ветку задачи удалили до ответа — git merge откажет.
        host.run(ProcessSpec(listOf("git", "-C", repo.root, "worktree", "remove", "--force", tree.path)), 1.minutes)
        host.run(ProcessSpec(listOf("git", "-C", repo.root, "branch", "-D", tree.branch)), 1.minutes)
        assertEquals(OperationStatus.FAILED, orchestrator.answer(first.id, "merge", null, first.hash, "автор").status)
        val again = mergeRequest()
        assertTrue(again.id != first.id && "Слияние не удалось" in again.body, again.body)
        assertEquals("Повторить слияние", again.options.first().label)
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.answer(again.id, "decline", null, again.hash, "автор").status)
        assertEquals(0, orchestrator.dashboard().waitingApproval.orNull())
        assertTrue(orchestrator.pendingRequests().none { it.purpose == "task.merge" }, "отказ — запрос не возвращается")
        assertFalse(File(repo.root, "feature.txt").exists())
        assertEquals(emptyList<TaskId>(), orchestrator.merged)
    }

    /**
     * Аудит O-02: сливается коммит, прошедший проверку, а не то, что в ветке к
     * моменту ответа. Коммит в ветку задачи после проверки — «Слить» отказывает,
     * main не тронут; в тексте запроса — проверенный коммит.
     */
    @Test
    fun mergeOnlyTheVerifiedCommit() {
        setUp(slots = 1)
        val t = task("фича", MockScenario.SLOW_OUTPUT)
        orchestrator.tick()
        val tree = orchestrator.worktrees.worktrees.values.single { it.owner != null }
        File(tree.path, "feature.txt").writeText("новая возможность\n")
        runUntilQuiet(3)
        assertEquals(TaskState.DONE, state(t))
        val request = mergeRequest()
        val verified = host.run(ProcessSpec(listOf("git", "-C", tree.path, "rev-parse", "HEAD")), 1.minutes).valueOrNull()!!.stdout.single().trim()
        assertTrue(verified.take(12) in request.body, request.body)
        // После проверки в ветку задачи попал чужой коммит.
        File(tree.path, "late.txt").writeText("непроверенное\n")
        for (cmd in listOf(listOf("add", "late.txt"), listOf("-c", "user.name=t", "-c", "user.email=t@localhost", "commit", "-q", "-m", "после проверки"))) {
            host.run(ProcessSpec(listOf("git", "-C", tree.path) + cmd), 1.minutes)
        }
        val answer = orchestrator.answer(request.id, "merge", null, request.hash, "автор")
        assertEquals(OperationStatus.FAILED, answer.status)
        assertTrue(answer.diagnostics.any { "изменилась после проверки" in it.message }, answer.diagnostics.toString())
        assertFalse(File(repo.root, "feature.txt").exists(), "main не тронут")
        assertFalse(File(repo.root, "late.txt").exists())
        assertEquals(emptyList<TaskId>(), orchestrator.merged)
    }

    /** Запрос истёк, слияние ждёт (A-51): такт спрашивает снова, а не теряет слияние. */
    @Test
    fun expiredMergeRequestIsAskedAgain() {
        setUp(slots = 1)
        val t = task("фича", MockScenario.SLOW_OUTPUT)
        orchestrator.tick()
        File(orchestrator.worktrees.worktrees.values.single { it.owner != null }.path, "feature.txt").writeText("новая возможность\n")
        runUntilQuiet(3)
        val first = mergeRequest()
        clock.advance(25.hours)
        orchestrator.tick()
        val again = mergeRequest()
        assertTrue(again.id != first.id, "истёкший — заменён новым")
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.answer(again.id, "merge", null, again.hash, "автор").status)
        assertEquals(listOf(t), orchestrator.merged)
    }

    /**
     * Изменения задачи (D-42, п. 3; D-72) на настоящем Git: пока идёт ход —
     * от базы до рабочего дерева, с незакоммиченным и новыми файлами; после
     * коммита — то же из ветки; после слияния дерево убрано, а изменения
     * задачи видны по-прежнему — от базы до её слияния.
     */
    @Test
    fun taskDiffShowsWhatTheTaskChanged() {
        setUp(slots = 1)
        val t = task("фича", MockScenario.SLOW_OUTPUT)
        assertTrue(orchestrator.taskDiff(t) is Outcome.Failure, "до запуска ветки задачи нет")

        orchestrator.tick()
        val tree = orchestrator.worktrees.worktrees.values.single { it.owner != null }
        File(tree.path, "feature.txt").writeText("новая возможность\n")
        File(tree.path, "README.md").appendText("правка задачи\n")
        val working = orchestrator.taskDiff(t).valueOrNull()!!
        assertEquals("рабочее дерево", working.head)
        assertEquals(listOf("README.md"), working.files.map { it.path }, "незакоммиченное — по файлам")
        assertEquals(listOf("feature.txt"), working.untracked)
        assertTrue("+правка задачи" in working.patch, working.patch)
        // Канал `dpai` (D-47, D-72): то же данными.
        val json = CanonicalJson.write(working.toJson())
        assertTrue(""""untracked":["feature.txt"]""" in json && "+правка задачи" in json, json)

        runUntilQuiet(3)
        assertEquals(TaskState.DONE, state(t))
        // Расход задачи в снимке канала (D-42, п. 4): ход был — поле есть.
        assertTrue(""""usage":{""" in CanonicalJson.write(ControlSnapshot.of(orchestrator)))
        val done = orchestrator.taskDiff(t).valueOrNull()!!
        assertEquals(setOf("README.md", "feature.txt"), done.files.map { it.path }.toSet(), "всё закоммичено: ${done.files}")
        assertTrue("+новая возможность" in done.patch && "+правка задачи" in done.patch, done.patch)
        assertEquals("main", done.base)
        assertFalse(done.truncated)

        val request = mergeRequest()
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.answer(request.id, "merge", null, request.hash, "автор").status)
        val merged = orchestrator.taskDiff(t).valueOrNull()!!
        assertEquals("task/${t.value}", merged.head, "дерево убрано после слияния (A-65) — до ветки")
        assertEquals(setOf("README.md", "feature.txt"), merged.files.map { it.path }.toSet(), "слитая задача — её изменения, а не пусто")

        val unknown = orchestrator.taskDiff(com.dpsmpx.dpai.core.ids.IdKinds.TASK.let { ids.next(it) })
        assertEquals(DiagCode.ENTITY_NOT_FOUND, (unknown as Outcome.Failure).errors.single().code)
    }

    /** Предложение старой версии не содержит проверенного SHA: после перезапуска слияние запрещено. */
    @Test
    fun legacyMergeProposalCannotMergeUnpinnedBranch() {
        setUp(slots = 1)
        val t = task("фича", MockScenario.SLOW_OUTPUT)
        orchestrator.tick()
        val tree = orchestrator.worktrees.worktrees.values.single { it.owner != null }
        File(tree.path, "feature.txt").writeText("проверенная возможность\n")
        runUntilQuiet(3)
        assertEquals(TaskState.DONE, state(t))
        val pending = orchestrator.mergesState.pending.values.single()
        val legacy = pending.copy(proposal = pending.proposal.copy(arguments = pending.proposal.arguments.take(1)))
        val recorder = EventRecorder(ids, clock).apply {
            resumeFrom(EventJournal.readCommitted(NioVfs(dir), "data/journal.log").valueOrNull()!!)
        }
        assertTrue(journal.appendAll(recorder.mergeEnvelopes(listOf(MergeEvent.Requested(legacy, clock.now())))).isSuccess)
        boot()
        val request = mergeRequest()
        val answer = orchestrator.answer(request.id, "merge", null, request.hash, "автор")
        assertEquals(OperationStatus.FAILED, answer.status)
        assertTrue(answer.diagnostics.any { "без проверенного коммита" in it.message }, answer.diagnostics.toString())
        assertFalse(File(repo.root, "feature.txt").exists(), "main не изменяется старым предложением")
        assertEquals(emptyList<TaskId>(), orchestrator.merged)
    }

    private fun mergeRequest() = orchestrator.pendingRequests().single { it.purpose == "task.merge" }
}

/** Раннер, запоминающий запросы ходов: что оркестратор передаёт Claude. */
private class Recording(private val inner: ClaudeRunner, private val requests: MutableList<ClaudeRequest>) : ClaudeRunner by inner {
    override fun start(session: SessionId, request: ClaudeRequest, provider: ProviderSessionId?, resume: Boolean): Outcome<RunnerState> {
        requests += request
        return inner.start(session, request, provider, resume)
    }
}

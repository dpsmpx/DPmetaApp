package com.dpsmpx.dpai.tests.integration

import com.dpsmpx.dpai.accounts.Accounts
import com.dpsmpx.dpai.accounts.AccountsState
import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.AiBackend
import com.dpsmpx.dpai.accounts.AuthStatus
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.operation.OperationStatus
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.execution.agent.AgentClient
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
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.orchestrator.Intervention
import com.dpsmpx.dpai.orchestrator.taskInterventions
import com.dpsmpx.dpai.orchestrator.recordEditorChange
import com.dpsmpx.dpai.orchestrator.Orchestrator
import com.dpsmpx.dpai.orchestrator.ProjectConfig
import com.dpsmpx.dpai.orchestrator.TargetSlot
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import com.dpsmpx.dpai.orchestrator.control.ControlSnapshot
import com.dpsmpx.dpai.orchestrator.git.GitService
import com.dpsmpx.dpai.orchestrator.review.Review
import com.dpsmpx.dpai.orchestrator.verification.ProcessStepRunner
import com.dpsmpx.dpai.security.ApprovalLedger
import com.dpsmpx.dpai.storage.journal.EventJournal
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.tasks.FindingSeverity
import com.dpsmpx.dpai.tasks.ReviewRole
import com.dpsmpx.dpai.tasks.ReviewVerdict
import com.dpsmpx.dpai.tasks.TaskClass
import com.dpsmpx.dpai.tasks.TaskPolicy
import com.dpsmpx.dpai.ui.cliTaskTrials
import com.dpsmpx.dpai.ui.taskChat
import com.dpsmpx.dpai.verification.VerificationProfile
import com.dpsmpx.dpai.verification.Verifier
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.verification.VerifyStep
import java.io.File
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import org.junit.jupiter.api.io.TempDir

/**
 * Ревью задачи (D-73) сквозь контур: настоящий `git` и шаги проверки,
 * `MockRunner` вместо Claude. Роли — отдельными сессиями после проверки и
 * коммита, по одной за раз; блокирующее — повтор с выжимкой; без итога —
 * повтор, затем запрос человеку; перезапуск во время ревью ревью не теряет.
 */
class ReviewFlowTest {
    @TempDir
    lateinit var dir: Path

    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(159))
    private val host = LocalProcessHost()
    private lateinit var orchestrator: Orchestrator
    private lateinit var runner: MockRunner
    private lateinit var repo: Repository
    private val started = mutableListOf<Pair<SessionId, ClaudeRequest>>()

    /** Сценарии работы задачи по попыткам и ответы ревью по ролям — по порядку запусков. */
    private val work = ArrayDeque<MockScenario>()
    private val reviews = HashMap<String, ArrayDeque<MockScenario>>()
    private var boot: () -> Unit = {}
    private var beforeStart: (SessionId, ClaudeRequest) -> Unit = { _, _ -> }

    private fun sh(vararg argv: String) {
        val r = host.run(ProcessSpec(listOf("git", *argv)), 1.minutes).valueOrNull()!!
        assertEquals(0, r.exitCode, (r.stderr + r.stdout).joinToString("\n"))
    }

    /** [codex] — ещё слот Codex с входом аккаунтом (D-100); переход разрешён, как у подписок приложения (D-56). */
    private fun setUp(codex: Boolean = false, admission: AiAdmission = AiAdmission(), apiProject: Boolean = false,
        recordPreparation: Boolean = false, documentDisk: com.dpsmpx.dpai.storage.vfs.Vfs = NioVfs(dir),
        integrationDocuments: Boolean = false, verificationCommand: List<String>? = null, economy: com.dpsmpx.dpai.tasks.TaskEconomy = com.dpsmpx.dpai.tasks.TaskEconomy.DEFAULT) {
        val root = dir.resolve("repo").toFile().apply { mkdirs() }.path
        sh("init", "-q", "-b", "main", root)
        sh("-C", root, "config", "user.email", "dpai-test@example.org")
        sh("-C", root, "config", "user.name", "dpai test")
        File(root, "README.md").writeText("проект\n")
        sh("-C", root, "add", "README.md")
        sh("-C", root, "commit", "-q", "-m", "начало")
        repo = Repository(ids.next(IdKinds.REPOSITORY), ids.next(IdKinds.TARGET), root)
        val logic = Accounts()
        var accounts = AccountsState.EMPTY
        val sub = ids.next(IdKinds.SUBSCRIPTION)
        accounts = Accounts.applyAll(accounts, logic.registerSubscription(accounts, sub, "основная", clock.now(), maxParallelSessions = 8).valueOrNull()!!)
        val target = if (apiProject) repo.target else ids.next(IdKinds.TARGET)
        val slot = ids.next(IdKinds.ACCOUNT)
        accounts = Accounts.applyAll(accounts, logic.registerSlot(accounts, slot, sub, target, "/home/dev/.claude-0", clock.now()).valueOrNull()!!)
        val status = AuthStatus(true, AuthStatus.CLAUDE_AI, AuthStatus.FIRST_PARTY, AuthStatus.fingerprint("org", "a@example.org"), "max")
        accounts = Accounts.applyAll(accounts, logic.observeAuthStatus(accounts, slot, status, clock.now()).valueOrNull()!!)
        if (codex) {
            val cs = ids.next(IdKinds.SUBSCRIPTION)
            accounts = Accounts.applyAll(accounts, logic.registerSubscription(accounts, cs, "Codex", clock.now(), maxParallelSessions = 8, rotationAllowed = true, executor = Executor.CODEX).valueOrNull()!!)
            val c = ids.next(IdKinds.ACCOUNT)
            accounts = Accounts.applyAll(accounts, logic.registerSlot(accounts, c, cs, target, "/home/dev/.codex-0", clock.now()).valueOrNull()!!)
            accounts = Accounts.applyAll(accounts, logic.observeAuthStatus(accounts, c, AuthStatus(true, AuthStatus.CHATGPT, null, null, null), clock.now()).valueOrNull()!!)
        }
        val java = File(File(System.getProperty("java.home"), "bin"), if (File.separatorChar == '\\') "java.exe" else "java").path
        val profile = VerificationProfile(ids.next(IdKinds.PROJECT), mapOf(VerifyLevel.NORMAL to listOf(VerifyStep("сборка", verificationCommand ?: listOf(java, "-version")))))
        runner = MockRunner.create(clock, RandomSource.seeded(160)) { session, _ ->
            val role = orchestrator.sessions.sessions[session]?.review
            if (role == null) work.removeFirstOrNull() ?: MockScenario.SUCCESS else reviews[role]?.removeFirstOrNull() ?: MockScenario.REVIEW_PASS
        }
        val accountsAtStart = accounts
        boot = {
            val journal = (EventJournal.open(NioVfs(dir), "data/journal.log") as Outcome.Success).value
            orchestrator = Orchestrator(
                clock, ids, RandomSource.seeded(161), journal, ReviewRecording(runner, started) { session, request -> beforeStart(session, request) },
                ProjectConfig(profile.project, repo, dir.resolve("trees").toString(), profile,
                    chatArtifactRevision = if (recordPreparation) { _, _, _ -> "revision" } else null, economy = economy),
                listOf(TargetSlot(target, emptySet(), 2)), GitService(host, GitCommands(ApprovalLedger()), clock), Verifier(ProcessStepRunner(host), clock), accountsAtStart,
                aiAdmission = admission,
                documents = if (apiProject || integrationDocuments) com.dpsmpx.dpai.storage.document.DocumentStore(documentDisk, "documents") else null,
            )
        }
        boot()
    }

    /** Задача с ревью; «Claude» её первой попытки правит файл в своём дереве. */
    private fun reviewedTask(vararg roles: ReviewRole, reviewer: Executor? = null, model: String? = null): TaskId {
        val t = orchestrator.addTask("фича", "цель: фича", policy = TaskPolicy(retryBackoff = 0.minutes, reviews = roles.toSet(), reviewExecutor = reviewer, model = model)).valueOrNull()!!
        orchestrator.tick()
        val tree = orchestrator.worktrees.worktrees.values.single { it.owner != null }
        File(tree.path, "feature.txt").writeText("новая возможность\n")
        return t
    }

    private fun runUntilQuiet(maxTicks: Int = 12) {
        repeat(maxTicks) {
            orchestrator.tick()
            orchestrator.sessions.sessions.keys.forEach { s -> while (runner.advance(s)) continue }
            orchestrator.tick()
            assertEquals(emptyList(), orchestrator.invariants(), "инварианты после такта")
            clock.advance(2.minutes)
        }
    }

    private fun task(t: TaskId) = orchestrator.tasks.tasks.getValue(t)

    /** Команда, как с экрана (D-42): через очередь контура. */
    private fun Orchestrator.run(c: Command) = submit(c).also { runCommands() }.get()

    private fun reviewRequests() = started.filter { (s, _) -> orchestrator.sessions.sessions[s]?.review != null }

    private class PowerLoss : Error()

    @Test fun interruptedPauseBeforeCheckpoint() = checkPauseRestart(afterSync = false)
    @Test fun interruptedPauseAfterCheckpoint() = checkPauseRestart(afterSync = true)

    private fun checkPauseRestart(afterSync: Boolean) {
        var interrupt = false
        var refuse = false
        var checkpoints = 0
        val disk = NioVfs(dir)
        val fault = object : com.dpsmpx.dpai.storage.vfs.Vfs by disk {
            private var writing = false
            override fun write(path: String, bytes: ByteArray) {
                if (path.startsWith("documents/handoff-")) {
                    if (interrupt && !afterSync) throw PowerLoss()
                    if (refuse) throw java.io.IOException("no space")
                    writing = true
                }
                disk.write(path, bytes)
            }

            override fun fsyncDir(dir: String) {
                disk.fsyncDir(dir)
                if (writing) {
                    writing = false
                    checkpoints++
                    if (interrupt && afterSync) throw PowerLoss()
                }
            }
        }
        fun restart() {
            // Новый клиент и оркестратор, прежний target с рабочим процессом соседа.
            runner = MockRunner.create(clock, RandomSource.seeded(162), runner.host) { _, _ -> MockScenario.SUCCESS }
            boot()
            orchestrator.recover { AgentClient(runner.host, listOf("dpai"), null, "target mock") }
        }
        setUp(codex = true, apiProject = true, documentDisk = fault)
        work += MockScenario.SLOW_OUTPUT
        work += MockScenario.SLOW_OUTPUT
        val left = assertNotNull(orchestrator.addTask("first", "left", scope = setOf("left")).valueOrNull())
        val right = assertNotNull(orchestrator.addTask("second", "right", scope = setOf("right"),
            policy = TaskPolicy(executor = Executor.CODEX)).valueOrNull())
        orchestrator.tick()
        val a = assertNotNull(orchestrator.taskWorktree(left))
        val b = assertNotNull(orchestrator.taskWorktree(right))
        assertTrue(a.path != b.path)
        val session = assertNotNull(a.owner)
        val peer = assertNotNull(b.owner)
        orchestrator.recordEditorChange(left, a.id) // дерево занято
        assertNull(orchestrator.taskInterventions(left).valueOrNull())
        File(a.path, "left").appendText("once")
        File(b.path, "right").appendText("once")
        runner.advance(session)
        runner.advance(peer)
        orchestrator.tick()
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.run(Command.SendToSession(session, "queued-after-pause")).status)
        interrupt = true
        kotlin.test.assertFailsWith<PowerLoss> { orchestrator.run(Command.StopSession(session)) }
        interrupt = false
        repeat(2) {
            restart()
            orchestrator.tick()
            assertTrue(task(left).held)
            assertEquals(listOf("queued-after-pause"), orchestrator.queued(left).map { it.text })
            assertEquals(com.dpsmpx.dpai.contexts.HandoffReason.PAUSED, orchestrator.handoffs.latest(left)?.reason)
            assertEquals(1, checkpoints, "контрольная точка записана ровно один раз")
            val restored = assertNotNull(orchestrator.taskWorktree(left))
            assertEquals(a.id, restored.id)
            assertNull(restored.owner)
            assertEquals(peer, orchestrator.taskWorktree(right)?.owner)
            assertEquals(2, started.size)
            assertEquals(emptyList(), orchestrator.invariants())
        }
        orchestrator.recordEditorChange(left, b.id) // чужое дерево
        File(a.path, "left").appendText(" manual")
        orchestrator.recordEditorChange(left, a.id)
        refuse = true
        val rejected = orchestrator.run(Command.SendToSession(session, "rejected-request"))
        assertEquals(DiagCode.STORAGE_IO_FAILED, rejected.diagnostics.single().code)
        assertTrue(task(left).held)
        assertEquals(listOf("queued-after-pause"), orchestrator.queued(left).map { it.text })
        refuse = false
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.run(Command.SendToSession(session, "resume-checkpoint")).status)
        restart()
        assertEquals(mapOf(Intervention.FILE_EDIT to 1L, Intervention.QUEUE to 1L, Intervention.RESUME to 1L),
            orchestrator.taskInterventions(left).valueOrNull()!!.filterValues { it != 0L })
        assertNull(orchestrator.taskInterventions(right).valueOrNull())
        assertEquals("запрос пользователя: resume-checkpoint", orchestrator.handoffs.latest(left)?.nextAction)
        runUntilQuiet()
        assertEquals(TaskState.DONE, task(left).state)
        assertEquals(TaskState.DONE, task(right).state)
        assertEquals("once manual", File(a.path, "left").readText())
        assertEquals("once", File(b.path, "right").readText())
        assertEquals(1, started.count { it.first == peer })
        assertEquals(4, started.size, "два исходных хода, продолжение и одно сообщение из очереди")
        assertTrue("resume-checkpoint" in started[2].second.prompt)
        assertTrue("queued-after-pause" !in started[2].second.prompt)
        assertTrue("queued-after-pause" in started[3].second.prompt)
        assertTrue(started.none { "rejected-request" in it.second.prompt })
        val comparisons = cliTaskTrials(taskChat(orchestrator, left, session, clock.now()))
        assertEquals(listOf("resume-checkpoint", "queued-after-pause"), comparisons.takeLast(2).map { it.prompt })
        assertTrue(comparisons.none { "rejected-request" in it.prompt })
        assertTrue(orchestrator.queued(left).isEmpty())
    }

    @Test
    fun planStepStartsFromIntegratedPredecessor() {
        setUp(integrationDocuments = true)
        work += MockScenario.SLOW_OUTPUT
        val plan = Command.AddTaskPlan(
            orchestrator.projectConfig.project,
            Command.AddTask("План", "Дополнить справку и проверить"),
            listOf(TaskPlan.Step("guide", "Обновить справку", setOf("README.md"), emptySet()),
                TaskPlan.Step("check", "Проверить новую справку", setOf("test.md"), setOf("guide"))),
            "plan-with-integration",
        )
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.run(plan).status)
        val first = orchestrator.tasks.tasks.values.single { it.title == "Обновить справку" }.id
        val second = orchestrator.tasks.tasks.values.single { it.title == "Проверить новую справку" }.id
        orchestrator.tick()
        assertEquals(TaskState.RUNNING, task(first).state)
        File(assertNotNull(orchestrator.taskWorktree(first)).path, "README.md").appendText("обновлено\n")
        runUntilQuiet()
        assertEquals(TaskState.DONE, task(first).state)
        assertTrue(orchestrator.sessions.sessions.values.none { it.task == second },
            "второй шаг запустился до слияния: ${orchestrator.mergesState.commits[first]}, ${orchestrator.problems.map { it.message }}")
        assertTrue(orchestrator.waitingReason(second)?.contains("Обновить справку") == true)
        assertEquals("проект\n", File(repo.root, "README.md").readText())

        val request = orchestrator.pendingRequests().single { it.purpose == "task.merge" && it.task == first }
        val merged = orchestrator.answer(request.id, "merge", null, request.hash, "автор")
        assertEquals(OperationStatus.SUCCEEDED, merged.status, merged.diagnostics.toString())
        val integrated = assertNotNull(orchestrator.integrationCheck(first).valueOrNull())
        assertEquals(JsonString("VERIFIED"), integrated["state"])
        assertTrue(first in orchestrator.mergesState.merged)
        boot()
        orchestrator.recover { null }
        assertEquals(integrated, orchestrator.integrationCheck(first).valueOrNull())
        assertTrue(first in orchestrator.mergesState.merged)
        work += MockScenario.SLOW_OUTPUT
        orchestrator.tick()
        val tree = assertNotNull(orchestrator.taskWorktree(second))
        assertEquals("проект\nобновлено\n", File(tree.path, "README.md").readText())
        assertEquals(TaskState.RUNNING, task(second).state)
    }

    @Test
    fun failedCombinedPlanKeepsMergeRequestAndDoesNotStartDependentAfterRestart() {
        setUp(integrationDocuments = true, verificationCommand = listOf("sh", "-c",
            "if test -f incompatible && grep -q revised README.md; then exit 1; fi"))
        val plan = Command.AddTaskPlan(orchestrator.projectConfig.project,
            Command.AddTask("План", "Справка и проверка"),
            listOf(TaskPlan.Step("guide", "Справка", setOf("README.md"), emptySet()),
                TaskPlan.Step("check", "Проверка", setOf("test.md"), setOf("guide"))), "combined-failure")
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.run(plan).status)
        val first = orchestrator.tasks.tasks.values.single { it.title == "Справка" }.id
        val second = orchestrator.tasks.tasks.values.single { it.title == "Проверка" }.id
        work += MockScenario.SLOW_OUTPUT
        orchestrator.tick()
        File(assertNotNull(orchestrator.taskWorktree(first)).path, "README.md").appendText("revised\n")
        runUntilQuiet()
        assertEquals(TaskState.DONE, task(first).state)
        // Параллельное изменение основной ветки само по себе проходит проверки.
        File(repo.root, "incompatible").writeText("1")
        sh("-C", repo.root, "add", "incompatible")
        sh("-C", repo.root, "commit", "-q", "-m", "изменение интеграции")
        val request = orchestrator.pendingRequests().single { it.purpose == "task.merge" && it.task == first }
        val result = orchestrator.answer(request.id, "merge", null, request.hash, "автор")
        assertEquals(OperationStatus.FAILED, result.status)
        assertEquals(JsonString("FAILED"), orchestrator.integrationCheck(first).valueOrNull()?.get("state"))
        assertTrue(first !in orchestrator.mergesState.merged)
        assertEquals("проект\n", File(repo.root, "README.md").readText())
        boot()
        orchestrator.recover { null }
        runUntilQuiet()
        assertTrue(orchestrator.pendingRequests().any { it.purpose == "task.merge" && it.task == first })
        assertTrue(orchestrator.sessions.sessions.values.none { it.task == second })
        assertEquals(JsonString("FAILED"), orchestrator.integrationCheck(first).valueOrNull()?.get("state"))
        assertTrue(orchestrator.invariants().isEmpty())
    }

    @Test
    fun agentCommunicationKeepsDecisionAndEvidenceAcrossRestart() {
        setUp()
        val task = orchestrator.addTask("План", "Изменить README", scope = setOf("README.md")).valueOrNull()!!
        val other = orchestrator.addTask("Другая задача", "Не получает доказательства первой").valueOrNull()!!
        val draft = com.dpsmpx.dpai.contexts.ArchitectureDecision.create("Формат записей",
            listOf("Оставить JSON", "Добавить YAML"), "JSON уже поддерживается", "Миграция не нужна").valueOrNull()!!
        val id = orchestrator.proposeArchitectureDecision(task, draft).valueOrNull()!!
        assertEquals(id, orchestrator.proposeArchitectureDecision(task, draft).valueOrNull())
        val request = orchestrator.requests.requests.getValue(id)
        assertTrue(request.decisive("reject"))
        boot()
        orchestrator.recover { null }
        val accepted = orchestrator.answer(id, "option-1", null, request.hash, "автор")
        assertEquals(OperationStatus.SUCCEEDED, accepted.status)
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.answer(id, "option-1", null, request.hash, "автор").status)
        val approved = orchestrator.agentMessages(task).valueOrNull()!!
        val decision = approved.single { it.type == com.dpsmpx.dpai.contexts.AgentMessageType.DECISION_APPROVED }
        assertEquals(JsonString("Оставить JSON"), decision.data["selected"])
        assertEquals(JsonString("Миграция не нужна"), decision.data["consequences"])
        assertEquals(com.dpsmpx.dpai.security.Origin.USER, decision.origin)
        assertTrue(orchestrator.agentMessages(other).valueOrNull()!!.isEmpty())
        assertEquals(decision, com.dpsmpx.dpai.contexts.AgentMessage.read(decision.json()).valueOrNull())
        assertTrue(com.dpsmpx.dpai.contexts.AgentMessage.read(com.dpsmpx.dpai.core.serialization.JsonObject(
            decision.json().fields + ("version" to com.dpsmpx.dpai.core.serialization.JsonNumber.of(99)))) is Outcome.Failure)
        assertTrue(orchestrator.agentContext(task)?.content?.contains("Оставить JSON") == true)
        work += MockScenario.SLOW_OUTPUT
        orchestrator.run(Command.Hold(other))
        orchestrator.tick()
        assertTrue(started.any { (s, r) -> orchestrator.sessions.sessions[s]?.task == task && "Оставить JSON" in r.prompt })
        val tree = requireNotNull(orchestrator.taskWorktree(task))
        File(tree.path, "README.md").appendText("Изменение из задачи\n")
        runUntilQuiet()
        val messages = orchestrator.agentMessages(task).valueOrNull()!!
        val tested = messages.single { it.type == com.dpsmpx.dpai.contexts.AgentMessageType.TEST_RESULT }
        assertEquals(com.dpsmpx.dpai.contexts.AgentMessageStatus.PASSED, tested.status)
        assertTrue(tested.data["steps"] != null)
        val workMessages = messages.filter { it.type == com.dpsmpx.dpai.contexts.AgentMessageType.IMPLEMENTATION_RESULT }
        assertEquals(1, workMessages.size, "${task(task).state}, ${messages.map { it.type }}, ${orchestrator.problems.map { it.message }}")
        val implementation = workMessages.single()
        assertTrue(implementation.evidence.any { it.reference == orchestrator.mergesState.commits[task]?.commit })
        assertTrue(messages.any { it.type == com.dpsmpx.dpai.contexts.AgentMessageType.DELIVERY &&
            it.status == com.dpsmpx.dpai.contexts.AgentMessageStatus.COMPLETED })
        val before = tested.revision
        assertTrue(orchestrator.agentMessages(task, before).valueOrNull()!!.all { it.revision < before })
        boot()
        assertEquals(messages, orchestrator.agentMessages(task).valueOrNull())
    }

    @Test
    fun apiLaunchRechecksSelectionAndClaimsTreeWithoutCliLease() {
        val gate = AiAdmission()
        val p = com.dpsmpx.dpai.accounts.ApiProfiles.form(ids.next(IdKinds.ACCOUNT), "API",
            com.dpsmpx.dpai.accounts.ProviderKind.ANTHROPIC, "", "model-a", null, false).valueOrNull()!!
        val ref = AiModelRef.api(p)
        val caps = com.dpsmpx.dpai.accounts.ModelCapabilities(com.dpsmpx.dpai.accounts.ModelCapabilities.binding(p),
            roles = setOf(com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER),
            tools = com.dpsmpx.dpai.core.measure.Measure.observed(setOf("list_files", "read_file", "write_file", "replace_text", "delete_file")),
            contextTokens = com.dpsmpx.dpai.core.measure.Measure.observed(256_000L),
            code = com.dpsmpx.dpai.core.measure.Measure.observed(true), reasoning = com.dpsmpx.dpai.core.measure.Measure.observed(true),
            maximumComplexity = com.dpsmpx.dpai.core.measure.Measure.observed(4L),
            availability = com.dpsmpx.dpai.core.measure.Measure.observed(com.dpsmpx.dpai.accounts.ModelAvailability.AVAILABLE))
        val profiles = listOf(p.copy(capabilities = caps))
        assertTrue(gate.configure("unconfigured", AiModePolicy(AiMode.SINGLE, listOf(ref)), true).isSuccess)
        setUp(admission = gate, apiProject = true)
        val task = orchestrator.addTask("API feature", "Change README", scope = setOf("README.md")).valueOrNull()!!
        orchestrator.tick()
        assertEquals(TaskState.READY, task(task).state)
        val facts = com.dpsmpx.dpai.tasks.TaskFacts(
            files = com.dpsmpx.dpai.core.measure.Measure.observed(1), modules = com.dpsmpx.dpai.core.measure.Measure.observed(1),
            changedLines = com.dpsmpx.dpai.core.measure.Measure.observed(10), dependencies = com.dpsmpx.dpai.core.measure.Measure.observed(0),
            architectural = com.dpsmpx.dpai.core.measure.Measure.observed(false), securitySensitive = com.dpsmpx.dpai.core.measure.Measure.observed(false),
            irreversible = com.dpsmpx.dpai.core.measure.Measure.observed(false), novelSolution = com.dpsmpx.dpai.core.measure.Measure.observed(false),
            checksAvailable = com.dpsmpx.dpai.core.measure.Measure.observed(true), specificationComplete = com.dpsmpx.dpai.core.measure.Measure.observed(true),
            regressionRisk = com.dpsmpx.dpai.core.measure.Measure.observed(false))
        val plan = orchestrator.previewApiLaunch(task, ref, profiles, facts).valueOrNull()!!
        assertTrue(orchestrator.prepareApiLaunch(plan, profiles, facts.copy(changedLines = com.dpsmpx.dpai.core.measure.Measure.observed(11))) is Outcome.Failure)
        val other = gate.acquire("chat", ref).valueOrNull()!!
        assertTrue(orchestrator.prepareApiLaunch(plan, profiles, facts) is Outcome.Failure)
        assertTrue(orchestrator.sessions.sessions.isEmpty())
        other.release()
        val prepared = orchestrator.prepareApiLaunch(plan, profiles, facts).valueOrNull()!!
        val bindingHash = "a".repeat(64)
        prepared.use { ready ->
            assertEquals(1, gate.active())
            assertTrue(orchestrator.checkPreparedApiTask(ready, profiles).isSuccess)
            assertTrue(orchestrator.checkPreparedApiTask(ready, emptyList()) is Outcome.Failure)
            assertTrue(orchestrator.checkPreparedApiTask(ready, listOf(p.copy(capabilities = caps.copy(contextTokens = com.dpsmpx.dpai.core.measure.Measure.observed(16000L))))) is Outcome.Failure)
            assertTrue(orchestrator.checkPreparedApiTask(ready.copy(tree = ready.tree.copy(path = "/wrong")), profiles) is Outcome.Failure)
            assertEquals(ready.session, ready.tree.owner)
            assertTrue(File(ready.tree.path, "README.md").isFile)
            assertTrue(orchestrator.checkPreparedApiBaseline(ready).isSuccess)
            val identity = com.dpsmpx.dpai.orchestrator.ApiTaskRunIdentity(plan.project, task, ready.session,
                ready.tree.id, plan.target, ref, bindingHash, ready.baseHead)
            assertTrue(ready.journal.begin(identity).isSuccess)
            File(ready.tree.path, "README.md").appendText("API change\n")
            assertTrue(orchestrator.checkPreparedApiBaseline(ready) is Outcome.Failure)
            assertTrue(ready.journal.settle(identity, null).isSuccess)
            assertTrue(orchestrator.inspectReportedApiTask(ready.session, bindingHash) is Outcome.Failure, "резерв ещё занят")
            val record = orchestrator.sessions.sessions.getValue(ready.session)
            assertEquals(ref, record.apiModel)
            assertEquals(null, record.slot)
            assertEquals(com.dpsmpx.dpai.core.state.SessionState.RUNNING, record.state)
            assertEquals(TaskState.RUNNING, task(task).state)
            assertTrue(orchestrator.accounts.slots.values.all { it.sessions.isEmpty() })
            assertTrue(started.isEmpty())
            assertEquals(emptyList(), orchestrator.invariants())
        }
        assertEquals(0, gate.active())
        assertEquals(listOf("README.md"), orchestrator.inspectReportedApiTask(prepared.session, bindingHash).valueOrNull()!!.observedPaths)
        assertTrue(orchestrator.inspectReportedApiTask(prepared.session, "b".repeat(64)) is Outcome.Failure)
        val outside = File(prepared.tree.path, "outside.txt").apply { writeText("outside") }
        assertTrue(orchestrator.inspectReportedApiTask(prepared.session, bindingHash) is Outcome.Failure)
        assertTrue(outside.delete())
        val evidence = orchestrator.inspectReportedApiTask(prepared.session, bindingHash).valueOrNull()!!
        assertTrue(orchestrator.verifyReportedApiTask(evidence.copy(observedPaths = emptyList())) is Outcome.Failure)
        val readme = File(prepared.tree.path, "README.md")
        val original = readme.readText()
        readme.writeText(original + "another change\n")
        val changed = orchestrator.inspectReportedApiTask(prepared.session, bindingHash).valueOrNull()!!
        assertEquals(evidence.observedPaths, changed.observedPaths)
        assertTrue(evidence.fingerprint != changed.fingerprint)
        assertTrue(orchestrator.verifyReportedApiTask(evidence) is Outcome.Failure)
        readme.writeText(original)
        assertEquals(evidence, orchestrator.inspectReportedApiTask(prepared.session, bindingHash).valueOrNull())
        assertTrue(orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash) is Outcome.Failure)
        val report = orchestrator.verifyReportedApiTask(evidence).valueOrNull()!!
        assertEquals(com.dpsmpx.dpai.verification.Verdict.PASSED, report.verdict)
        assertEquals(prepared.baseHead, report.commit)
        val saved = com.dpsmpx.dpai.storage.document.DocumentStore(NioVfs(dir), "documents")
            .read("api-verify-" + prepared.session.value.lowercase()).valueOrNull()!!.content
        assertEquals(JsonString(report.hash.hex), saved["reportHash"])
        assertEquals(JsonString(evidence.fingerprint!!), saved["fingerprint"])
        assertEquals(JsonString("PASSED"), saved["verdict"])
        val receipt = orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash).valueOrNull()!!
        assertEquals(report.hash.hex, receipt.reportHash)
        readme.writeText(original + "stale receipt\n")
        assertTrue(orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash) is Outcome.Failure)
        readme.writeText(original)
        assertEquals(TaskState.RUNNING, task(task).state, "отчёт не разрешает DONE")
        assertEquals(prepared.session, orchestrator.taskWorktree(task)!!.owner)
        boot()
        orchestrator.recover { null }
        assertEquals(receipt, orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash).valueOrNull())
        // И успешный повтор заменяет старое свидетельство актуальным.
        val rerun = orchestrator.verifyReportedApiTask(orchestrator.inspectReportedApiTask(prepared.session, bindingHash).valueOrNull()!!).valueOrNull()!!
        assertEquals(rerun.hash.hex, orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash).valueOrNull()!!.reportHash)
        assertTrue(orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash, requireStaged = true) is Outcome.Failure)
        val beforeStage = orchestrator.inspectReportedApiTask(prepared.session, bindingHash).valueOrNull()!!
        assertTrue(orchestrator.stageReportedApiTask(beforeStage.copy(observedPaths = emptyList())) is Outcome.Failure)
        val staged = orchestrator.stageReportedApiTask(beforeStage).valueOrNull()!!
        assertEquals(beforeStage.observedPaths, staged.observedPaths)
        assertTrue(beforeStage.fingerprint != staged.fingerprint)
        assertEquals(staged, orchestrator.inspectReportedApiTask(prepared.session, bindingHash, requireStaged = true).valueOrNull())
        assertTrue(orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash) is Outcome.Failure)
        assertTrue(orchestrator.verifyReportedApiTask(beforeStage) is Outcome.Failure)
        val stagedReport = orchestrator.verifyReportedApiTask(staged).valueOrNull()!!
        assertEquals(stagedReport.hash.hex, orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash, requireStaged = true).valueOrNull()!!.reportHash)
        val capturedTree = orchestrator.materializeVerifiedApiTree(prepared.session, bindingHash).valueOrNull()!!
        assertTrue(capturedTree.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")))
        assertEquals(capturedTree, orchestrator.materializeVerifiedApiTree(prepared.session, bindingHash).valueOrNull())
        val receiptForCommit = orchestrator.inspectVerifiedApiTask(prepared.session, bindingHash, requireStaged = true).valueOrNull()!!
        assertTrue(orchestrator.prepareVerifiedApiCommit(receiptForCommit.copy(reportHash = "0".repeat(64))) is Outcome.Failure)
        val commitObject = orchestrator.prepareVerifiedApiCommit(receiptForCommit).valueOrNull()!!
        assertTrue(commitObject.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")))
        assertTrue(commitObject != prepared.baseHead)
        assertTrue(orchestrator.recordVerifiedApiAcceptance(receiptForCommit, prepared.baseHead) is Outcome.Failure)
        val intent = orchestrator.recordVerifiedApiAcceptance(receiptForCommit, commitObject).valueOrNull()!!
        assertEquals(commitObject, intent.commitHash)
        assertEquals(capturedTree, intent.treeHash)
        assertEquals(intent, prepared.journal.readAcceptance(receiptForCommit.identity).valueOrNull())
        assertEquals(intent, orchestrator.recordVerifiedApiAcceptance(receiptForCommit, commitObject).valueOrNull())
        assertTrue(orchestrator.prepareVerifiedApiCommit(receiptForCommit) is Outcome.Failure)
        assertTrue(orchestrator.stageReportedApiTask(staged) is Outcome.Failure)
        assertTrue(orchestrator.verifyReportedApiTask(staged) is Outcome.Failure)
        boot()
        orchestrator.recover { null }
        assertEquals(intent, prepared.journal.readAcceptance(receiptForCommit.identity).valueOrNull())
        assertEquals(prepared.session, orchestrator.taskWorktree(task)!!.owner)
        assertEquals(com.dpsmpx.dpai.orchestrator.ApiTaskRunPhase.REPORTED, prepared.journal.readTask(task).valueOrNull()!!.phase)
        assertEquals(staged, orchestrator.inspectReportedApiTask(prepared.session, bindingHash, requireStaged = true).valueOrNull())
        assertEquals(prepared.baseHead, staged.head)
        assertEquals(original, readme.readText())
        assertEquals(listOf("README.md"), orchestrator.inspectReportedApiTask(prepared.session, bindingHash).valueOrNull()!!.observedPaths)
        assertEquals(TaskState.RUNNING, task(task).state)
        assertEquals(com.dpsmpx.dpai.core.state.SessionState.RECOVERY_PENDING, orchestrator.sessions.sessions.values.single().state)
        assertEquals(emptyList(), orchestrator.invariants())
        assertTrue(orchestrator.acceptReportedApiTask(prepared.session, "b".repeat(64)) is Outcome.Failure)
        readme.writeText(original + "\nВнешнее изменение\n")
        assertTrue(orchestrator.acceptReportedApiTask(prepared.session, bindingHash) is Outcome.Failure)
        assertEquals(TaskState.RUNNING, task(task).state)
        readme.writeText(original)
        assertEquals(TaskState.DONE, orchestrator.acceptReportedApiTask(prepared.session, bindingHash).valueOrNull())
        assertEquals(com.dpsmpx.dpai.core.state.SessionState.COMPLETED, orchestrator.sessions.sessions.values.single().state)
        assertNull(orchestrator.taskWorktree(task)!!.owner)
        assertNull(prepared.journal.readTask(task).valueOrNull())
        assertEquals(commitObject, orchestrator.mergesState.commits[task]?.commit)
        val integrationHead = host.run(ProcessSpec(listOf("git", "-C", repo.root, "rev-parse", "HEAD")), 1.minutes)
        assertEquals(prepared.baseHead, integrationHead.valueOrNull()?.stdout?.singleOrNull())
        assertEquals(emptyList(), orchestrator.invariants())
        boot()
        assertEquals(TaskState.DONE, orchestrator.acceptReportedApiTask(prepared.session, bindingHash).valueOrNull())
    }

    @Test
    fun queueRoutesCriticalApiWorkAndAuditsTheAcceptedCommitAfterRestart() {
        fun profile(name: String, role: com.dpsmpx.dpai.accounts.ModelRole): com.dpsmpx.dpai.accounts.ApiProfile {
            val base = com.dpsmpx.dpai.accounts.ApiProfiles.form(ids.next(IdKinds.ACCOUNT), name,
                com.dpsmpx.dpai.accounts.ProviderKind.ANTHROPIC, "", name, null, false).valueOrNull()!!
            return base.copy(capabilities = com.dpsmpx.dpai.accounts.ModelCapabilities(
                com.dpsmpx.dpai.accounts.ModelCapabilities.binding(base), roles = setOf(role),
                tools = com.dpsmpx.dpai.core.measure.Measure.observed(setOf("list_files", "read_file", "write_file", "replace_text", "delete_file")),
                contextTokens = com.dpsmpx.dpai.core.measure.Measure.observed(256_000L),
                code = com.dpsmpx.dpai.core.measure.Measure.observed(true), reasoning = com.dpsmpx.dpai.core.measure.Measure.observed(true),
                maximumComplexity = com.dpsmpx.dpai.core.measure.Measure.observed(5L),
                availability = com.dpsmpx.dpai.core.measure.Measure.observed(com.dpsmpx.dpai.accounts.ModelAvailability.AVAILABLE),
            ))
        }
        val architect = profile("model-a", com.dpsmpx.dpai.accounts.ModelRole.ARCHITECT)
        val auditor = profile("model-b", com.dpsmpx.dpai.accounts.ModelRole.AUDITOR)
        val reviewer = profile("model-c", com.dpsmpx.dpai.accounts.ModelRole.REVIEWER)
        val profiles = listOf(architect, auditor, reviewer)
        val architectRef = AiModelRef.api(architect)
        val auditorRef = AiModelRef.api(auditor)
        val reviewerRef = AiModelRef.api(reviewer)
        val gate = AiAdmission()
        assertTrue(gate.configure("unconfigured", AiModePolicy(AiMode.MULTI_SEQUENTIAL, listOf(architectRef, auditorRef, reviewerRef)), true).isSuccess)
        setUp(admission = gate, apiProject = true, recordPreparation = true,
            economy = com.dpsmpx.dpai.tasks.TaskEconomy(taskCalls = 3, sessionCalls = 1, auditReserve = 1))
        val task = orchestrator.addTask("Architecture", "Change README", scope = setOf("README.md"), policy = TaskPolicy(
            routeApi = true, apiRole = com.dpsmpx.dpai.accounts.ModelRole.ARCHITECT,
            taskClass = com.dpsmpx.dpai.tasks.TaskClass.CRITICAL_REVIEW, reviews = setOf(ReviewRole.CODE),
        )).valueOrNull()!!
        val ready = mutableListOf<TaskId>()
        orchestrator.tick(apiReady = { ready += it.id })
        assertEquals(listOf(task), ready)
        assertTrue(started.isEmpty())
        val facts = com.dpsmpx.dpai.tasks.TaskFacts(
            files = com.dpsmpx.dpai.core.measure.Measure.observed(1), modules = com.dpsmpx.dpai.core.measure.Measure.observed(1),
            changedLines = com.dpsmpx.dpai.core.measure.Measure.observed(10), dependencies = com.dpsmpx.dpai.core.measure.Measure.observed(0),
            architectural = com.dpsmpx.dpai.core.measure.Measure.observed(true), securitySensitive = com.dpsmpx.dpai.core.measure.Measure.observed(true),
            irreversible = com.dpsmpx.dpai.core.measure.Measure.observed(false), novelSolution = com.dpsmpx.dpai.core.measure.Measure.observed(false),
            checksAvailable = com.dpsmpx.dpai.core.measure.Measure.observed(true), specificationComplete = com.dpsmpx.dpai.core.measure.Measure.observed(true),
            regressionRisk = com.dpsmpx.dpai.core.measure.Measure.observed(false),
        )
        assertTrue(orchestrator.previewApiLaunch(task, architectRef, listOf(architect), facts) is Outcome.Failure)
        assertEquals(architectRef, orchestrator.apiQueueRoutes(profiles, fresh = { facts }, only = task)
            .valueOrNull()?.single()?.selection?.candidates?.single()?.ref)
        val plan = orchestrator.previewApiLaunch(task, architectRef, profiles, facts).valueOrNull()!!
        val prepared = orchestrator.prepareApiLaunch(plan, profiles, facts).valueOrNull()!!
        val identity = prepared.journal.readTask(task).valueOrNull()!!.identity
        prepared.use {
            assertEquals(com.dpsmpx.dpai.orchestrator.ApiTaskRunPhase.PREPARED, prepared.journal.readTask(task).valueOrNull()!!.phase)
            assertTrue(prepared.journal.begin(identity.copy(bindingHash = "a".repeat(64))) is Outcome.Failure)
            assertTrue(prepared.journal.begin(identity).isSuccess)
            assertTrue(prepared.journal.begin(identity) is Outcome.Failure)
            assertTrue(orchestrator.startApiRound(prepared.session, 100).isSuccess)
            assertTrue(orchestrator.startApiRound(prepared.session, 100) is Outcome.Failure)
            orchestrator.settleApiRound(prepared.session, 40, 20, cacheRead = 5)
            orchestrator.settleApiRound(prepared.session, 40, 20, cacheRead = 5)
            assertEquals(DiagCode.RUN_BUDGET_EXHAUSTED, orchestrator.startApiRound(prepared.session, 100).errors.single().code)
            assertTrue(orchestrator.reportAgentResult(prepared.session, listOf("Изменить описание"), emptyList(), emptyList()).isSuccess)
            assertTrue(orchestrator.reportAgentResult(prepared.session, listOf("Изменить описание"), emptyList(), emptyList()).isSuccess)
            assertTrue(orchestrator.requestAgentContext(prepared.session, "Сверить прошлые шаги").isSuccess)
            assertTrue(orchestrator.requestAgentContext(prepared.session, "Сверить прошлые шаги").isSuccess)
            val trail = orchestrator.agentMessages(task).valueOrNull()!!
            assertEquals(1, trail.count { it.type == com.dpsmpx.dpai.contexts.AgentMessageType.CONTEXT_REQUEST })
            assertEquals(1, trail.count { it.type == com.dpsmpx.dpai.contexts.AgentMessageType.IMPLEMENTATION_RESULT })
            File(prepared.tree.path, "README.md").appendText("API architecture\n")
            assertTrue(prepared.journal.settle(identity, null).isSuccess)
        }
        assertEquals(TaskState.VERIFIED, orchestrator.acceptReportedApiTask(prepared.session, identity.bindingHash).valueOrNull())
        assertTrue(orchestrator.mergesState.pending.isEmpty())
        boot()
        orchestrator.recover { null }
        fun nextAudit(): com.dpsmpx.dpai.orchestrator.PreparedApiReview {
            var review: com.dpsmpx.dpai.orchestrator.PreparedApiReview? = null
            orchestrator.tick(apiReviewReady = { t, role, count ->
                review = orchestrator.prepareApiReview(t, role, count, profiles).valueOrNull()
            })
            return requireNotNull(review)
        }
        val initial = nextAudit()
        initial.use {
            assertEquals(reviewerRef, it.model)
            assertTrue(orchestrator.startApiRound(it.session, 30).isSuccess)
            orchestrator.settleApiRound(it.session, 10, 5)
        }
        assertEquals(TaskState.VERIFIED, orchestrator.finishApiReview(initial.session,
            """{"findings":[],"expertReason":"Нужна проверка архитектуры"}""", initial).valueOrNull())
        assertEquals(JsonString("NEEDS_REVIEW"), ControlSnapshot.reviews(orchestrator, task)?.get("acceptance"))
        assertTrue(orchestrator.mergesState.pending.isEmpty())
        boot()
        orchestrator.recover { null }
        assertEquals(80L, orchestrator.chatTokens(task).known)
        val next = nextAudit()
        next.use {
            assertEquals(auditorRef, it.model)
            assertTrue(it.prompt.contains("+API architecture"))
            assertTrue(it.prompt.contains("Нужна проверка архитектуры"))
            assertTrue(gate.acquire("other", architectRef) is Outcome.Failure)
            assertTrue(orchestrator.startApiRound(it.session, 30).isSuccess)
            orchestrator.settleApiRound(it.session, 10, 10)
        }
        assertEquals(TaskState.DONE, orchestrator.finishApiReview(next.session, """{"findings":[]}""", next).valueOrNull())
        assertEquals(com.dpsmpx.dpai.tasks.ReviewVerdict.PASSED, task(task).reviews[ReviewRole.SECURITY]?.verdict)
        assertEquals(JsonString("PASS"), ControlSnapshot.reviews(orchestrator, task)?.get("acceptance"))
        assertEquals(100L, orchestrator.chatTokens(task).known)
        assertEquals(3L, orchestrator.usage().cycles.getValue(task).calls)
        assertEquals(1, orchestrator.mergesState.pending.size)
        assertTrue(started.isEmpty())
        assertEquals(emptyList(), orchestrator.invariants())
    }

    @Test
    fun cancelledApiTaskReconcilesAfterRestartWithoutDiscardingEdits() {
        val gate = AiAdmission()
        val p = com.dpsmpx.dpai.accounts.ApiProfiles.form(ids.next(IdKinds.ACCOUNT), "API",
            com.dpsmpx.dpai.accounts.ProviderKind.ANTHROPIC, "", "model-a", null, false).valueOrNull()!!
        val ref = AiModelRef.api(p)
        val caps = com.dpsmpx.dpai.accounts.ModelCapabilities(com.dpsmpx.dpai.accounts.ModelCapabilities.binding(p),
            roles = setOf(com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER),
            tools = com.dpsmpx.dpai.core.measure.Measure.observed(setOf("list_files", "read_file", "write_file", "replace_text", "delete_file")),
            contextTokens = com.dpsmpx.dpai.core.measure.Measure.observed(256_000L),
            code = com.dpsmpx.dpai.core.measure.Measure.observed(true), reasoning = com.dpsmpx.dpai.core.measure.Measure.observed(true),
            maximumComplexity = com.dpsmpx.dpai.core.measure.Measure.observed(4L),
            availability = com.dpsmpx.dpai.core.measure.Measure.observed(com.dpsmpx.dpai.accounts.ModelAvailability.AVAILABLE))
        val profiles = listOf(p.copy(capabilities = caps))
        assertTrue(gate.configure("unconfigured", AiModePolicy(AiMode.SINGLE, listOf(ref)), true).isSuccess)
        setUp(admission = gate, apiProject = true)
        val task = orchestrator.addTask("API feature", "Change README", scope = setOf("README.md")).valueOrNull()!!
        orchestrator.tick()
        assertEquals(TaskState.READY, task(task).state)
        val facts = com.dpsmpx.dpai.tasks.TaskFacts(
            files = com.dpsmpx.dpai.core.measure.Measure.observed(1), modules = com.dpsmpx.dpai.core.measure.Measure.observed(1),
            changedLines = com.dpsmpx.dpai.core.measure.Measure.observed(10), dependencies = com.dpsmpx.dpai.core.measure.Measure.observed(0),
            architectural = com.dpsmpx.dpai.core.measure.Measure.observed(false), securitySensitive = com.dpsmpx.dpai.core.measure.Measure.observed(false),
            irreversible = com.dpsmpx.dpai.core.measure.Measure.observed(false), novelSolution = com.dpsmpx.dpai.core.measure.Measure.observed(false),
            checksAvailable = com.dpsmpx.dpai.core.measure.Measure.observed(true), specificationComplete = com.dpsmpx.dpai.core.measure.Measure.observed(true),
            regressionRisk = com.dpsmpx.dpai.core.measure.Measure.observed(false))
        val plan = orchestrator.previewApiLaunch(task, ref, profiles, facts).valueOrNull()!!
        val prepared = orchestrator.prepareApiLaunch(plan, profiles, facts).valueOrNull()!!
        val bindingHash = "a".repeat(64)
        val identity = com.dpsmpx.dpai.orchestrator.ApiTaskRunIdentity(plan.project, task, prepared.session,
            prepared.tree.id, plan.target, ref, bindingHash, prepared.baseHead)
        val readme = File(prepared.tree.path, "README.md")
        prepared.use {
            assertTrue(it.journal.begin(identity).isSuccess)
            readme.appendText("partial edit\n")
            assertTrue(orchestrator.finalizeCancelledApiTask(it.session, bindingHash) is Outcome.Failure)
        }
        assertTrue(orchestrator.finalizeCancelledApiTask(prepared.session, bindingHash) is Outcome.Failure)
        assertTrue(prepared.journal.settle(identity, DiagCode.CANCELLED_BY_USER).isSuccess)
        boot()
        orchestrator.recover { null }
        assertTrue(orchestrator.finalizeCancelledApiTask(prepared.session, "b".repeat(64)) is Outcome.Failure)
        val outside = File(prepared.tree.path, "outside.txt").apply { writeText("outside") }
        assertTrue(orchestrator.finalizeCancelledApiTask(prepared.session, bindingHash) is Outcome.Failure)
        assertTrue(outside.delete())
        assertEquals(TaskState.RUNNING, task(task).state)
        assertEquals(prepared.session, orchestrator.taskWorktree(task)!!.owner)
        assertEquals(TaskState.CANCELLED, orchestrator.finalizeCancelledApiTask(prepared.session, bindingHash).valueOrNull())
        assertEquals(TaskState.CANCELLED, task(task).state)
        assertEquals(com.dpsmpx.dpai.core.state.SessionState.CANCELLED, orchestrator.sessions.sessions.getValue(prepared.session).state)
        assertEquals(null, orchestrator.taskWorktree(task)!!.owner)
        assertTrue(readme.readText().endsWith("partial edit\n"))
        assertEquals(null, prepared.journal.readTask(task).valueOrNull())
        assertTrue(prepared.journal.begin(identity) is Outcome.Failure)
        assertEquals(emptyList(), orchestrator.invariants())
        boot()
        orchestrator.recover { null }
        assertEquals(TaskState.CANCELLED, orchestrator.finalizeCancelledApiTask(prepared.session, bindingHash).valueOrNull())
        assertEquals(null, orchestrator.taskWorktree(task)!!.owner)
        assertEquals(emptyList(), orchestrator.invariants())
        assertTrue(started.isEmpty())
    }

    @Test
    fun unsentApiPreparationCanBeCancelledOnlyAfterReleaseAndCleanBaseline() {
        val gate = AiAdmission()
        val p = com.dpsmpx.dpai.accounts.ApiProfiles.form(ids.next(IdKinds.ACCOUNT), "API",
            com.dpsmpx.dpai.accounts.ProviderKind.ANTHROPIC, "", "model-a", null, false).valueOrNull()!!
        val ref = AiModelRef.api(p)
        val caps = com.dpsmpx.dpai.accounts.ModelCapabilities(com.dpsmpx.dpai.accounts.ModelCapabilities.binding(p),
            roles = setOf(com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER),
            tools = com.dpsmpx.dpai.core.measure.Measure.observed(setOf("list_files", "read_file", "write_file", "replace_text", "delete_file")),
            contextTokens = com.dpsmpx.dpai.core.measure.Measure.observed(256_000L),
            code = com.dpsmpx.dpai.core.measure.Measure.observed(true), reasoning = com.dpsmpx.dpai.core.measure.Measure.observed(true),
            maximumComplexity = com.dpsmpx.dpai.core.measure.Measure.observed(4L),
            availability = com.dpsmpx.dpai.core.measure.Measure.observed(com.dpsmpx.dpai.accounts.ModelAvailability.AVAILABLE))
        val profiles = listOf(p.copy(capabilities = caps))
        assertTrue(gate.configure("unconfigured", AiModePolicy(AiMode.SINGLE, listOf(ref)), true).isSuccess)
        setUp(admission = gate, apiProject = true)
        val task = orchestrator.addTask("API feature", "Change README", scope = setOf("README.md")).valueOrNull()!!
        orchestrator.tick()
        assertEquals(TaskState.READY, task(task).state)
        val facts = com.dpsmpx.dpai.tasks.TaskFacts(
            files = com.dpsmpx.dpai.core.measure.Measure.observed(1), modules = com.dpsmpx.dpai.core.measure.Measure.observed(1),
            changedLines = com.dpsmpx.dpai.core.measure.Measure.observed(10), dependencies = com.dpsmpx.dpai.core.measure.Measure.observed(0),
            architectural = com.dpsmpx.dpai.core.measure.Measure.observed(false), securitySensitive = com.dpsmpx.dpai.core.measure.Measure.observed(false),
            irreversible = com.dpsmpx.dpai.core.measure.Measure.observed(false), novelSolution = com.dpsmpx.dpai.core.measure.Measure.observed(false),
            checksAvailable = com.dpsmpx.dpai.core.measure.Measure.observed(true), specificationComplete = com.dpsmpx.dpai.core.measure.Measure.observed(true),
            regressionRisk = com.dpsmpx.dpai.core.measure.Measure.observed(false))
        val plan = orchestrator.previewApiLaunch(task, ref, profiles, facts).valueOrNull()!!
        val prepared = orchestrator.prepareApiLaunch(plan, profiles, facts).valueOrNull()!!
        val bindingHash = "a".repeat(64)
        assertTrue(orchestrator.cancelUnsentPreparedApiTask(prepared, bindingHash) is Outcome.Failure)
        prepared.close()
        val readme = File(prepared.tree.path, "README.md")
        val original = readme.readText()
        readme.appendText("unexpected change\n")
        assertTrue(orchestrator.cancelUnsentPreparedApiTask(prepared, bindingHash) is Outcome.Failure)
        assertEquals(null, prepared.journal.readTask(task).valueOrNull())
        assertEquals(prepared.session, orchestrator.taskWorktree(task)!!.owner)
        readme.writeText(original)
        assertEquals(TaskState.CANCELLED, orchestrator.cancelUnsentPreparedApiTask(prepared, bindingHash).valueOrNull())
        assertEquals(null, orchestrator.taskWorktree(task)!!.owner)
        assertEquals(original, readme.readText())
        val cancelled = prepared.journal.read(prepared.session).valueOrNull()!!
        assertEquals(DiagCode.CANCELLED_BY_USER, cancelled.reason)
        assertTrue(prepared.journal.begin(cancelled.identity) is Outcome.Failure)
        assertEquals(null, prepared.journal.readTask(task).valueOrNull())
        assertEquals(emptyList(), orchestrator.invariants())
        boot()
        orchestrator.recover { null }
        assertEquals(TaskState.CANCELLED, task(task).state)
        assertEquals(TaskState.CANCELLED, orchestrator.finalizeCancelledApiTask(prepared.session, bindingHash).valueOrNull())
        assertEquals(emptyList(), orchestrator.invariants())
        assertTrue(started.isEmpty())
    }

    @Test
    fun occupiedAdmissionDoesNotConsumeReviewAttempt() {
        val gate = AiAdmission()
        val native = AiModelRef.native(Executor.CLAUDE, "opus")
        val api = AiModelRef(AiBackend.OPENAI_API, "api-model", ids.next(IdKinds.ACCOUNT), "https://api.example.org/v1")
        assertTrue(gate.configure("unconfigured", AiModePolicy(AiMode.MULTI_SEQUENTIAL, listOf(native, api)), true).isSuccess)
        setUp(admission = gate)
        work += MockScenario.SLOW_OUTPUT
        val t = reviewedTask(ReviewRole.CODE, model = "opus")
        val competing = gate.acquire("api-chat", api).valueOrNull()!!
        runUntilQuiet()
        assertEquals(TaskState.VERIFIED, task(t).state)
        assertTrue(task(t).reviews.isEmpty())
        assertTrue(orchestrator.sessions.sessions.values.none { it.task == t && it.review != null })
        assertTrue(reviewRequests().isEmpty())
        competing.release()
        var observedReview = false
        beforeStart = { session, _ ->
            if (orchestrator.sessions.sessions[session]?.review != null) {
                observedReview = true
                assertEquals(1, gate.active(), "резерв уже занят до вызова раннера")
                assertTrue(gate.acquire("racing-api", api) is Outcome.Failure)
            }
        }
        runUntilQuiet()
        assertTrue(observedReview)
        assertEquals(TaskState.DONE, task(t).state)
        assertEquals(1, task(t).reviews.getValue(ReviewRole.CODE).attempt)
        assertEquals(0, gate.active())
    }

    @Test
    fun rolesRunOneByOneReadOnlyAndTaskIsDoneAfterThem() {
        setUp()
        work += MockScenario.SLOW_OUTPUT
        val t = reviewedTask(ReviewRole.SECURITY, ReviewRole.CODE)
        runUntilQuiet()
        assertEquals(TaskState.DONE, task(t).state)
        // Роли — по порядку, каждая своей сессией после коммита; запросы — только чтение и ответ по схеме.
        assertEquals(listOf("CODE", "SECURITY"), reviewRequests().map { (s, _) -> orchestrator.sessions.sessions.getValue(s).review })
        val reqs = reviewRequests().map { it.second }
        assertTrue(reqs.all { it.tools == Review.TOOLS && it.jsonSchema == Review.SCHEMA && ClaudeCodeCli.SUBAGENT_TOOL in it.disallowedTools }, reqs.toString())
        assertTrue(reqs.all { "feature.txt" in it.prompt && "<<<DPAI-DATA source=task-diff" in it.prompt }, "изменения задачи — блоком данных")
        val code = task(t).reviews.getValue(ReviewRole.CODE)
        assertEquals(ReviewVerdict.PASSED, code.verdict)
        assertEquals(FindingSeverity.MAJOR, code.findings.single().severity, "серьёзное замечание видно, но DONE не держит")
        assertEquals(1, orchestrator.pendingRequests().count { it.purpose == "task.merge" }, "после ревью — запрос слияния")
        // Канал `dpai` (D-47): роли и итоги — в состоянии, находки — по задаче.
        val row = (ControlSnapshot.of(orchestrator)["tasks"] as JsonArray).items.map { it as JsonObject }.single { (it["id"] as JsonString).value == t.value }
        assertEquals(JsonObject.of("CODE" to JsonString("PASSED"), "SECURITY" to JsonString("PASSED")), row["verdicts"])
        val reviews = assertNotNull(ControlSnapshot.reviews(orchestrator, t))["reviews"] as JsonArray
        assertEquals(JsonString("MAJOR"), (((reviews.items[0] as JsonObject)["findings"] as JsonArray).items.single() as JsonObject)["severity"])
        val log = host.run(ProcessSpec(listOf("git", "-C", orchestrator.worktrees.worktrees.values.single { !it.removed }.path, "log", "--format=%s", "-n", "1")), 1.minutes).valueOrNull()!!.stdout
        assertEquals(listOf("dpai: фича"), log, "ревью — после коммита")
    }

    /** Ревьюер — Codex (D-100): ход только для чтения, без схемы; вердикт — из блока json в тексте ответа. */
    @Test
    fun codexReviewerAnswersInTextReadOnly() {
        setUp(codex = true)
        work += listOf(MockScenario.SLOW_OUTPUT, MockScenario.SUCCESS)
        reviews["CODE"] = ArrayDeque(listOf(MockScenario.REVIEW_BLOCK, MockScenario.REVIEW_PASS))
        val t = reviewedTask(ReviewRole.CODE, reviewer = Executor.CODEX)
        runUntilQuiet()
        assertEquals(TaskState.DONE, task(t).state, orchestrator.waitingReason(t))
        assertEquals(1, task(t).retries, "блокирующее из текста Codex — попытка, как у Claude")
        val reqs = reviewRequests().map { it.second }
        assertEquals(2, reqs.size)
        assertTrue(reqs.all { it.executor == Executor.CODEX && it.readOnly && it.jsonSchema == null && Review.JSON_ANSWER in it.prompt }, reqs.toString())
        assertTrue(started.filter { (s, _) -> orchestrator.sessions.sessions[s]?.review == null }.all { it.second.executor == Executor.CLAUDE }, "работа — у исполнителя задачи")
        assertEquals(FindingSeverity.MAJOR, task(t).reviews.getValue(ReviewRole.CODE).findings.single().severity)
    }

    @Test
    fun blockingReviewSendsTaskBackWithDigestAndContinuesTheWorkSession() {
        setUp()
        work += listOf(MockScenario.SLOW_OUTPUT, MockScenario.SUCCESS)
        reviews["CODE"] = ArrayDeque(listOf(MockScenario.REVIEW_BLOCK, MockScenario.REVIEW_PASS))
        val t = reviewedTask(ReviewRole.CODE)
        runUntilQuiet()
        assertEquals(TaskState.DONE, task(t).state)
        assertEquals(1, task(t).retries, "блокирующее ревью — попытка")
        val workSessions = orchestrator.sessions.sessions.values.filter { it.task == t && it.review == null }.sortedBy { it.id.value }
        assertEquals(2, workSessions.size)
        assertEquals(workSessions[0].id, workSessions[1].continues, "повтор продолжает рабочую сессию, а не сессию ревью")
        val retry = started.single { it.first == workSessions[1].id }.second
        assertTrue("деление на ноль" in retry.prompt, "выжимка ревью — в prompt повтора: ${retry.prompt.take(400)}")
        assertEquals(2, orchestrator.sessions.sessions.values.count { it.task == t && it.review == "CODE" })
        // Коммит задачи (ТЗ, §75): хеш — тот, что в ветке задачи, в handoff повтора и после перезапуска.
        val tree = orchestrator.worktrees.worktrees.values.single { it.branch.endsWith(t.value) }
        val head = host.run(ProcessSpec(listOf("git", "-C", tree.path, "rev-parse", "HEAD")), 1.minutes).valueOrNull()!!.stdout.single().trim()
        assertEquals(head, orchestrator.mergesState.commits[t]?.commit)
        assertEquals(head, orchestrator.handoffs.all().single { it.task == t && it.key.contains(":review:") }.commit, "handoff повтора знает коммит, который ревьюили")
        boot()
        assertEquals(head, orchestrator.mergesState.commits[t]?.commit, "коммит — из журнала")
    }

    @Test
    fun reviewWithoutAnswerIsRetriedThenAskedAndRetriedOnAnswer() {
        setUp()
        work += MockScenario.SLOW_OUTPUT
        reviews["CODE"] = ArrayDeque(listOf(MockScenario.REVIEW_NO_SCHEMA, MockScenario.REVIEW_NO_SCHEMA, MockScenario.REVIEW_PASS))
        val t = reviewedTask(ReviewRole.CODE)
        runUntilQuiet()
        assertEquals(TaskState.VERIFIED, task(t).state, "без итога — не DONE")
        assertEquals(2, orchestrator.sessions.sessions.values.count { it.task == t && it.review != null }, "сбой — один повтор, не больше")
        val request = assertNotNull(orchestrator.pendingRequests().singleOrNull { it.purpose == "task.review" })
        assertTrue("не по схеме" in request.body, request.body)
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.answer(request.id, "retry", null, request.hash, "автор").status)
        runUntilQuiet()
        assertEquals(TaskState.DONE, task(t).state)
        assertEquals(3, orchestrator.sessions.sessions.values.count { it.task == t && it.review != null })
    }

    @Test
    fun reviewWithoutAnswerCanBeAcceptedWithoutIt() {
        setUp()
        work += MockScenario.SLOW_OUTPUT
        reviews["SECURITY"] = ArrayDeque(listOf(MockScenario.REVIEW_NO_SCHEMA, MockScenario.REVIEW_NO_SCHEMA))
        val t = reviewedTask(ReviewRole.SECURITY)
        runUntilQuiet()
        val request = assertNotNull(orchestrator.pendingRequests().singleOrNull { it.purpose == "task.review" })
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.answer(request.id, "waive", null, request.hash, "автор").status)
        assertEquals(TaskState.DONE, task(t).state)
        val waived = task(t).reviews.getValue(ReviewRole.SECURITY)
        assertEquals(ReviewVerdict.WAIVED, waived.verdict)
        assertEquals("автор", waived.by)
    }

    @Test
    fun restartDuringReviewDoesNotLoseIt() {
        setUp()
        work += MockScenario.SLOW_OUTPUT
        reviews["CODE"] = ArrayDeque(listOf(MockScenario.SLOW_OUTPUT))
        val t = reviewedTask(ReviewRole.CODE)
        // Доводим до запуска ревью: работа, проверка, коммит, сессия ревью начата.
        repeat(6) {
            if (orchestrator.sessions.sessions.values.any { it.task == t && it.review != null }) return@repeat
            orchestrator.tick()
            orchestrator.sessions.sessions.values.filter { it.review == null }.forEach { s -> while (runner.advance(s.id)) continue }
            orchestrator.tick()
            clock.advance(2.minutes)
        }
        assertEquals(TaskState.VERIFIED, task(t).state)
        assertTrue(orchestrator.sessions.sessions.values.any { it.task == t && it.review == "CODE" && !it.terminal }, "ревью идёт")
        boot()
        orchestrator.recover { AgentClient(runner.host, listOf("dpai"), null, "target mock") }
        runUntilQuiet()
        // Ответ того хода — без схемы (SLOW_OUTPUT): ревью без итога, повтор — и ответ по схеме.
        assertEquals(TaskState.DONE, task(t).state)
        assertEquals(2, orchestrator.sessions.sessions.values.count { it.task == t && it.review != null })
    }

    /** Роли в `task.policy` (D-73): без поля — как были, пустой набор снимает, у `TRIVIAL` — отказ, а не тихое снятие. */
    @Test
    fun policyKeepsRolesUnlessGiven() {
        setUp()
        val t = orchestrator.addTask("правка", "цель", policy = TaskPolicy(reviews = setOf(ReviewRole.CODE))).valueOrNull()!!
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.run(Command.SetPolicy(t, TaskClass.ARCHITECTURE, null, null, null)).status)
        assertEquals(setOf(ReviewRole.CODE), task(t).policy.reviews, "клиент без ролей их не снимает")
        assertEquals(DiagCode.VALUE_INVALID, orchestrator.run(Command.SetPolicy(t, TaskClass.TRIVIAL, null, null, null)).diagnostics.single().code)
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.run(Command.SetPolicy(t, TaskClass.TRIVIAL, null, null, null, emptySet())).status)
        assertEquals(emptySet(), task(t).policy.reviews)
    }

    /**
     * «Остановить ход» у сессии ревью ставит задачу на паузу (D-42): сессия
     * снята без handoff — задача остаётся проверенной, а не идёт на новую
     * попытку работы; ревью не перезапускается, пока не «Продолжить».
     */
    @Test
    fun stoppedReviewWaitsForResume() {
        setUp()
        work += MockScenario.SLOW_OUTPUT
        reviews["CODE"] = ArrayDeque(listOf(MockScenario.SLOW_OUTPUT, MockScenario.REVIEW_PASS))
        val t = reviewedTask(ReviewRole.CODE)
        repeat(6) {
            if (orchestrator.sessions.sessions.values.any { it.task == t && it.review != null }) return@repeat
            orchestrator.tick()
            orchestrator.sessions.sessions.values.filter { it.review == null }.forEach { s -> while (runner.advance(s.id)) continue }
            orchestrator.tick()
            clock.advance(2.minutes)
        }
        val review = orchestrator.sessions.sessions.values.single { it.task == t && it.review == "CODE" }
        // Ход ревью пошёл (первая строка вывода) — его и останавливаем.
        runner.advance(review.id)
        orchestrator.tick()
        assertEquals(com.dpsmpx.dpai.core.state.SessionState.RUNNING, orchestrator.sessions.sessions.getValue(review.id).state)
        // Проверенную задачу не отменяют — и отказ не снимает идущее ревью.
        assertEquals(OperationStatus.FAILED, orchestrator.run(Command.Cancel(t)).status)
        assertEquals(com.dpsmpx.dpai.core.state.SessionState.RUNNING, orchestrator.sessions.sessions.getValue(review.id).state)
        val stop = orchestrator.run(Command.StopSession(review.id))
        assertEquals(OperationStatus.SUCCEEDED, stop.status, stop.diagnostics.toString())
        runUntilQuiet(4)
        assertEquals(TaskState.VERIFIED, task(t).state)
        assertTrue(task(t).held)
        assertEquals(1, orchestrator.sessions.sessions.values.count { it.task == t && it.review != null }, "на паузе ревью не перезапускается")
        assertEquals(OperationStatus.SUCCEEDED, orchestrator.run(Command.Resume(t)).status)
        runUntilQuiet()
        assertEquals(TaskState.DONE, task(t).state)
        assertEquals(2, orchestrator.sessions.sessions.values.count { it.task == t && it.review != null })
    }
}

private class ReviewRecording(private val inner: ClaudeRunner, private val requests: MutableList<Pair<SessionId, ClaudeRequest>>,
    private val beforeStart: (SessionId, ClaudeRequest) -> Unit) : ClaudeRunner by inner {
    override fun start(session: SessionId, request: ClaudeRequest, provider: ProviderSessionId?, resume: Boolean): Outcome<RunnerState> {
        beforeStart(session, request)
        requests += session to request
        return inner.start(session, request, provider, resume)
    }
}

package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ApiProfiles
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.execution.target.TargetPlatform
import com.dpsmpx.dpai.files.LocalTree
import com.dpsmpx.dpai.git.Worktree
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.ChatMessage
import com.dpsmpx.dpai.providers.ChatReply
import com.dpsmpx.dpai.providers.ChatRequest
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.ChatUsage
import com.dpsmpx.dpai.providers.PreparedToolChat
import com.dpsmpx.dpai.providers.StopKind
import com.dpsmpx.dpai.providers.ToolCall
import com.dpsmpx.dpai.providers.ToolResult
import com.dpsmpx.dpai.providers.ToolSpec
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.ui.ApiTaskBinding
import com.dpsmpx.dpai.ui.ApiTaskFileRuntime
import com.dpsmpx.dpai.ui.DraftCipher
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.ProjectWorkspaceView
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.WorkspaceChangeStore
import com.dpsmpx.dpai.ui.WorkspaceChanges
import com.dpsmpx.dpai.ui.WorkspaceLocation
import com.dpsmpx.dpai.ui.WorkspaceTask
import java.nio.file.Path
import java.util.concurrent.locks.ReentrantLock
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ApiTaskTurnTest {
    @TempDir lateinit var dir: Path
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(455))
    private val target = TargetEntry(ids.next(IdKinds.TARGET), "Linux", "", 22, "", TargetPlatform.POSIX, "dpai", inApp = true)
    private val project = ProjectEntry(ids.next(IdKinds.PROJECT), ids.next(IdKinds.REPOSITORY), target.id, "/root/project", "/root/trees", "main", emptyList())
    private val task = ids.next(IdKinds.TASK)
    private val session = ids.next(IdKinds.SESSION)
    private val tree = Worktree(ids.next(IdKinds.WORKTREE), project.repository, "/root/trees/task", "task/feature", session)
    private val location = WorkspaceLocation.task(project, task, tree)
    private val binding = ApiTaskBinding(project, target, location, session, ContextProfile(), setOf("a.kt"))
    private val row = WorkspaceTask(task, "task", "RUNNING", session, location, session, false, null)
    private var view = ProjectWorkspaceView(project, target, true, listOf(row))
    private val account = ApiProfiles.form(ids.next(IdKinds.ACCOUNT), "API", ProviderKind.ANTHROPIC, "", "model-a", null, false).valueOrNull()!!
    private val ref = AiModelRef.api(account)
    private val gate = AiAdmission().also { it.configure("unconfigured", AiModePolicy(AiMode.SINGLE, listOf(ref)), true) }
    private val request = ChatRequest("model-a", listOf(ChatMessage(ChatRole.USER, "Исправить файл")))
    private fun journal() = com.dpsmpx.dpai.orchestrator.ApiTaskRunStore(com.dpsmpx.dpai.storage.document.DocumentStore(NioVfs(dir), "api-runs"))
    private fun preparation() = gate.prepareApi("task:" + session.value, ref).valueOrNull()!!
    private fun runtime(): ApiTaskFileRuntime {
        val root = dir.resolve("tree").toFile().apply { mkdirs(); resolve("a.kt").writeText("old") }
        val denyCopy = object : DraftCipher {
            override fun seal(record: String, bytes: ByteArray): Outcome<ByteArray> = error("не должно быть записи")
            override fun open(record: String, bytes: ByteArray): Outcome<ByteArray> = error("не должно быть чтения копии")
        }
        return ApiTaskFileRuntime(ReentrantLock(), binding, { view }, { Outcome.success(binding.profile) },
            { binding.scope }, { Outcome.success(LocalTree(root.toPath())) }, WorkspaceChanges(WorkspaceChangeStore(NioVfs(dir), denyCopy)))
    }
    private fun provider(turn: (ChatRequest, List<ToolSpec>, (ToolCall) -> ToolResult) -> Outcome<ChatReply>) = object : PreparedToolChat {
        override fun chatWithPreparedTools(preparation: AiAdmission.ApiPreparation, request: ChatRequest, tools: List<ToolSpec>,
            cancel: Cancel, onText: (String) -> Unit, run: (ToolCall) -> ToolResult): Outcome<ChatReply> {
            val permit = gate.acceptApi(preparation, ref).valueOrNull()!!
            return try { turn(request, tools, run) } finally { permit.release() }
        }
    }
    private fun reply(stop: StopKind = StopKind.END) = Outcome.success(ChatReply("готово", stop, "test", ChatUsage.of(1, 1)))
    private fun call(name: String) = ToolCall("1", name, JsonObject.of("path" to JsonString("a.kt"), "content" to JsonString("new")))
    private fun denied() = Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет одобрения")

    @Test fun preparedTurnRejectsDifferentTreeAndUsesOriginalJournal() {
        val record = com.dpsmpx.dpai.tasks.TaskRecord(task, "Task", "Edit a.kt",
            com.dpsmpx.dpai.tasks.Priority.NORMAL, emptySet(), emptySet(), com.dpsmpx.dpai.tasks.TaskPolicy(),
            ManualClock().now(), state = com.dpsmpx.dpai.core.state.TaskState.READY, scope = binding.scope)
        val facts = com.dpsmpx.dpai.tasks.TaskFacts()
        val plan = com.dpsmpx.dpai.orchestrator.ApiTaskLaunchPlan(project.project, record, target.id, ref,
            com.dpsmpx.dpai.accounts.ModelCapabilities(com.dpsmpx.dpai.accounts.ModelCapabilities.binding(account)),
            binding.profile, facts, record.policy.routingAssessment(facts), gate.snapshot().revision)
        fun prepared() = com.dpsmpx.dpai.orchestrator.PreparedApiTask(plan, session, tree, preparation(), journal(), "a".repeat(40))
        val files = runtime()
        val never = provider { _, _, _ -> error("провайдер не должен вызываться") }
        val invalid = binding.copy(location = binding.location.copy(path = "/root/other"))
        assertIs<Outcome.Failure>(ApiTaskTurn.runPrepared(prepared(), invalid, files, never, request, Cancel(),
            { Outcome.success(Unit) }, { denied() }))
        assertEquals(0, gate.active())
        assertEquals(null, journal().read(session).valueOrNull())
        val p = provider { _, _, run ->
            assertEquals(com.dpsmpx.dpai.orchestrator.ApiTaskRunPhase.STARTED, journal().readTask(task).valueOrNull()!!.phase)
            assertFalse(run(call("read_file")).isError)
            reply()
        }
        assertIs<Outcome.Success<*>>(ApiTaskTurn.runPrepared(prepared(), binding, files, p, request, Cancel(),
            { Outcome.success(Unit) }, { denied() }))
        assertEquals(com.dpsmpx.dpai.orchestrator.ApiTaskRunPhase.REPORTED, journal().readTask(task).valueOrNull()!!.phase)
        assertEquals("a".repeat(40), journal().readTask(task).valueOrNull()!!.identity.baseHead)
        assertEquals(0, gate.active())
    }

    @Test fun toolLoopUsesOnlyBoundFilesAndRequiresMutationApproval() {
        var mutations = 0
        val files = runtime()
        val p = provider { req, tools, run ->
            assertEquals(com.dpsmpx.dpai.orchestrator.ApiTaskRunPhase.STARTED, journal().read(session).valueOrNull()!!.phase)
            assertEquals(1, gate.active())
            assertEquals(binding.profile.maxTokens, req.inputBudget!!.maxTokens)
            assertFalse(tools.any { it.name == "run_profile" })
            assertTrue(req.beforeSend!!.invoke().isSuccess)
            assertFalse(run(call("read_file")).isError)
            assertTrue(run(call("run_profile")).isError)
            assertTrue(run(call("write_file")).isError)
            reply()
        }
        assertIs<Outcome.Success<*>>(ApiTaskTurn.run(binding, files, p, preparation(), request, Cancel(), journal(),
            { Outcome.success(Unit) }, { mutations++; denied() }))
        assertEquals(1, mutations)
        assertEquals("old", dir.resolve("tree/a.kt").toFile().readText())
        assertEquals(0, gate.active())
        assertEquals("RUNNING", view.tasks.single().state, "ответ модели не подтверждает задачу")
        assertEquals(com.dpsmpx.dpai.orchestrator.ApiTaskRunPhase.REPORTED, journal().read(session).valueOrNull()!!.phase)
        val never = provider { _, _, _ -> error("повтор не должен отправляться") }
        assertIs<Outcome.Failure>(ApiTaskTurn.run(binding, files, never, preparation(), request, Cancel(), journal(), { Outcome.success(Unit) }, { denied() }))
        assertEquals(0, gate.active())
    }

    @Test fun revocationBlocksNextRoundAndInvalidatesEvenNormalReply() {
        val files = runtime()
        val p = provider { req, _, run ->
            assertTrue(req.beforeSend!!.invoke().isSuccess)
            view = view.copy(tasks = listOf(row.copy(owner = null)))
            assertTrue(run(call("read_file")).isError)
            assertIs<Outcome.Failure>(req.beforeSend!!.invoke())
            reply()
        }
        assertIs<Outcome.Failure>(ApiTaskTurn.run(binding, files, p, preparation(), request, Cancel(), journal(), { Outcome.success(Unit) }, { denied() }))
        assertEquals(0, gate.active())
        assertEquals(com.dpsmpx.dpai.orchestrator.ApiTaskRunPhase.RECONCILE, journal().read(session).valueOrNull()!!.phase)
    }

    @Test fun activeCancellationTargetsOnlyTheSessionAndSettlesBeforeRelease() {
        val turns = ApiTaskTurns()
        val parent = Cancel()
        val other = ids.next(IdKinds.SESSION)
        val files = runtime()
        var disconnected = false
        assertIs<Outcome.Failure>(turns.requestCancel(session))
        val result = turns.run(session, parent) { token ->
            token.onCancel { disconnected = true }
            val p = provider { req, _, run ->
                assertTrue(req.beforeSend!!.invoke().isSuccess)
                assertEquals(1, gate.active())
                assertIs<Outcome.Failure>(turns.requestCancel(other))
                assertFalse(token.cancelled)
                assertIs<Outcome.Failure>(turns.run<Unit>(session, Cancel()) { error("дублирующий ход") })
                assertTrue(turns.requestCancel(session).isSuccess)
                assertTrue(disconnected)
                assertTrue(token.cancelled)
                assertFalse(parent.cancelled)
                assertEquals(1, gate.active(), "сигнал не освобождает резерв провайдера")
                assertTrue(run(call("write_file")).isError)
                assertIs<Outcome.Failure>(req.beforeSend!!.invoke())
                reply()
            }
            ApiTaskTurn.run(binding, files, p, preparation(), request, token, journal(),
                { Outcome.success(Unit) }, { error("отменённый ход не запрашивает запись") })
        }
        assertEquals(DiagCode.CANCELLED_BY_USER, assertIs<Outcome.Failure>(result).errors.first().code)
        assertEquals(com.dpsmpx.dpai.orchestrator.ApiTaskRunPhase.RECONCILE, journal().readTask(task).valueOrNull()!!.phase)
        assertEquals(DiagCode.CANCELLED_BY_USER, journal().readTask(task).valueOrNull()!!.reason)
        assertEquals("old", dir.resolve("tree/a.kt").toFile().readText())
        assertEquals(0, gate.active())
        assertIs<Outcome.Failure>(turns.requestCancel(session))
    }

    @Test fun parentCancellationAndExceptionDoNotLeaveRegisteredTurn() {
        val turns = ApiTaskTurns()
        val parent = Cancel()
        var disconnected = false
        assertTrue(turns.run(session, parent) { token ->
            token.onCancel { disconnected = true }
            parent.cancel()
            assertTrue(token.cancelled)
            assertTrue(disconnected)
            Outcome.success(Unit)
        }.isSuccess)
        kotlin.test.assertFailsWith<IllegalStateException> {
            turns.run<Unit>(session, Cancel()) { error("fixture") }
        }
        assertIs<Outcome.Failure>(turns.requestCancel(session))
        assertTrue(turns.run(session, Cancel()) { token ->
            assertFalse(token.cancelled)
            Outcome.success(Unit)
        }.isSuccess)
    }

    @Test fun rejectedInitialRouteReleasesPreparationWithoutProviderCall() {
        val files = runtime()
        val p = provider { _, _, _ -> error("провайдер не должен вызываться") }
        assertIs<Outcome.Failure>(ApiTaskTurn.run(binding, files, p, preparation(), request, Cancel(), journal(), { denied() }, { denied() }))
        assertEquals(0, gate.active())
        assertEquals(null, journal().read(session).valueOrNull())
    }
}

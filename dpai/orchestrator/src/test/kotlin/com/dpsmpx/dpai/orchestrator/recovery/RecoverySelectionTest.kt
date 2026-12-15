package com.dpsmpx.dpai.orchestrator.recovery

import com.dpsmpx.dpai.accounts.AiBackend
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.execution.claude.MockScenario
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.sessions.SessionsState
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.tasks.TaskPolicy
import com.dpsmpx.dpai.tasks.TaskRecord
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.io.TempDir

class RecoverySelectionTest {
    @TempDir lateinit var dir: Path
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(74))

    private fun cli(): SessionRecord {
        val h = RecoveryHarness(dir, 73)
        h.slots(1)
        val session = h.launch(MockScenario.SLOW_OUTPUT)
        return h.sessions.sessions.getValue(session)
    }

    private fun api(from: SessionRecord): SessionRecord = from.copy(
        id = ids.next(IdKinds.SESSION), slot = null, subscription = null, configDir = null, provider = null,
        apiModel = AiModelRef(AiBackend.OPENAI_API, "test-model", ids.next(IdKinds.ACCOUNT), "https://api.openai.com/v1"),
    )

    private fun state(vararg records: SessionRecord) = SessionsState(records.associateBy { it.id })
    private fun task(id: TaskId, status: TaskState) =
        TaskRecord(id, "test", "test", Priority.NORMAL, emptySet(), emptySet(), TaskPolicy(), clock.now(), state = status)

    @Test fun pausedApiIsNotReactedToAsCli() {
        val first = cli().copy(state = SessionState.PAUSED)
        val second = first.copy(id = ids.next(IdKinds.SESSION))
        val api = api(first)
        val pending = first.copy(id = ids.next(IdKinds.SESSION), state = SessionState.RECOVERY_PENDING)
        assertEquals(listOf(first, second).sortedBy { it.id.value },
            RecoverySelection.pausedCli(state(second, api, pending, first)))
    }

    @Test fun pendingIncludesApiForSeparateReconciliationAndIsOrdered() {
        val first = cli().copy(state = SessionState.RECOVERY_PENDING)
        val second = api(first)
        val paused = first.copy(id = ids.next(IdKinds.SESSION), state = SessionState.PAUSED)
        assertEquals(listOf(first, second).sortedBy { it.id.value },
            RecoverySelection.pending(state(second, paused, first)))
    }

    @Test fun newerApiOrFailureMustNotReviveAnOlderSuccessfulCli() {
        val completed = cli().copy(state = SessionState.COMPLETED, turn = 1)
        val newerApi = api(completed).copy(turn = 2)
        val failed = completed.copy(id = ids.next(IdKinds.SESSION), turn = 3, state = SessionState.FAILED)
        assertEquals(completed, RecoverySelection.lastCompletedCli(state(completed), completed.task))
        assertNull(RecoverySelection.lastCompletedCli(state(completed, newerApi), completed.task))
        assertNull(RecoverySelection.lastCompletedCli(state(completed, failed), completed.task))
        assertNull(RecoverySelection.lastCompletedCli(SessionsState.EMPTY, completed.task))
    }

    @Test fun unfinishedExcludesLiveSessionsAndTasksOutsideRecoveryStates() {
        val running = cli().copy(state = SessionState.RUNNING)
        val activeApi = api(running).copy(task = ids.next(IdKinds.TASK))
        val waiting = task(ids.next(IdKinds.TASK), TaskState.RUNNING)
        val verified = task(ids.next(IdKinds.TASK), TaskState.VERIFIED)
        val ready = task(ids.next(IdKinds.TASK), TaskState.READY)
        val tasks = listOf(verified, task(running.task, TaskState.RUNNING), ready, waiting,
            task(activeApi.task, TaskState.VERIFIED))
        assertEquals(listOf(waiting, verified).sortedBy { it.id.value },
            RecoverySelection.unfinished(tasks, state(running, activeApi)))
    }

    @Test fun protectionIncludesOwnedTreeAndOnlyUnresolvedApiIntent() {
        val running = task(ids.next(IdKinds.TASK), TaskState.RUNNING)
        val verified = task(ids.next(IdKinds.TASK), TaskState.VERIFIED)
        val owned = task(ids.next(IdKinds.TASK), TaskState.READY)
        val ready = task(ids.next(IdKinds.TASK), TaskState.READY)
        val checked = mutableListOf<TaskId>()
        val result = RecoverySelection.protectedTasks(listOf(running, verified, owned, ready), { it == owned.id }) {
            checked += it
            it != verified.id
        }
        assertEquals(listOf(running.id, verified.id, owned.id), checked)
        assertEquals(setOf(running.id, owned.id), result)
    }
}

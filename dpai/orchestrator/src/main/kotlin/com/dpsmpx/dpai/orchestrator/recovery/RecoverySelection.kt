package com.dpsmpx.dpai.orchestrator.recovery

import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.sessions.SessionsState
import com.dpsmpx.dpai.tasks.TaskRecord

/** Выбор кандидатов восстановления. Не изменяет проекции, не запускает процессы и не пишет события. */
internal object RecoverySelection {
    fun pausedCli(sessions: SessionsState): List<SessionRecord> =
        sessions.sessions.values.filter { it.apiModel == null && it.state == SessionState.PAUSED }.sortedBy { it.id.value }

    /** API остаётся в списке: владелец сверяет намерение, но не обращается к CLI-агенту. */
    fun pending(sessions: SessionsState): List<SessionRecord> =
        sessions.sessions.values.filter { it.state == SessionState.RECOVERY_PENDING }.sortedBy { it.id.value }

    fun unfinished(tasks: Collection<TaskRecord>, sessions: SessionsState): List<TaskRecord> {
        val live = sessions.sessions.values.filter { !it.terminal }.map { it.task }.toSet()
        return tasks.filter { (it.state == TaskState.RUNNING || it.state == TaskState.VERIFIED) && it.id !in live }
            .sortedBy { it.id.value }
    }

    /** Сначала последняя сессия любого типа. Нельзя пропустить более новый API или отказ и повторить старый CLI-итог. */
    fun lastCompletedCli(sessions: SessionsState, task: TaskId): SessionRecord? =
        sessions.forTask(task)
            .maxWithOrNull(compareBy<SessionRecord>({ it.createdAt.epochMillis }, { it.turn }, { it.id.value }))
            ?.takeIf { it.state == SessionState.COMPLETED && it.apiModel == null }

    /** Дерево и задачу с неопределённым API-исходом сохраняет владелец сверки. */
    fun protectedTasks(tasks: Collection<TaskRecord>, ownsTree: (TaskId) -> Boolean,
                       apiRecoveryWaiting: (TaskId) -> Boolean): Set<TaskId> =
        tasks.filter { it.state == TaskState.RUNNING || it.state == TaskState.VERIFIED || ownsTree(it.id) }
            .map { it.id }.filter(apiRecoveryWaiting).toSet()
}

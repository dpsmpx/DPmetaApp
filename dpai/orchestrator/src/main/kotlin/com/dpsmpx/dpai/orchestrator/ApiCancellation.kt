package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.git.Worktrees

internal fun Orchestrator.cancelBeforeSend(prepared: PreparedApiTask, expectedBindingHash: String,
    reason: DiagCode): Outcome<TaskState> {
    fun denied(message: String): Outcome<TaskState> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
    if (storageBroken || inBatch || externalPause() || aiAdmission.active() != 0 || aiAdmission.failure() != null)
        return denied("подготовка или контур ещё заняты либо не сверены")
    val plan = prepared.plan
    if (config.project != plan.project || !expectedBindingHash.matches(Regex("[a-f0-9]{64}")) ||
        prepared.preparation.owner != "task:" + prepared.session.value || prepared.preparation.model != plan.model)
        return denied("исходная подготовка не соответствует контуру")
    val task = tasks.tasks[plan.task.id] ?: return denied("задача отсутствует")
    val record = sessions.sessions[prepared.session] ?: return denied("API-сессия отсутствует")
    val repository = config.repository ?: return denied("репозиторий отсутствует")
    val tree = taskWorktree(task.id) ?: return denied("дерево отсутствует")
    if (task.state != TaskState.RUNNING || task.archived || task.scope != plan.task.scope ||
        record.state != SessionState.RUNNING || record.review != null || record.task != task.id ||
        record.target != plan.target || record.apiModel != plan.model ||
        openSessions(task.id).any { it.id != record.id } || tree != prepared.tree ||
        tree.owner != record.id || tree.repository != repository.id || record.target != repository.target ||
        tree.path == repository.root || tree.branch == config.integrationBranch)
        return denied("состояние задачи или исходное дерево изменены")
    val scope = task.scope ?: return denied("нет области записи")
    val g = git ?: return denied("Git недоступен")
    val status = when (val checked = g.apiFingerprint(tree.path, scope)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value.first
    }
    if (!status.clean || status.head != prepared.baseHead || status.branch != tree.branch)
        return denied("исходное чистое дерево не подтверждено")
    val store = documents ?: return denied("нет хранилища намерений")
    val identity = ApiTaskRunIdentity(plan.project, task.id, record.id, tree.id, record.target, plan.model,
        expectedBindingHash, prepared.baseHead)
    // Проверка отсутствия намерения и запись запрета позднего begin
    // атомарны относительно других операций ApiTaskRunStore.
    when (val saved = ApiTaskRunStore(store).recordUnsentCancellation(identity, reason)) {
        is Outcome.Failure -> return saved
        is Outcome.Success -> Unit
    }
    return finalizeApiFailure(record.id, expectedBindingHash, cancel = reason == DiagCode.CANCELLED_BY_USER)
}

internal fun Orchestrator.finalizeApiFailure(session: SessionId, expectedBindingHash: String, cancel: Boolean): Outcome<TaskState> {
    fun denied(message: String): Outcome<TaskState> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
    if (storageBroken || inBatch || externalPause() || aiAdmission.active() != 0 || aiAdmission.failure() != null)
        return denied("контур или модель ещё заняты либо не сверены")
    val record = sessions.sessions[session] ?: return denied("API-сессия отсутствует")
    val model = record.apiModel ?: return denied("сессия не API")
    val task = tasks.tasks[record.task] ?: return denied("задача отсутствует")
    val finalSession = if (cancel) SessionState.CANCELLED else SessionState.FAILED
    val store = documents ?: return denied("нет хранилища намерений")
    val runs = ApiTaskRunStore(store)
    val run = when (val r = runs.read(session)) {
        is Outcome.Failure -> return r
        is Outcome.Success -> r.value ?: return denied("исход API-хода отсутствует")
    }
    val finalTask = when {
        cancel -> TaskState.CANCELLED
        run.reason == DiagCode.RUN_BUDGET_EXHAUSTED || run.reason == DiagCode.LOOP_DETECTED -> TaskState.BLOCKED
        else -> TaskState.FAILED
    }
    val knownUnsent = record.state == SessionState.QUEUED && task.state == TaskState.READY
    val sessionFinal = record.state == finalSession
    val taskFinal = task.state == finalTask
    if ((!sessionFinal && !knownUnsent && record.state !in setOf(SessionState.RUNNING, SessionState.RECOVERY_PENDING)) ||
        (!taskFinal && !knownUnsent && task.state != TaskState.RUNNING) || task.archived ||
        openSessions(task.id).any { it.id != session })
        return denied("состояние задачи не допускает завершение отмены")
    val repository = config.repository ?: return denied("репозиторий отсутствует")
    val tree = taskWorktree(task.id) ?: return denied("дерево отсутствует")
    if ((tree.owner != session && !(tree.owner == null && sessionFinal && taskFinal)) ||
        tree.repository != repository.id || record.target != repository.target ||
        tree.path == repository.root || tree.branch == config.integrationBranch)
        return denied("дерево не принадлежит исходной API-сессии")
    val identity = run.identity
    if (knownUnsent && (!cancel || run.phase != ApiTaskRunPhase.PREPARED))
        return denied("подготовка до запуска допускает только отмену")
    if ((cancel && run.phase != ApiTaskRunPhase.PREPARED &&
            (run.phase != ApiTaskRunPhase.RECONCILE || run.reason != DiagCode.CANCELLED_BY_USER)) ||
        identity.project != config.project || identity.task != task.id || identity.session != session ||
        identity.tree != tree.id || identity.target != record.target || identity.model != model ||
        identity.bindingHash != expectedBindingHash || identity.baseHead == null)
        return denied("отмена или исходная привязка API-хода не подтверждены")
    val marker = when (val r = runs.readTask(task.id)) {
        is Outcome.Failure -> return r
        is Outcome.Success -> r.value
    }
    if (marker == null) {
        return if (sessionFinal && taskFinal && tree.owner == null) Outcome.success(finalTask)
        else denied("маркер API-задачи отсутствует до завершения отмены")
    }
    if (marker != run) return denied("маркер принадлежит другому API-ходу")
    val scope = task.scope ?: return denied("нет области записи")
    val g = git ?: return denied("Git недоступен")
    val status = when (val r = g.apiFingerprint(tree.path, scope)) {
        is Outcome.Failure -> return r
        is Outcome.Success -> r.value.first
    }
    if (status.head != identity.baseHead || status.branch != tree.branch || status.conflicted.isNotEmpty())
        return denied("HEAD, ветка или конфликты требуют отдельной сверки")
    val reason = if (cancel) DiagCode.CANCELLED_BY_USER else run.reason ?: DiagCode.STATE_CONFLICT
    val settled = if (run.phase != ApiTaskRunPhase.RECONCILE) {
        when (val saved = runs.abandon(run, reason)) {
            is Outcome.Failure -> return saved
            is Outcome.Success -> saved.value
        }
    } else run
    val now = clock.now()
    val sessionEvents = when (val r = sessionsLogic.transition(sessions, session, finalSession, now, reason)) {
        is Outcome.Failure -> return r
        is Outcome.Success -> r.value
    }
    val taskEvents = when (val r = tasksLogic.move(tasks, task.id, finalTask, now, reason)) {
        is Outcome.Failure -> return r
        is Outcome.Success -> r.value
    }
    val treeEvents = when (val r = Worktrees.release(worktrees, tree.id, session, now)) {
        is Outcome.Failure -> return r
        is Outcome.Success -> r.value
    }
    batch {
        commitSessions(sessionEvents)
        commitTasks(taskEvents)
        commitWorktrees(treeEvents)
    }
    // При отказе записи batch не возвращается нормально; маркер остаётся.
    // При отказе удаления повтор сверяет конечные состояния и тот же ход.
    return when (val cleared = if (cancel) runs.clearCancelledTaskFence(identity) else runs.clearFailedTaskFence(settled)) {
        is Outcome.Failure -> cleared
        is Outcome.Success -> {
            if (finalTask == TaskState.BLOCKED) askBlocked(task.id, session,
                if (reason == DiagCode.RUN_BUDGET_EXHAUSTED) "Измените предел расхода. Перед новым API-ходом сверьте сохранённые правки и зафиксируйте их в ветке задачи."
                else "Проверьте повторяющиеся отказы и уточните задачу. Правки сохранены.")
            Outcome.success(finalTask, cleared.diagnostics)
        }
    }
}

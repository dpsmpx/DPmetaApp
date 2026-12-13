package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.git.Worktrees
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.REPLY
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.RETRY
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.WAIT_STATES
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.orchestrator.efficiency.Continuation
import com.dpsmpx.dpai.tasks.TaskEvent
import com.dpsmpx.dpai.tasks.TaskPolicy

/** Правка задачи событиями логики задач; итог — состояние задачи после правки. */
internal fun Orchestrator.taskEdit(task: TaskId, edit: () -> Outcome<List<TaskEvent>>): Outcome<TaskState> = when (val r = edit()) {
    is Outcome.Failure -> r
    is Outcome.Success -> {
        // Итог — состояние после правки: сначала журнал, потом ответ (в журнале ключей — то же).
        commitTasks(r.value)
        Outcome.success(tasks.tasks.getValue(task).state)
    }
}

/**
 * Передать задачу другому исполнителю по слову человека (D-165): модель и усилие политики —
 * для прежнего исполнителя, они снимаются (как при переходе D-100); ревьюер, совпавший с новым
 * исполнителем, — «тот же, что у задачи». Следующий ход — на слоте нового исполнителя с handoff.
 */
internal fun Orchestrator.setExecutor(c: Command.SetExecutor): Outcome<TaskState> {
    val t = tasks.tasks[c.task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task ${c.task}")
    if (t.policy.executor == c.executor) return Outcome.success(t.state)
    if (config.remote != null && c.executor != Executor.CLAUDE) {
        return Outcome.failure(DiagCode.UNSUPPORTED, "ход с деревом на другом target ведёт только Claude Code", "task ${c.task}")
    }
    if (accounts.slots.values.none { it.executor == c.executor && !it.disabled }) {
        return Outcome.failure(DiagCode.ACCOUNT_NONE_AVAILABLE, "у ${c.executor.title} нет включённого слота: подключите его в «Аккаунтах»", "task ${c.task}")
    }
    val policy = try {
        t.policy.copy(executor = c.executor, model = null, effort = null, reviewExecutor = t.policy.reviewExecutor?.takeIf { it != c.executor })
    } catch (e: IllegalArgumentException) {
        return Outcome.failure(DiagCode.VALUE_INVALID, e.message ?: "политика недопустима", "task ${c.task}")
    }
    return taskEdit(c.task) { tasksLogic.setPolicy(tasks, c.task, policy, clock.now()) }.also {
        if (it is Outcome.Success) say(c.task, ChatRole.EVENT, "задача передана ${c.executor.title} человеком (была у ${t.policy.executor.title})")
    }
}

internal fun Orchestrator.setPolicy(c: Command.SetPolicy): Outcome<TaskState> {
    val t = tasks.tasks[c.task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task ${c.task}")
    val policy = try {
        t.policy.copy(
            taskClass = c.taskClass, model = c.model?.trim()?.ifEmpty { null }, effort = c.effort?.trim()?.ifEmpty { null },
            maxBudgetUsdCents = c.maxBudgetUsdCents, reviews = c.reviews ?: t.policy.reviews,
            minimumDifficulty = c.minimumDifficulty ?: t.policy.minimumDifficulty,
            routingFacts = c.routingFacts ?: t.policy.routingFacts,
            apiRole = c.apiRole ?: t.policy.apiRole,
        )
    } catch (e: IllegalArgumentException) {
        return Outcome.failure(DiagCode.VALUE_INVALID, e.message ?: "политика недопустима", "task ${c.task}")
    }
    reviewsUnsupported(policy)?.takeIf { policy.plannedReviews() != t.policy.plannedReviews() }?.let { return it }
    return taskEdit(c.task) { tasksLogic.setPolicy(tasks, c.task, policy, clock.now()) }
}

/**
 * Ревью (D-73) читает изменения ветки задачи против ветки интеграции: у
 * проекта без Git их нет, и каждое ревью кончилось бы запросом человеку.
 * Отказ — при постановке, а не после работы.
 */
internal fun Orchestrator.reviewsUnsupported(policy: TaskPolicy): Outcome.Failure? =
    if (policy.plannedReviews().isNotEmpty() && (git == null || config.repository == null || config.integrationBranch == null)) {
        Outcome.Failure(listOf(Diagnostic.error(DiagCode.UNSUPPORTED, "ревью — у проекта с Git: ревьюер читает изменения ветки задачи", "policy")))
    } else {
        null
    }

/** Старый экран или отложенная команда не должны останавливать следующий ход задачи. */
internal fun Orchestrator.stopSession(session: SessionId): Outcome<TaskState> {
    val record = sessions.sessions[session]
        ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии", "session $session")
    if (record.apiModel != null)
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-сессия требует своего механизма отмены")
    if (record.terminal || record.state in WAIT_STATES ||
        openSessions(record.task).any { it.id != session && it.state !in WAIT_STATES })
        return Outcome.failure(DiagCode.STATE_CONFLICT, "активный ход изменился, обновите сессию", "session $session")
    return holdTask(record.task).also {
        if (it is Outcome.Success) say(record.task, ChatRole.EVENT, "ход остановлен человеком", session)
    }
}

internal fun Orchestrator.finishManualPause(task: TaskId, session: SessionId) {
    val saved = handoffs.latest(task)
    if (saved?.session == session && saved.reason == HandoffReason.PAUSED) completeHandoff(task, session)
    else handOff(task, session, HandoffReason.PAUSED, "продолжить с места остановки: ход приостановлен человеком")
}

/**
 * Приостановить (D-42): задача удержана — планировщик её не берёт;
 * идущий ход остановлен, handoff `PAUSED` записан, сессия провайдера
 * сохранена для продолжения. Не удалось остановить ход (target
 * недоступен) — задача всё равно удержана, отказ — в итоге.
 */
internal fun Orchestrator.holdTask(task: TaskId): Outcome<TaskState> {
    val held = taskEdit(task) { tasksLogic.hold(tasks, task, true, clock.now()) }
    if (held is Outcome.Failure) return held
    val failures = mutableListOf<Diagnostic>()
    for (s in openSessions(task).filter { it.state !in WAIT_STATES }) {
        when (val step = driver.pause(sessions, s.id)) {
            is Outcome.Failure -> failures += step.errors
            is Outcome.Success -> {
                commitSessions(step.value.events)
                // Сессию ревью (D-73) не продолжают: она снимается, ревью — без итога и запустится после «Продолжить».
                val role = s.review
                if (role != null) reactReview(task, s.id, role, SessionState.PAUSED)
                else finishManualPause(task, s.id)
            }
        }
    }
    return if (failures.isEmpty()) Outcome.success(tasks.tasks.getValue(task).state) else Outcome.Failure(failures)
}

/**
 * «Перенести» (D-77): слот сессии исключён для задачи — первым, чтобы и
 * сбой остановки не вернул её на тот же слот; открытые сессии задачи —
 * остановка хода и handoff (не пауза: задача сразу снова в плане);
 * следующая сессия — на другом слоте, `Continuation` начинает её с
 * handoff, без `--resume` (другой слот — другая сессия провайдера).
 * Сессию ревью (D-73) не переносят: она только читает.
 */
internal fun Orchestrator.reassign(session: SessionId): Outcome<TaskState> {
    val s = sessions.sessions[session] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии", "session $session")
    if (s.review != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "сессию ревью не переносят: ревью повторится само", "session $session")
    val t = tasks.tasks[s.task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет задачи сессии", "session $session")
    if (t.state in setOf(TaskState.IMPLEMENTED, TaskState.VERIFYING, TaskState.VERIFIED)) {
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "задача на проверке: ${t.state} — переносить нечего", "task ${t.id}")
    }
    val nativeSlot = s.slot ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-сессия не привязана к CLI-слоту")
    val excluded = taskEdit(t.id) { tasksLogic.excludeSlot(tasks, t.id, nativeSlot, clock.now()) }
    if (excluded is Outcome.Failure) return excluded
    clearWaiting(t.id)
    val failures = mutableListOf<Diagnostic>()
    for (open in openSessions(t.id)) {
        if (open.state !in WAIT_STATES) {
            when (val step = driver.pause(sessions, open.id)) {
                is Outcome.Failure -> {
                    failures += step.errors
                    continue
                }
                is Outcome.Success -> commitSessions(step.value.events)
            }
        }
        handOff(t.id, open.id, HandoffReason.MANUAL, "продолжить на другом слоте: человек перенёс задачу со слота ${s.slot}")
    }
    return if (failures.isEmpty()) Outcome.success(tasks.tasks.getValue(t.id).state) else Outcome.Failure(failures)
}

/**
 * Отменить (D-42): идущий ход — остановка с уборкой процессов, ждущие
 * сессии сняты, аренда и дерево свободны, задача `CANCELLED`.
 */
internal fun Orchestrator.cancelTask(task: TaskId): Outcome<TaskState> {
    if (openSessions(task).any { it.apiModel != null } || apiRecoveryReason(task) != null)
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-задача требует отдельной сверки жизненного цикла", "task $task")
    val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
    if (t.terminal) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "задача уже завершена: ${t.state}", "task $task")
    // До остановки ходов: отказ автомата (`VERIFIED` — проверенная, на ревью, D-73) не должен снимать идущее ревью.
    if (!com.dpsmpx.dpai.core.state.TaskLifecycle.table.isAllowed(t.state, TaskState.CANCELLED)) {
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "задачу ${t.state} не отменяют", "task $task")
    }
    for (s in openSessions(task)) {
        if (s.state in WAIT_STATES) {
            closeSession(task, s.id)
            continue
        }
        when (val step = driver.cancel(sessions, s.id)) {
            is Outcome.Failure -> return step
            is Outcome.Success -> {
                batch {
                    commitSessions(step.value.events)
                    applyFacts(step.value.facts)
                }
                releaseTree(task, s.id)
            }
        }
    }
    return taskEdit(task) { tasksLogic.move(tasks, task, TaskState.CANCELLED, clock.now(), DiagCode.CANCELLED_BY_USER) }
}

/**
 * Повтор (D-42): заблокированная — как ответ на её запрос (продолжение
 * той же сессии с ответом человека); упавшая и отменённая — снова в
 * очередь; счётчики сброшены.
 */
internal fun Orchestrator.retryTask(task: TaskId, text: String?): Outcome<TaskState> {
    if (openSessions(task).any { it.apiModel != null } || apiRecoveryReason(task) != null)
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-задача требует отдельной сверки жизненного цикла", "task $task")
    val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
    if (t.state == TaskState.BLOCKED) {
        val clean = text?.trim()?.takeIf { it.isNotEmpty() }?.take(UserRequest.MAX_TEXT)
        val r = resolveBlocked(task, if (clean != null) REPLY else RETRY, clean)
        if (r is Outcome.Failure) return r
        commitTasks(listOf(TaskEvent.CountersReset(task, clock.now())))
        return Outcome.success(tasks.tasks.getValue(task).state)
    }
    if (text != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "ответ к ходу — у заблокированной задачи", "task $task")
    return taskEdit(task) { tasksLogic.retry(tasks, task, clock.now()) }
}

/**
 * Проверить вручную (D-42, п. 3 раздела «Проверка и Git»): задача без
 * проверки — проверка в её дереве заново, без хода Claude. Дерево на
 * время коммита — у последней сессии задачи и сразу освобождается
 * (завершённая сессия дерево не держит, ТЗ, §118).
 */
internal fun Orchestrator.verifyTask(task: TaskId): Outcome<TaskState> {
    if (openSessions(task).any { it.apiModel != null } || apiRecoveryReason(task) != null)
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-задача требует отдельной сверки жизненного цикла", "task $task")
    val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
    if (t.state != TaskState.COMPLETION_UNVERIFIED) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "проверяют задачу без проверки: задача ${t.state}", "task $task")
    val session = lastWork(task)?.id
        ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "у задачи не было сессии", "task $task")
    commitTasks(ok(tasksLogic.move(tasks, task, TaskState.VERIFYING, clock.now()), "проверка вручную") ?: return Outcome.failure(DiagCode.INVALID_TRANSITION, "не перейти в VERIFYING", "task $task"))
    val tree = assignedTree(task)?.let { worktrees.worktrees[it] }
    val path = tree?.path ?: config.worktreeRoot ?: "."
    val flow = when (val f = completion.onClaimedDone(tasks, task, config.profile, config.level, path)) {
        is Outcome.Failure -> return f
        is Outcome.Success -> f.value
    }
    batch {
        testMessage(task, flow.report)
        commitTasks(flow.events)
    }
    if (tree != null) commitWorktrees(Worktrees.claim(worktrees, tree.id, session, clock.now()).valueOrNull().orEmpty())
    afterVerification(task, session, flow.report, tree, path)
    if (tree != null) releaseTree(task, session)
    return Outcome.success(tasks.tasks.getValue(task).state)
}

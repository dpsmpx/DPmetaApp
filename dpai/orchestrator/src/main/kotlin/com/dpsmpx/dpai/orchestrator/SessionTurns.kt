package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.notifications.NotificationCategory
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.WAIT_STATES
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.tasks.TaskEvent
import com.dpsmpx.dpai.tasks.Tasks

// ---- действия с сессиями (D-42, п. 3) ----

/** Ход идёт (не ждёт человека и не завершён): в него не вмешиваются (D-04). */
internal fun Orchestrator.turnRunning(task: TaskId) = openSessions(task).any { it.state !in WAIT_STATES }

internal fun Orchestrator.submitSessionTurn(session: SessionId, text: String?, model: String?, effort: String?, fresh: Boolean, echo: Boolean = true,
                  afterCurrent: Boolean? = null, fileBinding: com.dpsmpx.dpai.contexts.CliFileBinding? = null): Outcome<TaskState> {
    val s = sessions.sessions[session] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии", "session $session")
    if (s.apiModel != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-сессия требует своего механизма продолжения")
    val task = s.task
    val clean = text?.trim()?.takeIf { it.isNotEmpty() }
    // Прямой вызов команды не должен молча терять хвост вложения или запроса.
    // Внутренний вызов доставки уже принятых сообщений объединяет очередь без повторного ограничения.
    if (echo && clean != null && clean.length > UserRequest.MAX_TEXT)
        return Outcome.failure(DiagCode.VALUE_INVALID, "сообщение длиннее ${UserRequest.MAX_TEXT} знаков", "session $session")
    if (clean == null && !fresh) return Outcome.failure(DiagCode.VALUE_INVALID, "запрос без текста")
    if (s.review != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "сессия ревью только читает (D-73): запрос — в рабочую сессию задачи", "session $session")
    val last = lastWork(task)!!
    if (last.id != session) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "запрос — в последнюю сессию задачи ${last.id}", "session $session")
    val pendingMessages = when (val queue = checkedQueued(task)) {
        is Outcome.Failure -> return queue
        is Outcome.Success -> queue.value
    }
    val running = turnRunning(task)
    if (afterCurrent != null && afterCurrent != running) {
        return Outcome.failure(DiagCode.STATE_CONFLICT, "Состояние хода изменилось. Проверьте кнопку и отправьте черновик снова", "session $session")
    }
    if (fileBinding != null) {
        if (documents == null || (echo && fileBinding.paths.size > com.dpsmpx.dpai.contexts.CliFileBinding.MAX_MESSAGE_PATHS))
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет долговечного хранилища или превышен предел ссылок")
        val profile = when (val loaded = config.contextProfile()) {
            is Outcome.Failure -> return loaded
            is Outcome.Success -> loaded.value
        }
        val checked = checkFileBinding(task, profile, fileBinding)
        if (checked is Outcome.Failure) return checked
        if (running) {
            val merged = com.dpsmpx.dpai.contexts.CliFileBinding.merge(pendingMessages.mapNotNull { it.fileBinding } + fileBinding)
            if (merged is Outcome.Failure) return merged
        }
    }
    // Проверяем параметры до записи очереди, истории и handoff: отказ не должен начать новый ход.
    val requestedModel = model?.trim()?.ifEmpty { null }
    val requestedEffort = effort?.trim()?.ifEmpty { null }
    val currentPolicy = tasks.tasks.getValue(task).policy
    val requestedPolicy = if (requestedModel == null && requestedEffort == null) null else try {
        currentPolicy.copy(model = requestedModel ?: currentPolicy.model, effort = requestedEffort ?: currentPolicy.effort)
    } catch (e: IllegalArgumentException) {
        return Outcome.failure(DiagCode.VALUE_INVALID, e.message ?: "модель или усилие недопустимы", "task $task")
    }
    if (running) {
        // Ход не прерывается (D-60): сообщение — в очередь задачи, уйдёт в ту же сессию сразу после хода.
        if (fresh || clean == null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "ход идёт: свежая сессия — после него", "session $session")
        val list = pendingMessages
        if (list.size >= QueuedMessages.MAX) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "очередь сообщений заполнена", "session $session")
        val saved = setQueued(task, list + QueuedMessage(clean, clock.now(), requestedModel, requestedEffort,
            ids.next(IdKinds.OPERATION), fileBinding))
        if (saved is Outcome.Failure) return saved
        say(task, ChatRole.EVENT, "в очереди до завершения хода", session)
        return Outcome.success(tasks.tasks.getValue(task).state)
    }
    val reason = if (fresh) HandoffReason.TURN_FINISHED else HandoffReason.MANUAL
    val next = clean?.let(::userAction) ?: "продолжить работу в свежей сессии с этого места"
    val queueDelivery = !echo && pendingMessages.isNotEmpty()
    // Снятие ручной паузы не должно опережать запись выбранного продолжения.
    val resumeHeld = documents != null && tasks.tasks.getValue(task).held
    val prepare: (() -> Outcome<Unit>)? = if (queueDelivery || fileBinding != null || resumeHeld) {
        {
            if (queueDelivery) prepareQueueDelivery(task, last.id, pendingMessages, next, fileBinding)
            else if (writeHandoff(task, last.id, reason, next, fileBinding, requireSaved = resumeHeld) == null)
                Outcome.failure(DiagCode.STORAGE_IO_FAILED, "контрольная точка продолжения не сохранена")
            else Outcome.success(Unit)
        }
    } else null
    reopenForTurn(task, beforeCommit = prepare)?.let { return it }
    val handoff = if (prepare == null) writeHandoff(task, last.id, reason, next) else handoffs.latest(task)
    if (echo && clean != null) {
        val message = TaskChat.entry(clock.now(), ChatRole.USER, clean, session)
        say(task, listOf(message).linkRequest(handoff))
    }
    if (fresh) say(task, ChatRole.EVENT, "свежая сессия по запросу человека", session)
    if (!last.terminal) completeHandoff(task, last.id)
    if (requestedPolicy != null) {
        commitTasks(ok(tasksLogic.setPolicy(tasks, task, requestedPolicy, clock.now()), "модель запроса").orEmpty())
    }
    return Outcome.success(tasks.tasks.getValue(task).state)
}

/**
 * Задача снова в плане для хода по запросу человека: из любого
 * незанятого состояния — в `READY` или очередь; счётчики сброшены,
 * удержание снято. `null` — получилось, иначе отказ.
 */
private fun Orchestrator.reopenForTurn(task: TaskId, reason: DiagCode? = null,
                          beforeCommit: (() -> Outcome<Unit>)? = null): Outcome.Failure? {
    val t = tasks.tasks.getValue(task)
    val now = clock.now()
    val route: List<Pair<TaskState, com.dpsmpx.dpai.core.state.TransitionMode>> = when (t.state) {
        TaskState.READY -> if (reason == null && t.lastReason == DiagCode.CHAT_POLL_WAITING) {
            // Обычный запрос человека заменяет ответ, который ждал исходный слот.
            listOf(TaskState.QUEUED to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY)
        } else emptyList()
        TaskState.QUEUED, TaskState.BACKLOG -> emptyList()
        TaskState.BLOCKED, TaskState.WAITING -> listOf(TaskState.READY to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY)
        TaskState.FAILED -> listOf(TaskState.QUEUED to com.dpsmpx.dpai.core.state.TransitionMode.EXPLICIT)
        TaskState.CANCELLED, TaskState.DONE -> listOf(
            TaskState.BACKLOG to com.dpsmpx.dpai.core.state.TransitionMode.EXPLICIT, TaskState.QUEUED to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY,
        )
        TaskState.COMPLETION_UNVERIFIED -> listOf(
            TaskState.VERIFYING to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY, TaskState.READY to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY,
        )
        else -> return Outcome.Failure(listOf(Diagnostic.error(DiagCode.OPERATION_NOT_ALLOWED, "задача ${t.state}: дождитесь конца проверки", "task $task")))
    }
    val es = mutableListOf<TaskEvent>(TaskEvent.CountersReset(task, now))
    if (t.held) es += TaskEvent.HoldChanged(task, false, now)
    var st = Tasks.applyAll(tasks, es)
    for ((to, mode) in route) {
        when (val r = tasksLogic.move(st, task, to, now,
            reason ?: DiagCode.CANCELLED_BY_USER.takeIf { to == TaskState.READY && t.state == TaskState.BLOCKED }, mode = mode)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> {
                es += r.value
                st = Tasks.applyAll(st, r.value)
            }
        }
    }
    val prepared = beforeCommit?.invoke()
    if (prepared is Outcome.Failure) return prepared
    commitTasks(es)
    return null
}

internal fun Orchestrator.latestPoll(task: TaskId, session: SessionId): ChatEntry? =
    chat(task).lastOrNull { it.role == ChatRole.USER || it.role == ChatRole.ASSISTANT }
        ?.takeIf { it.session == session && it.poll != null }

internal fun Orchestrator.pollSlotMatches(origin: SessionRecord, executor: Executor): Boolean =
    accounts.slots[origin.slot]?.let {
        it.targetId == origin.target && it.configDir == origin.configDir &&
            it.subscriptionId == origin.subscription && it.executor == executor
    } == true

internal fun Orchestrator.parkForPoll(task: TaskId, session: SessionId): Boolean {
    if (latestPoll(task, session)?.poll?.let { it.answer == null } != true || lastWork(task)?.id != session) return false
    val waiting = tasksLogic.move(tasks, task, TaskState.WAITING, clock.now(), DiagCode.CHAT_POLL_WAITING).valueOrNull() ?: return false
    releaseTree(task, session)
    commitTasks(waiting)
    progress(task, NotificationCategory.BLOCKED, "Модель ждёт ответа", "Опрос в чате задачи")
    return true
}

internal fun Orchestrator.activeSessionPoll(session: SessionId): OperationId? {
    val record = sessions.sessions[session]?.takeIf { it.review == null && it.state == SessionState.COMPLETED } ?: return null
    val task = tasks.tasks[record.task]?.takeIf { it.state == TaskState.WAITING && it.lastReason == DiagCode.CHAT_POLL_WAITING } ?: return null
    if (lastWork(task.id)?.id != session) return null
    return latestPoll(task.id, session)?.poll?.takeIf { it.answer == null }?.id
}

internal fun Orchestrator.answerChatPoll(command: Command.AnswerChatPoll): Outcome<TaskState> {
    if (openPoll(command.session) != command.poll) return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "опрос закрыт")
    val record = sessions.sessions.getValue(command.session)
    val entry = latestPoll(record.task, record.id)!!
    val poll = entry.poll!!
    if (!pollSlotMatches(record, poll.executor)) return Outcome.failure(DiagCode.STATE_CONFLICT, "параметры исходного слота изменились")
    val answer = poll.question.answer(command.option, command.text.orEmpty())
        ?.let(Redactor.STANDARD::redact)?.takeIf(poll.question::acceptsAnswer)
        ?: return Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "выберите допустимый ответ")
    val history = chat(record.task).map { if (it == entry) it.copy(poll = poll.copy(answer = answer)) else it }
    val saved = setChat(record.task, history)
    if (saved is Outcome.Failure) return saved
    reopenForTurn(record.task, DiagCode.CHAT_POLL_WAITING)?.let { return it }
    return Outcome.success(tasks.tasks.getValue(record.task).state)
}

internal fun Orchestrator.resumeAnsweredPolls() {
    val pending = tasks.tasks.values.filter { it.state == TaskState.WAITING && !it.held && it.lastReason == DiagCode.CHAT_POLL_WAITING }
    for (task in pending) {
        val origin = lastWork(task.id) ?: continue
        if (latestPoll(task.id, origin.id)?.poll?.answer != null) reopenForTurn(task.id, DiagCode.CHAT_POLL_WAITING)
    }
}

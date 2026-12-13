package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.AgentEvidenceKind
import com.dpsmpx.dpai.contexts.AgentMessageStatus
import com.dpsmpx.dpai.contexts.AgentMessageType
import com.dpsmpx.dpai.contexts.ArchitectureDecision
import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.hashing.ContentHash
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.RequestId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.operation.Actor
import com.dpsmpx.dpai.core.operation.ActorKind
import com.dpsmpx.dpai.core.operation.OperationResult
import com.dpsmpx.dpai.core.operation.Provenance
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.notifications.AnswerCheck
import com.dpsmpx.dpai.notifications.DeepLink
import com.dpsmpx.dpai.notifications.NotificationCategory
import com.dpsmpx.dpai.notifications.NotificationRequest
import com.dpsmpx.dpai.notifications.OptionRole
import com.dpsmpx.dpai.notifications.RequestAction
import com.dpsmpx.dpai.notifications.RequestAnswer
import com.dpsmpx.dpai.notifications.RequestEvent
import com.dpsmpx.dpai.notifications.RequestKind
import com.dpsmpx.dpai.notifications.RequestNotifications
import com.dpsmpx.dpai.notifications.RequestOption
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpai.notifications.UserRequests
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.ACK
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.CANCEL
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.CHANNEL
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.LATER
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.REPLY
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.RETRY
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.VERIFY
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.WAIT_STATES
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.WAIVE
import com.dpsmpx.dpai.orchestrator.requests.RequestPurpose
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.tasks.TaskRecord
import kotlin.time.Duration

// ---- запросы человеку (D-44) ----

/**
 * Сведения о ходе задачи — одно уведомление на задачу: «начата»,
 * «выполнена», «не выполнена» заменяют друг друга, а не копятся (ТЗ, §36).
 */
internal fun Orchestrator.progress(task: TaskId, category: NotificationCategory, title: String, body: String) {
    val t = tasks.tasks[task] ?: return
    notify(NotificationRequest("task:${task.value}:progress", category, "$title: ${t.title}", body, DeepLink.of(DeepLink.Kind.TASK, task), clock.now()))
}

/**
 * Запрос человеку: в журнал, затем уведомлением. По предмету уже ждёт
 * такой же — нового нет. Отказ сборки — в [problems], контур идёт дальше.
 */
internal fun Orchestrator.ask(
    purpose: RequestPurpose,
    kind: RequestKind,
    subject: String,
    title: String,
    body: String,
    options: List<RequestOption>,
    task: TaskId?,
    session: SessionId?,
    ttl: Duration? = requestTtl,
    record: ((UserRequest) -> Unit)? = null,
): Outcome<RequestId> {
    val now = clock.now()
    val r = when (val c = UserRequest.create(ids.next(IdKinds.REQUEST), kind, purpose.code, subject, title, body, options, task, session, now, ttl?.let { now + it })) {
        is Outcome.Failure -> return c.also { problems += Diagnostic.of(DiagCode.INTERNAL_ERROR, "запрос $subject не создан", causes = c.errors) }
        is Outcome.Success -> c.value
    }
    val es = when (val c = UserRequests.create(requests, r)) {
        is Outcome.Failure -> return c
        is Outcome.Success -> c.value
    }
    if (es.isEmpty()) return Outcome.success(requests.pendingFor(subject)!!.id)
    if (record == null) commitRequests(es) else batch {
        commitRequests(es)
        record(r)
    }
    notify(RequestNotifications.of(r))
    return Outcome.success(r.id)
}

internal fun Orchestrator.submitArchitectureProposal(task: TaskId, draft: ArchitectureDecision, session: SessionId? = null): Outcome<RequestId> {
    if (storageBroken || inBatch || externalPause())
        return Outcome.failure(DiagCode.STATE_CONFLICT, "контур задачи временно недоступен")
    val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "задача не найдена")
    if (t.terminal || t.archived || session != null && sessions.sessions[session]?.let { it.task == task && !it.terminal } != true)
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "задача или сессия не допускает новое решение")
    val commit = mergesState.commits[task]?.commit
    val data = JsonObject(draft.json().fields + mapOf("baseCommit" to (commit?.let(::JsonString) ?: JsonNull),
        "taskBasis" to JsonString(architectureBasis(t))))
    val subject = "decision:${task.value}:" + com.dpsmpx.dpai.core.hashing.Hashing.sha256(data).hex
    requests.requests.values.firstOrNull { it.subject == subject && (it.answer != null || !it.terminal) }?.let {
        return Outcome.success(it.id)
    }
    val open = requests.pending.count { it.task == task && it.purpose == RequestPurpose.ARCHITECTURE_DECISION.code }
    if (open >= 3) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "у задачи уже ждут ответа три решения")
    val options = draft.options.mapIndexed { i, option -> RequestOption("option-${i + 1}", option, OptionRole.ACCEPT) } +
        RequestOption("reject", "Отклонить", OptionRole.REJECT)
    return ask(RequestPurpose.ARCHITECTURE_DECISION, RequestKind.CHOICE, subject, "Архитектурное решение",
        listOf(draft.problem, draft.rationale, draft.consequences).joinToString("\n\n"), options, task, session,
        record = { request ->
            recordAgentMessage(task, AgentMessageFields(AgentMessageType.DECISION_REQUEST, AgentMessageStatus.QUEUED,
                sender = session?.value ?: "owner", recipient = "owner", origin = if (session == null) Origin.USER else Origin.MODEL,
                data = JsonObject(data.fields + ("request" to JsonString(request.id.value))),
                evidence = listOfNotNull(TaskCommunication.ref(AgentEvidenceKind.COMMIT, commit))))
        })
}

private fun Orchestrator.acceptArchitectureDecision(request: UserRequest, option: String): Outcome<String> {
    val task = request.task ?: return Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "решение не привязано к задаче")
    val history = communication.page(task, emptyList(), emptyList(), limit = 1, onlyRequest = request.id.value)
    val proposal = when (history) {
        is Outcome.Failure -> return history
        is Outcome.Success -> history.value.singleOrNull()
    } ?: return Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "исходное предложение недоступно")
    val current = tasks.tasks[task]
    if (option != "reject" && (proposal.data.text("baseCommit") != mergesState.commits[task]?.commit ||
        current == null || current.terminal || current.archived ||
        proposal.data.text("taskBasis") != architectureBasis(current)))
        return Outcome.failure(DiagCode.STATE_CONFLICT, "состояние задачи изменилось после предложения")
    return Outcome.success("решение записано в историю задачи")
}

private fun Orchestrator.architectureBasis(task: TaskRecord): String = com.dpsmpx.dpai.core.hashing.Hashing.sha256(
    JsonObject.of("objective" to JsonString(task.objective), "scope" to JsonArray(task.scope.orEmpty().sorted().map(::JsonString)),
        "dependencies" to JsonArray(task.dependencies.map { it.value }.sorted().map(::JsonString))),
).hex

internal fun Orchestrator.taskTitle(task: TaskId) = tasks.tasks[task]?.title ?: task.value

internal fun Orchestrator.askBlocked(task: TaskId, session: SessionId?, why: String) {
    ask(
        RequestPurpose.TASK_BLOCKED, RequestKind.USER_RESOLUTION, "task:${task.value}:blocked",
        "Задача остановлена: ${taskTitle(task)}", "$why. Что делать?",
        listOf(
            RequestOption(RETRY, "Повторить", OptionRole.ACCEPT),
            RequestOption(REPLY, "Ответить", OptionRole.NEUTRAL, needsText = true),
            RequestOption(CANCEL, "Отменить задачу", OptionRole.DESTRUCTIVE),
        ),
        task, session,
    )
}

internal fun Orchestrator.askUnverified(task: TaskId, session: SessionId?) {
    val required = tasks.tasks[task]?.expertAuditRequired == true
    ask(
        RequestPurpose.TASK_UNVERIFIED, RequestKind.USER_RESOLUTION, "task:${task.value}:unverified",
        "Задача без проверки: ${taskTitle(task)}", if (required) "Для критической задачи обязательны проверка и экспертный аудит."
            else "Ход заявил «готово», а проверки нет (D-23). Принять без проверки — записать исключение.",
        buildList {
            add(RequestOption(VERIFY, "Проверить снова", OptionRole.ACCEPT))
            if (!required) add(RequestOption(WAIVE, "Принять без проверки", OptionRole.DESTRUCTIVE))
            add(RequestOption(CANCEL, "Отменить задачу", OptionRole.DESTRUCTIVE))
            add(RequestOption(LATER, "Решу позже", OptionRole.NEUTRAL))
        },
        task, session,
    )
}

internal fun Orchestrator.askRecovery(q: Diagnostic) {
    ask(
        RequestPurpose.RECOVERY, RequestKind.ACKNOWLEDGEMENT, "recovery:${q.code.name}:${q.subject ?: "-"}",
        "Сверка после перезапуска: нужен человек", "${Words.reason(q.code.name)}: ${q.message}",
        listOf(RequestOption(ACK, "Понятно", OptionRole.ACCEPT)), null, null,
    )
}

internal fun Orchestrator.createProbe(kind: RequestKind, ttl: Duration? = requestTtl): Outcome<RequestId> {
    val options = when (kind) {
        RequestKind.QUESTION -> listOf(RequestOption("a", "Вариант A"), RequestOption("b", "Вариант B"), RequestOption("c", "Вариант C"))
        RequestKind.CHOICE -> listOf(RequestOption("fast", "Быстро"), RequestOption("normal", "Обычно"), RequestOption("full", "Полностью"))
        RequestKind.CONFIRMATION -> listOf(RequestOption("yes", "Подтвердить", OptionRole.ACCEPT), RequestOption("no", "Отклонить", OptionRole.REJECT))
        RequestKind.DESTRUCTIVE_CONFIRMATION -> listOf(RequestOption("do", "Удалить", OptionRole.DESTRUCTIVE), RequestOption("no", "Отмена", OptionRole.REJECT))
        RequestKind.TEXT_INPUT -> listOf(RequestOption("send", "Ответить", OptionRole.ACCEPT, needsText = true), RequestOption("no", "Отказаться", OptionRole.REJECT))
        RequestKind.ACKNOWLEDGEMENT -> listOf(RequestOption(ACK, "Понятно", OptionRole.ACCEPT))
        RequestKind.USER_RESOLUTION -> listOf(RequestOption("keep", "Оставить", OptionRole.NEUTRAL), RequestOption("drop", "Сбросить", OptionRole.DESTRUCTIVE))
    }
    val n = requests.requests.values.count { it.purpose == RequestPurpose.PROBE.code } + 1
    return ask(RequestPurpose.PROBE, kind, "probe:$n", "Проверка запросов №$n: ${kind.label}", "Проверочный запрос: ответ только записывается в журнал.", options, null, null, ttl)
}

internal fun Orchestrator.recordDelivery(id: RequestId, channel: String): Outcome<Unit> = when (val r = UserRequests.delivered(requests, id, channel, clock.now())) {
    is Outcome.Failure -> r
    is Outcome.Success -> Outcome.success(Unit).also { commitRequests(r.value) }
}

internal fun Orchestrator.answerRequest(uri: String, text: String?, by: String, channel: String? = null): OperationResult<RequestAnswer> = when (val a = RequestAction.parse(uri)) {
    is Outcome.Failure -> OperationResult.record("request.answer", Provenance(Actor(ActorKind.USER, by)), ids, clock, a)
    is Outcome.Success -> answer(a.value.request, a.value.option, text, a.value.hash, by, channel)
}

internal fun Orchestrator.answerRequest(id: RequestId, option: String, text: String?, hash: ContentHash, by: String, channel: String? = null): OperationResult<RequestAnswer> {
    val r = requests.requests[id]
    val provenance = Provenance(Actor(ActorKind.USER, by), taskId = r?.task, sessionId = r?.session)
    val outcome: Outcome<RequestAnswer> = when (val c = UserRequests.check(requests, id, option, text, hash, clock.now())) {
        is Outcome.Failure -> c.also {
            if (r != null && !r.terminal && r.expired(clock.now())) {
                commitRequests(listOf(RequestEvent.Expired(id, clock.now())))
                requests.requests[id]?.let(::reaskIfWaiting)
            }
        }
        is Outcome.Success -> when (val v = c.value) {
            is AnswerCheck.Repeat -> Outcome.success(v.request.answer!!)
            is AnswerCheck.Apply -> applyAnswer(v, by, channel)
        }
    }
    return OperationResult.record("request.answer", provenance, ids, clock, outcome)
}

private fun Orchestrator.applyAnswer(a: AnswerCheck.Apply, by: String, channel: String?): Outcome<RequestAnswer> {
    val r = a.request
    val effect: Outcome<String> = when (RequestPurpose.of(r.purpose)) {
        RequestPurpose.PROBE, RequestPurpose.RECOVERY -> Outcome.success("записано")
        RequestPurpose.TASK_BLOCKED -> resolveBlocked(r.task!!, a.option.id, a.text)
        RequestPurpose.TASK_UNVERIFIED -> resolveUnverified(r.task!!, a.option.id, by)
        RequestPurpose.TASK_MERGE -> resolveMerge(r.task!!, a.option.id)
        RequestPurpose.TASK_REVIEW -> resolveReview(r.task!!, a.option.id, by)
        RequestPurpose.ARCHITECTURE_DECISION -> acceptArchitectureDecision(r, a.option.id)
        null -> Outcome.failure(DiagCode.UNSUPPORTED, "назначение запроса неизвестно: ${r.purpose}")
    }
    return when (effect) {
        is Outcome.Failure -> effect.also {
            commitRequests(listOf(RequestEvent.Failed(r.id, a.option.id, effect.errors.first().code, clock.now())))
            // Слияние не удалось (конфликт и т. п.) — сразу новый запрос с причиной, а не потерянная кнопка (A-30).
            if (RequestPurpose.of(r.purpose) == RequestPurpose.TASK_MERGE) {
                mergesState.pending.values.firstOrNull { it.task == r.task }?.let { askMerge(it, effect.errors.first().message) }
            }
        }
        is Outcome.Success -> {
            val answer = RequestAnswer(a.option.id, a.text, by, clock.now(), effect.value, channel?.takeIf { CHANNEL.matches(it) })
            commitRequests(listOf(RequestEvent.Answered(r.id, answer)))
            Outcome.success(answer)
        }
    }
}

/** Ждущие (не конечные) сессии задачи — их снимает решение человека. */
internal fun Orchestrator.openSessions(task: TaskId) = sessions.forTask(task).filter { !it.terminal }.sortedBy { it.id.value }

internal fun Orchestrator.resolveBlocked(task: TaskId, option: String, text: String?): Outcome<String> {
    if (openSessions(task).any { it.apiModel != null } || apiRecoveryReason(task) != null)
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-задача требует отдельной сверки жизненного цикла", "task $task")
    val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
    if (t.state != TaskState.BLOCKED) return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "задача уже не BLOCKED: ${t.state}", "task $task")
    val open = openSessions(task)
    return when (option) {
        RETRY, REPLY -> {
            text?.let { say(task, ChatRole.USER, it, open.lastOrNull()?.id) } ?: say(task, ChatRole.EVENT, "блок снят человеком: продолжить")
            // Сессия остановлена — продолжение той же сессии провайдера с ответом человека (handoff MANUAL).
            val next = text?.let { "ответ пользователя: $it" } ?: "пользователь снял блок: продолжить с места остановки"
            for (s in open) if (s.state in WAIT_STATES) handOff(task, s.id, HandoffReason.MANUAL, next) else closeSession(task, s.id)
            if (tasks.tasks.getValue(task).state == TaskState.BLOCKED) {
                commitTasks(ok(tasksLogic.move(tasks, task, TaskState.READY, clock.now(), DiagCode.CANCELLED_BY_USER), "задача снова в очереди").orEmpty())
            }
            Outcome.success(if (text != null) "задача снова в очереди с ответом" else "задача снова в очереди")
        }
        CANCEL -> {
            for (s in open) closeSession(task, s.id)
            commitTasks(ok(tasksLogic.move(tasks, task, TaskState.CANCELLED, clock.now(), DiagCode.CANCELLED_BY_USER), "отмена задачи").orEmpty())
            Outcome.success("задача отменена")
        }
        else -> Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "вариант «$option» не к этому запросу")
    }
}

internal fun Orchestrator.resolveUnverified(task: TaskId, option: String, by: String, why: String = "принято без проверки ответом на запрос"): Outcome<String> {
    val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
    if (t.state != TaskState.COMPLETION_UNVERIFIED) return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "задача уже не COMPLETION_UNVERIFIED: ${t.state}", "task $task")
    return when (option) {
        WAIVE -> when (val c = tasksLogic.complete(tasks, task, clock.now(), by to why)) {
            is Outcome.Failure -> c
            is Outcome.Success -> Outcome.success("задача принята без проверки").also { commitTasks(c.value) }
        }
        CANCEL -> when (val c = tasksLogic.move(tasks, task, TaskState.CANCELLED, clock.now(), DiagCode.CANCELLED_BY_USER)) {
            is Outcome.Failure -> c
            is Outcome.Success -> Outcome.success("задача отменена").also { commitTasks(c.value) }
        }
        LATER -> Outcome.success("решение отложено")
        VERIFY -> when (val v = verifyTask(task)) {
            is Outcome.Failure -> v
            is Outcome.Success -> Outcome.success("проверка: задача ${v.value}")
        }
        else -> Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "вариант «$option» не к этому запросу")
    }
}

/** Сессия задачи снята человеком: `CANCELLED`, аренда и дерево свободны. */
internal fun Orchestrator.closeSession(task: TaskId, session: SessionId) {
    if (sessions.sessions[session]?.apiModel != null) return
    commitSessions(sessionsLogic.transition(sessions, session, SessionState.CANCELLED, clock.now(), DiagCode.CANCELLED_BY_USER).valueOrNull().orEmpty())
    releaseLease(session)
    releaseTree(task, session)
}

/**
 * Такт запросов: истёкшие — `EXPIRED`; запросы о задаче, которая ушла из
 * того состояния, о котором спрашивали, — сняты (ответ больше ничего
 * не решает, кнопка не должна действовать).
 */
internal fun Orchestrator.settleRequests() {
    val now = clock.now()
    // Первый такт после запуска: запросы, истёкшие, пока приложение не работало, — снова, если
    // задача всё ещё ждёт (A-8). Не в `init`: уведомления и поля ниже него там ещё не готовы.
    if (beginRequestRecovery()) {
        requests.requests.values.groupBy { it.subject }.values
            .map { rs -> rs.maxBy { it.createdAt.epochMillis } }
            .sortedBy { it.subject }
            .forEach(::reaskIfWaiting)
    }
    val stale = requests.pending.filter { r ->
        val state = r.task?.let { tasks.tasks[it]?.state }
        when (RequestPurpose.of(r.purpose)) {
            RequestPurpose.TASK_BLOCKED -> state != TaskState.BLOCKED
            RequestPurpose.TASK_UNVERIFIED -> state != TaskState.COMPLETION_UNVERIFIED
            // Слияние (аудит O-02): задача снова в работе — вопрос снят, новая проверка предложит слияние заново.
            RequestPurpose.TASK_MERGE -> state != TaskState.DONE
            // Ревью без итога (D-73): задача ушла из VERIFIED или ревью роли снова идёт — вопрос снят.
            RequestPurpose.TASK_REVIEW -> state != TaskState.VERIFIED || r.task?.let { t -> tasks.tasks[t]?.let { nextReview(it) != null } } == true
            else -> false
        }
    }
    val expired = UserRequests.expire(requests, now)
    val es = expired + stale.filter { !it.expired(now) }.map { RequestEvent.Cancelled(it.id, DiagCode.REQUEST_NOT_PENDING, now) }
    if (es.isNotEmpty()) commitRequests(es)
    expired.mapNotNull { requests.requests[it.request] }.forEach(::reaskIfWaiting)
    askMerges()
}

/**
 * Запрос истёк, а задача всё ещё ждёт человека (блок, «без проверки»,
 * ревью без итога) — тот же вопрос снова (аудит надёжности 2 ноября 2026,
 * A-8): телефон выключен сутки — и задача стояла молча, без уведомления.
 * «Решу позже» — ответ, а не истечение: такой запрос сам не возвращается.
 */
private fun Orchestrator.reaskIfWaiting(r: UserRequest) {
    if (r.state != com.dpsmpx.dpai.notifications.RequestState.EXPIRED || requests.pendingFor(r.subject) != null) return
    val t = r.task?.let { tasks.tasks[it] } ?: return
    if (t.archived) return
    val purpose = RequestPurpose.of(r.purpose) ?: return
    val waits = when (purpose) {
        RequestPurpose.TASK_BLOCKED -> t.state == TaskState.BLOCKED
        RequestPurpose.TASK_UNVERIFIED -> t.state == TaskState.COMPLETION_UNVERIFIED
        RequestPurpose.TASK_REVIEW -> t.state == TaskState.VERIFIED && nextReview(t) == null
        else -> false
    }
    if (waits) ask(purpose, r.kind, r.subject, r.title, r.body, r.options, r.task, r.session)
}

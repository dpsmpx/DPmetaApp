package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.WAIT_STATES
import com.dpsmpx.dpai.storage.document.DocumentStore

internal fun Orchestrator.markQueueUnavailable(task: TaskId, failure: Outcome.Failure) {
    val review = documents?.reviewLastKnownGood(docKey("queued", task), QueuedMessages::isDeliveryPending,
        allowUnreadable = true)?.valueOrNull()
    val messages = review?.content?.let { QueuedMessages.readForRecovery(it).valueOrNull() }
    val recovery = if (review != null && (messages != null || review.content == null))
        QueueRecoveryReview(review.revision, messages.orEmpty(), review.content == null, review.rawSizes)
    else null
    val message = failure.errors.joinToString("; ") { it.code.name + ": " + it.message }
    if (queues.block(task, message, recovery)) {
        problems += Diagnostic.of(DiagCode.STORAGE_CORRUPTED,
            "очередь задачи $task недоступна; исходный документ сохранён", causes = failure.errors)
    }
}

/** Проверяем долговечный снимок перед изменением или доставкой, а не только на экране. */
internal fun Orchestrator.checkedQueued(task: TaskId): Outcome<List<QueuedMessage>> {
    val store = documents ?: return Outcome.success(queues.cached(task).orEmpty())
    val result = when (val read = readQueued(store, task)) {
        is Outcome.Failure -> read
        is Outcome.Success -> {
            val cached = queues.cached(task)
            if (cached != null && cached != read.value) {
                Outcome.failure(DiagCode.STATE_CONFLICT, "очередь изменилась вне текущего контура; нужна сверка")
            } else read
        }
    }
    when (result) {
        is Outcome.Failure -> markQueueUnavailable(task, result)
        is Outcome.Success -> {
            queues.publish(task, result.value)
        }
    }
    return result
}

internal fun Orchestrator.readQueued(store: DocumentStore, task: TaskId): Outcome<List<QueuedMessage>> =
    when (val read = store.read(docKey("queued", task))) {
        is Outcome.Failure -> read
        is Outcome.Success -> {
            if (read.value?.fromLastKnownGood == true) {
                Outcome.failure(DiagCode.STORAGE_CORRUPTED,
                    "восстановлена прежняя копия очереди; нельзя автоматически повторять отправку")
            } else {
                val parsed = read.value?.let { QueuedMessages.fromJson(it.content) } ?: Outcome.success(emptyList())
                when (parsed) {
                    is Outcome.Failure -> parsed
                    is Outcome.Success -> Outcome.success(parsed.value, read.warnings + parsed.warnings)
                }
            }
        }
    }

internal fun Orchestrator.sessionQueue(session: SessionId): List<QueuedMessage> {
    val record = sessions.sessions[session] ?: return emptyList()
    return if (record.review == null && lastWork(record.task)?.id == session) queued(record.task) else emptyList()
}

internal fun Orchestrator.isQueueUnavailable(session: SessionId): Boolean {
    val record = sessions.sessions[session] ?: return false
    return record.review == null && lastWork(record.task)?.id == session &&
        queues.unavailable(record.task)
}

internal fun Orchestrator.sessionQueueRecovery(session: SessionId): QueueRecoveryReview? {
    val record = sessions.sessions[session] ?: return null
    return queues.recovery(record.task)?.takeIf {
        record.apiModel == null && queueUnavailableFor(session)
    }
}

/** Локальный просмотр и экспорт архивов последней рабочей CLI-сессии; не команды агента. */
private fun Orchestrator.queueArchiveTask(session: SessionId, task: TaskId): Boolean {
    val record = sessions.sessions[session] ?: return false
    return record.task == task && record.apiModel == null && record.review == null &&
        lastWork(task)?.id == session && tasks.tasks[task]?.archived == false
}

internal fun Orchestrator.listQueueArchives(session: SessionId, task: TaskId): Outcome<List<String>> {
    if (!queueArchiveTask(session, task)) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "архив другой сессии")
    return documents?.recoveryArchives(docKey("queued", task))
        ?: Outcome.failure(DiagCode.STORAGE_UNAVAILABLE, "хранилище недоступно")
}

internal fun Orchestrator.readQueueArchive(session: SessionId, task: TaskId, revision: String): Outcome<ByteArray> {
    if (!queueArchiveTask(session, task)) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "архив другой сессии")
    return documents?.exportRecoveryArchive(docKey("queued", task), revision)
        ?: Outcome.failure(DiagCode.STORAGE_UNAVAILABLE, "хранилище недоступно")
}

/** Только явная сверка: прежние сообщения архивируются, но не становятся активными. */
internal fun Orchestrator.acknowledgeQueueRecovery(session: SessionId, revision: String): Outcome<Unit> {
    val record = sessions.sessions[session] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии")
    val task = record.task
    if (record.apiModel != null || record.review != null || lastWork(task)?.id != session ||
        tasks.tasks[task]?.archived != false || turnRunning(task))
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "сверка доступна только в свободной последней рабочей CLI-сессии")
    val review = queueRecoveryFor(session)
    if (review == null || review.revision != revision)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "очередь изменилась; откройте сверку снова")
    val store = documents ?: return Outcome.failure(DiagCode.STORAGE_UNAVAILABLE, "хранилище недоступно")
    val saved = store.replaceLastKnownGood(docKey("queued", task), revision, QueuedMessages.toJson(emptyList()),
        QueuedMessages::isDeliveryPending, allowUnreadable = review.rawOnly)
    if (saved is Outcome.Failure) {
        markQueueUnavailable(task, saved)
        return saved
    }
    queues.publish(task, emptyList())
    say(task, ChatRole.EVENT, "сверка очереди завершена: исходные версии сохранены, автоматическая отправка отменена", session)
    return Outcome.success(Unit)
}

internal fun Orchestrator.setQueued(task: TaskId, list: List<QueuedMessage>): Outcome<Unit> {
    // Не перезаписываем неизвестный, устаревший или нечитаемый документ.
    val existing = checkedQueued(task)
    if (existing is Outcome.Failure) return existing
    val saved = saveTaskDocument("queued", task, QueuedMessages.toJson(list))
    if (saved is Outcome.Failure) {
        markQueueUnavailable(task, saved)
        return saved
    }
    queues.publish(task, list)
    return saved
}

internal fun Orchestrator.withdrawQueued(session: SessionId, revision: String, index: Int): Outcome<Unit> {
    val record = sessions.sessions[session] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии")
    val task = record.task
    if (record.review != null || lastWork(task)?.id != session) {
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "отменить отправку можно в последней рабочей сессии")
    }
    val list = when (val queue = checkedQueued(task)) {
        is Outcome.Failure -> return queue
        is Outcome.Success -> queue.value
    }
    if (index !in list.indices || revision != QueuedMessages.revision(list)) {
        return Outcome.failure(DiagCode.STATE_CONFLICT, "Очередь изменилась, сообщение могло уже уйти. Откройте очередь снова")
    }
    val history = chat(task)
    val echo = QueuedMessages.legacyEchoes(list, history)[index]
    if (echo != null) {
        val saved = setChat(task, history.filterIndexed { i, _ -> i != echo && i != echo + 1 })
        if (saved is Outcome.Failure) return saved
    }
    val removed = setQueued(task, list.filterIndexed { i, _ -> i != index })
    if (removed is Outcome.Failure) {
        if (echo != null) setChat(task, history)
        return removed
    }
    say(task, ChatRole.EVENT, "отложенная отправка отменена", session)
    return removed
}

/** Записать намерение до handoff и до любого изменения состояния задачи. */
internal fun Orchestrator.prepareQueueDelivery(task: TaskId, session: SessionId, list: List<QueuedMessage>, next: String,
                                 binding: com.dpsmpx.dpai.contexts.CliFileBinding?): Outcome<Unit> {
    val existing = checkedQueued(task)
    if (existing is Outcome.Failure) return existing
    if (existing.valueOrNull() != list || list.isEmpty())
        return Outcome.failure(DiagCode.STATE_CONFLICT, "очередь изменилась перед передачей")
    if (documents != null) {
        val marked = saveTaskDocument("queued", task, QueuedMessages.toJson(list, deliveryPending = true))
        if (marked is Outcome.Failure) {
            markQueueUnavailable(task, marked)
            return marked
        }
    }
    if (writeHandoff(task, session, HandoffReason.MANUAL, next, binding, requireSaved = documents != null) == null) {
        val failure = Outcome.failure(DiagCode.STORAGE_IO_FAILED, "handoff очереди не сохранён")
        markQueueUnavailable(task, failure)
        return failure
    }
    return Outcome.success(Unit)
}

private fun Orchestrator.recordQueueDelivery(task: TaskId, session: SessionId, list: List<QueuedMessage>) {
    val echoes = QueuedMessages.legacyEchoes(list, chat(task))
    val store = documents
    val cleared = if (store == null) Outcome.success(Unit) else {
        // Отметка обязана совпасть с переданной очередью; неизвестное не заменяется.
        val marked = store.read(docKey("queued", task))
        val doc = marked.valueOrNull()
        if (marked is Outcome.Failure) marked
        else if (doc == null || doc.fromLastKnownGood || !QueuedMessages.isDeliveryPending(doc.content) ||
            QueuedMessages.readForRecovery(doc.content).valueOrNull() != list)
            Outcome.failure(DiagCode.STATE_CONFLICT, "намерение передачи очереди изменилось")
        else saveTaskDocument("queued", task, QueuedMessages.toJson(emptyList()))
    }
    if (cleared is Outcome.Failure) {
        markQueueUnavailable(task, cleared)
    } else {
        queues.publish(task, emptyList())
    }
    val questions = list.mapIndexedNotNull { index, message ->
        if (index in echoes) null else TaskChat.entry(clock.now(), ChatRole.USER, message.text, session)
    }
    // Старые эхо-записи не дублируем и не выдаём неполный набор за переданный запрос.
    val linked = if (echoes.isEmpty()) questions.linkRequest(handoffs.latest(task)) else questions
    say(task, linked + TaskChat.entry(clock.now(), ChatRole.EVENT, QueuedMessages.DELIVERED, session))
}

/**
 * Доставить очередь (D-60): одно сообщение из всех ждавших — новый ход
 * той же сессии провайдера (handoff `MANUAL`, `--resume`), задача снова в
 * плане; модель и усилие — последние заданные. Сессия прервана
 * (`PAUSED`) — handoff как при прерывании; завершена — handoff к ней, без
 * проверки этого хода: работа продолжается.
 */
internal fun Orchestrator.deliverQueued(task: TaskId, session: SessionId, state: SessionState) {
    val list = checkedQueued(task).valueOrNull().orEmpty()
    if (list.isEmpty()) {
        // Старый ход завершается штатно; повреждённая очередь остаётся для сверки.
        if (state == SessionState.PAUSED) handOff(task, session) else finish(task, session)
        return
    }
    val text = list.joinToString("\n\n") { it.text }
    val next = userAction(text)
    val merged = com.dpsmpx.dpai.contexts.CliFileBinding.merge(list.mapNotNull { it.fileBinding })
    val binding = merged.valueOrNull()
    val checked = if (merged is Outcome.Failure) merged else if (binding == null) Outcome.success(Unit) else {
        when (val profile = config.contextProfile()) {
            is Outcome.Failure -> profile
            is Outcome.Success -> checkFileBinding(task, profile.value, binding)
        }
    }
    if (checked is Outcome.Failure || prepareQueueDelivery(task, session, list, next, binding) is Outcome.Failure) {
        // Очередь сохраняется. Текущий ход заканчивается независимо от отказа передачи.
        waiting(task, "Очередь требует повторной сверки или отмены", DiagCode.STATE_CONFLICT)
        if (state == SessionState.PAUSED) handOff(task, session) else finish(task, session)
        return
    }
    if (state == SessionState.PAUSED) {
        completeHandoff(task, session)
    } else {
        releaseTree(task, session)
        commitTasks(ok(tasksLogic.continueLater(tasks, task, clock.now()), "сообщение после хода").orEmpty())
    }
    applyQueuedPolicy(task, list)
    recordQueueDelivery(task, session, list)
}

private fun Orchestrator.applyQueuedPolicy(task: TaskId, list: List<QueuedMessage>) {
    val model = list.lastOrNull { it.model != null }?.model
    val effort = list.lastOrNull { it.effort != null }?.effort
    if (model == null && effort == null) return
    val t = tasks.tasks.getValue(task)
    val policy = runCatching { t.policy.copy(model = model ?: t.policy.model, effort = effort ?: t.policy.effort) }.getOrNull() ?: return
    commitTasks(ok(tasksLogic.setPolicy(tasks, task, policy, clock.now()), "модель запроса из очереди").orEmpty())
}

/**
 * Очередь задачи, чей ход кончился не итогом и не прерыванием (сбой,
 * блок, задача завершена или ждёт проверки): уходит, как только ход
 * снова можно начать — тем же запросом в последнюю сессию (D-60).
 */
internal fun Orchestrator.deliverIdleQueues() {
    for (task in queues.readyTasks()) {
        val list = queued(task).takeIf { it.isNotEmpty() } ?: continue
        if (turnRunning(task)) continue
        val current = tasks.tasks[task] ?: continue
        if (current.held || current.lastReason == DiagCode.CHAT_POLL_WAITING) continue
        val state = current.state
        if (state in setOf(TaskState.RUNNING, TaskState.IMPLEMENTED, TaskState.VERIFYING, TaskState.VERIFIED)) continue
        // Последняя рабочая сессия: сессия ревью (D-73) запросов не принимает.
        val last = lastWork(task) ?: continue
        if (last.apiModel != null || apiRecoveryReason(task) != null) continue
        if (last.state !in WAIT_STATES && !last.terminal) continue
        if (checkedQueued(task).valueOrNull() != list) continue
        // Явный запрос уже приготовил следующий ход этой сессии. Очередь дождётся его конца.
        val handoff = handoffs.latest(task)
        if (handoff?.session == last.id && handoff.reason in setOf(HandoffReason.MANUAL, HandoffReason.TURN_FINISHED)) continue
        val merged = com.dpsmpx.dpai.contexts.CliFileBinding.merge(list.mapNotNull { it.fileBinding })
        if (merged is Outcome.Failure) {
            waiting(task, "Ссылки очереди требуют повторной сверки или отмены", DiagCode.STATE_CONFLICT)
            continue
        }
        val r = sendToSession(last.id, list.joinToString("\n\n") { it.text }, list.lastOrNull { it.model != null }?.model,
            list.lastOrNull { it.effort != null }?.effort, false, echo = false, fileBinding = merged.valueOrNull())
        // sendToSession записывает намерение до handoff. Очистка после принятия;
        // при неизвестном исходе прежняя очередь не доставляется автоматически.
        if (r is Outcome.Success) recordQueueDelivery(task, last.id, list)
    }
}

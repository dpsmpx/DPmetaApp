package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.execution.claude.TurnStatus
import com.dpsmpx.dpai.orchestrator.ChatRole
import com.dpsmpx.dpai.orchestrator.Orchestrator

/** Исполнитель и измеренная модель относятся к сессии ответа, даже после переноса задачи. */
fun taskChat(o: Orchestrator, task: TaskId, selected: SessionId, now: Timestamp): List<ChatLine> {
    val stored = o.chat(task)
    val entries = Screens.chatEntries(stored, o.turnMessages(task), o.tasks.tasks[task])
    // Цель, восстановленная для показа после вытеснения начала ленты, могла относиться к другому ходу.
    return Screens.chat(entries, selected, now, recordedGoal = stored.firstOrNull()?.role == ChatRole.USER) { id ->
        val record = o.sessions.sessions[id]?.takeIf { it.task == task && it.review == null && it.apiModel == null }
            ?: return@chat null
        val executor = o.accounts.slots[record.slot]?.executor
        val model = record.usage.models.keys.singleOrNull()?.takeIf { it.isNotBlank() }
        val label = "CLI · ${executor?.title ?: "?"}"
        if (executor == null || model == null) TrialExecutor("cli:${id.value}", "", "$label · ${id.value.takeLast(6)}")
        else TrialExecutor("cli:${executor.key}", model, "$label · $model")
    }
}

/** Лента ограничена TaskChat.MAX. Делаем выборку только при открытии сравнения. */
fun cliTaskTrials(lines: List<ChatLine>): List<AgentTrial> {
    val sessions = lines.mapNotNull { line ->
        if (line.event && line.session != null && line.cliExecutor != null) line.session to line.cliExecutor else null
    }.toMap()
    return sessions.flatMap { (id, identity) ->
        collectTrials(lines, identity) { it.session == null || it.session == id }
    }.sortedBy { it.position }
}

/** Метрики терминального хода приходят отдельным событием после фрагментов ответа. */
fun cliTrials(lines: List<ChatLine>, executor: String): List<AgentTrial> =
    collectTrials(lines, TrialExecutor("cli", executor, executor)) { it.here }

private fun collectTrials(lines: List<ChatLine>, identity: TrialExecutor, here: (ChatLine) -> Boolean): List<AgentTrial> = buildList {
    var prompt: String? = null
    var poll: TrialPoll? = null
    val answer = StringBuilder()
    for ((index, line) in lines.withIndex()) {
        val request = line.request
        val belongs = here(line)
        if (!belongs || line.mine || request != null) {
            prompt = when {
                !belongs -> null
                request != null && line.event -> request.prompt(lines.subList(0, index).mapNotNull { source ->
                    val link = source.request
                    if (source.mine && link?.handoff == request.handoff) link to source.text else null
                })
                request == null && line.mine && !line.inferredGoal && line.text.isNotBlank() && line.text.length < 16 * 1024 -> line.text
                else -> null
            }
            answer.clear()
            poll = null
            continue
        }
        val question = prompt ?: continue
        if (line.thinking) continue
        if (!line.event) {
            answer.append(line.text)
            line.poll?.let { poll = if (it.answer == null) TrialPoll.OPEN else TrialPoll.ANSWERED }
        }
        if (line.event && line.work != null) {
            // Если финальный блок не уместился в одном фрагменте, TaskChat.addPoll
            // добавляет отдельную карточку сразу после измерений этой же сессии.
            val extra = lines.getOrNull(index + 1)?.takeIf { here(it) && !it.mine && !it.event && !it.thinking }?.poll
            val observed = poll ?: extra?.let { if (it.answer == null) TrialPoll.OPEN else TrialPoll.ANSWERED }
            val finished = if (observed != null) false else line.turnStatus?.let { it == TurnStatus.COMPLETED }
            add(AgentTrial(question, identity.label, answer.toString(), line.work, finished, index + 1, identity,
                poll = observed ?: line.turnStatus?.let { TrialPoll.NONE }))
            prompt = null
            answer.clear()
        }
    }
}

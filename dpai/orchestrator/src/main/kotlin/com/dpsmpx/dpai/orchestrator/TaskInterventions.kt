package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.ids.WorktreeId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.orchestrator.commands.Command

/** Действия в задаче, а не оценка отдельного ответа. Тексты и пути не сохраняются. */
enum class Intervention { PAUSE, RESUME, TRANSFER, QUEUE, WITHDRAW, POLL_REPLY, FILE_EDIT }

private const val FORMAT = "dpai.task-interventions"

/** Вызывается до команды, после проверки ключа повтора. Запись — только при успехе команды. */
internal fun Orchestrator.intervention(command: Command): Pair<TaskId, Intervention>? {
    fun taskOf(id: SessionId) = sessions.sessions[id]?.takeIf { it.apiModel == null }?.task
    return when (command) {
        is Command.Hold -> if (tasks.tasks[command.task]?.held == false) command.task to Intervention.PAUSE else null
        is Command.Resume -> if (tasks.tasks[command.task]?.held == true) command.task to Intervention.RESUME else null
        is Command.StopSession -> taskOf(command.session)?.let { it to Intervention.PAUSE }
        is Command.SendToSession -> taskOf(command.session)?.let { task ->
            when {
                turnRunning(task) -> task to Intervention.QUEUE
                tasks.tasks[task]?.held == true -> task to Intervention.RESUME
                else -> null
            }
        }
        is Command.AnswerChatPoll -> taskOf(command.session)?.let { it to Intervention.POLL_REPLY }
        is Command.WithdrawQueuedMessage -> taskOf(command.session)?.let { it to Intervention.WITHDRAW }
        is Command.Reassign -> taskOf(command.session)?.takeIf {
            tasks.tasks[it]?.excludedSlot != sessions.sessions[command.session]?.slot || turnRunning(it)
        }?.let { it to Intervention.TRANSFER }
        is Command.SetExecutor -> if (tasks.tasks[command.task]?.policy?.executor != command.executor)
            command.task to Intervention.TRANSFER else null
        is Command.MoveTask -> if (pinned(command.task) != command.target) command.task to Intervention.TRANSFER else null
        else -> null
    }
}

/** Читается по запросу экрана под замком проекта. Нет документа — нет наблюдений. */
fun Orchestrator.taskInterventions(task: TaskId): Outcome<Map<Intervention, Long>?> {
    if (task !in tasks.tasks) return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "задача не найдена")
    val store = documents ?: return Outcome.success(null)
    val saved = when (val read = store.read(docKey("interventions", task))) {
        is Outcome.Failure -> return read
        is Outcome.Success -> read.value ?: return Outcome.success(null)
    }
    if (saved.fromLastKnownGood) return Outcome.failure(DiagCode.STORAGE_CORRUPTED, "доступна только старая сводка вмешательств")
    val d = DiagnosticCollector()
    val fields = JsonFields(saved.content, "$", d)
    FormatHeader.read(fields, FORMAT, 1..1, d)
    if (fields.string("project") != config.project.value || fields.string("task") != task.value)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "сводка относится к другой задаче")
    val counts = mutableMapOf<Intervention, Long>()
    for (kind in Intervention.entries) {
        val n = fields.long(kind.name)
        if (n != null && n >= 0) counts[kind] = n
        else d.error(DiagCode.VALUE_INVALID, "неверный счётчик вмешательств", kind.name)
    }
    fields.finish()
    return if (d.hasErrors) Outcome.Failure(d.all) else Outcome.success(counts)
}

/** Сбой статистики не отменяет уже выполненное действие и не разрешает его повтор. */
internal fun Orchestrator.recordIntervention(task: TaskId, kind: Intervention) {
    if (documents == null) return
    val counts = when (val read = taskInterventions(task)) {
        is Outcome.Failure -> { problems += read.errors; return }
        is Outcome.Success -> read.value.orEmpty()
    }
    val data = JsonObject(FormatHeader.write(FORMAT, 1).toMap() + mapOf(
        "project" to JsonString(config.project.value), "task" to JsonString(task.value),
    ) + Intervention.entries.associate { key ->
        val n = counts[key] ?: 0L
        key.name to JsonNumber.of(if (key == kind && n < Long.MAX_VALUE) n + 1 else n)
    })
    saveTaskDocument("interventions", task, data)
}

/** Только после успешной записи изменённого текста под тем же замком, что и допуск редактора. */
fun Orchestrator.recordEditorChange(task: TaskId, tree: WorktreeId) {
    val current = taskWorktree(task) ?: return
    if (current.id == tree && current.owner == null) recordIntervention(task, Intervention.FILE_EDIT)
}

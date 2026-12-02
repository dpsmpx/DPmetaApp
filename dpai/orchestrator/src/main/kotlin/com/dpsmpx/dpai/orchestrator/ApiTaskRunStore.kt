package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.ids.WorktreeId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.storage.document.DocumentStore

/** Только метаданные: никакого prompt, ответа модели, текста файла или ключа API. */
data class ApiTaskRunIdentity(
    val project: ProjectId,
    val task: TaskId,
    val session: SessionId,
    val tree: WorktreeId,
    val target: ExecutionTargetId,
    val model: AiModelRef,
    val bindingHash: String,
) {
    init { require(model.api && model.model != null && bindingHash.matches(Regex("[a-f0-9]{64}"))) }
}

enum class ApiTaskRunPhase {
    /** Намерение записано до сетевого вызова; после смерти процесса исход неизвестен. */
    STARTED,
    /** Модель вернула нормальный ответ; не результат проверки и не DONE. */
    REPORTED,
    /** Отказ, отмена, обрыв или иной неуспех: нужна сверка рабочего дерева. */
    RECONCILE,
}

data class ApiTaskRunRecord(val identity: ApiTaskRunIdentity, val phase: ApiTaskRunPhase, val reason: DiagCode? = null) {
    init { require((phase == ApiTaskRunPhase.RECONCILE) == (reason != null)) }
}

/**
 * Долговечное намерение одного API-хода на сессию. Не создаёт параллельную
 * очередь. После STARTED повтор с тем же session запрещён, даже если
 * приложение умерло до отправки запроса. Решение о продолжении принимает
 * основной контур после сверки, не этот документ. Старую версию после
 * ошибки чтения нельзя считать актуальным подтверждением завершения.
 */
class ApiTaskRunStore(private val documents: DocumentStore) {
    fun read(session: SessionId): Outcome<ApiTaskRunRecord?> = synchronized(lock) { readLocked(session) }

    fun begin(identity: ApiTaskRunIdentity): Outcome<Unit> = synchronized(lock) {
        when (val previous = readLocked(identity.session)) {
            is Outcome.Failure -> previous
            is Outcome.Success -> if (previous.value != null) conflict()
                else save(ApiTaskRunRecord(identity, ApiTaskRunPhase.STARTED))
        }
    }

    fun settle(identity: ApiTaskRunIdentity, reason: DiagCode?): Outcome<Unit> = synchronized(lock) {
        when (val previous = readLocked(identity.session)) {
            is Outcome.Failure -> previous
            is Outcome.Success -> {
                val record = previous.value
                if (record == null || record.identity != identity || record.phase != ApiTaskRunPhase.STARTED) conflict()
                else save(ApiTaskRunRecord(identity, if (reason == null) ApiTaskRunPhase.REPORTED else ApiTaskRunPhase.RECONCILE, reason))
            }
        }
    }

    private fun save(record: ApiTaskRunRecord): Outcome<Unit> = when (val saved = documents.write(key(record.identity.session), encode(record))) {
        is Outcome.Failure -> saved
        is Outcome.Success -> Outcome.success(Unit, saved.diagnostics)
    }

    private fun readLocked(session: SessionId): Outcome<ApiTaskRunRecord?> {
        val document = when (val result = documents.read(key(session))) {
            is Outcome.Failure -> return result
            is Outcome.Success -> {
                if (result.diagnostics.any { it.code == DiagCode.STORAGE_RECOVERED_LKG } || result.value?.fromLastKnownGood == true)
                    return Outcome.failure(DiagCode.STORAGE_CORRUPTED, "версия намерения API-хода восстановлена; требуется ручная сверка")
                result.value ?: return Outcome.success(null)
            }
        }
        return try {
            val record = decode(document.content)
            if (record.identity.session != session) conflict() else Outcome.success(record)
        } catch (_: RuntimeException) { Outcome.failure(DiagCode.STORAGE_CORRUPTED, "неверный документ намерения API-хода") }
    }

    private fun encode(r: ApiTaskRunRecord): JsonObject = with(r.identity) {
        JsonObject.of("format" to JsonString("dpai.api-task-run"), "version" to JsonNumber.of(1),
            "project" to JsonString(project.value), "task" to JsonString(task.value), "session" to JsonString(session.value),
            "tree" to JsonString(tree.value), "target" to JsonString(target.value), "model" to model.json(),
            "binding" to JsonString(bindingHash), "phase" to JsonString(r.phase.name), "reason" to (r.reason?.name?.let(::JsonString) ?: JsonNull))
    }

    private fun decode(o: JsonObject): ApiTaskRunRecord {
        require(o.fields.keys == setOf("format", "version", "project", "task", "session", "tree", "target", "model", "binding", "phase", "reason"))
        fun text(name: String) = (o[name] as JsonString).value
        require(text("format") == "dpai.api-task-run" && o["version"] == JsonNumber.of(1))
        val identity = ApiTaskRunIdentity(
            IdKinds.PROJECT.parse(text("project")).valueOrNull()!!, IdKinds.TASK.parse(text("task")).valueOrNull()!!,
            IdKinds.SESSION.parse(text("session")).valueOrNull()!!, IdKinds.WORKTREE.parse(text("tree")).valueOrNull()!!,
            IdKinds.TARGET.parse(text("target")).valueOrNull()!!, AiModelRef.read(o["model"]!!), text("binding"))
        return ApiTaskRunRecord(identity, ApiTaskRunPhase.valueOf(text("phase")),
            if (o["reason"] == JsonNull) null else DiagCode.valueOf(text("reason")))
    }

    private fun <T> conflict(): Outcome<T> = Outcome.failure(DiagCode.STATE_CONFLICT, "намерение API-сессии уже существует или не соответствует ходу")
    private fun key(session: SessionId) = "api-run-" + session.value.lowercase()

    companion object { private val lock = Any() }
}

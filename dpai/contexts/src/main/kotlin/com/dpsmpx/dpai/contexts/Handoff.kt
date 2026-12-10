package com.dpsmpx.dpai.contexts

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.hashing.ContentHash
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.ContextId
import com.dpsmpx.dpai.core.ids.HandoffId
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.security.Sensitivity

/**
 * Почему создан handoff (ТЗ, §27). D-40: `VERIFICATION_FAILED` — ход
 * заявил «готово», проверка не прошла; `CONTEXT_OVERFLOW` — контекст не
 * влез в окно модели.
 */
enum class HandoffReason { NEAR_LIMIT, MANUAL, TARGET_FAILED, ACCOUNT_EXHAUSTED, APP_STOPPED, PAUSED, TURN_FINISHED, VERIFICATION_FAILED, CONTEXT_OVERFLOW }

/**
 * Handoff (`dpai.handoff` v3/v4; ТЗ, §27; `docs/CONTEXT_MODEL.md`, §5):
 * неизменяемый, хешируемый; минимум полей ТЗ. Всё, что в нём «сделано»
 * или «проверено», — заявление исполнителя, пока его не подтвердила
 * проверка (D-23).
 *
 * D-41: [relevantFiles] — рабочий набор задачи: файлы, которые прежние
 * сессии читали и правили (замер по потоку, а не слова модели), кроме уже
 * названных в [modifiedFiles]; [summary] — итог последнего завершённого
 * хода, как его написал исполнитель (заявление). Оба нужны свежей сессии
 * (контрольная точка): она начинает с известных файлов, а не с поиска по
 * репозиторию.
 */
data class Handoff(
    val id: HandoffId,
    val key: String,
    val reason: HandoffReason,
    val session: SessionId,
    val task: TaskId,
    val project: ProjectId,
    val context: ContextId,
    val contextHash: ContentHash,
    val state: String,
    val completed: List<String>,
    val verified: List<String>,
    val failed: List<String>,
    val warnings: List<String>,
    val openProblems: List<String>,
    val currentAction: String?,
    val nextAction: String,
    val modifiedFiles: List<String>,
    val commit: String?,
    val branch: String?,
    val workspace: String?,
    val createdAt: Timestamp,
    val relevantFiles: List<String> = emptyList(),
    val summary: String? = null,
    val fileBinding: CliFileBinding? = null,
) {
    val hash: ContentHash get() = Hashing.sha256(toJson().fields.filterKeys { it != "hash" }.let(::JsonObject))

    fun toJson(): JsonObject = toJson(if (fileBinding == null) 3 else VERSION)

    /** Документ в виде формата [format]: handoff v1 сверяется со своим хешем (`ContextCodec`). */
    internal fun toJson(format: Int): JsonObject {
        fun list(v: List<String>) = JsonArray(v.map(::JsonString))
        fun opt(v: String?): JsonValue = v?.let(::JsonString) ?: JsonNull
        val body = JsonObject(
            linkedMapOf(
                *FormatHeader.write(FORMAT, format),
                "id" to JsonString(id.value), "key" to JsonString(key), "reason" to JsonString(reason.name),
                "session" to JsonString(session.value), "task" to JsonString(task.value), "project" to JsonString(project.value),
                "context" to JsonString(context.value), "contextHash" to JsonString(contextHash.toString()), "state" to JsonString(state),
                "completed" to list(completed), "verified" to list(verified), "failed" to list(failed), "warnings" to list(warnings),
                "openProblems" to list(openProblems), "currentAction" to opt(currentAction), "nextAction" to JsonString(nextAction),
                "modifiedFiles" to list(modifiedFiles), "commit" to opt(commit), "branch" to opt(branch), "workspace" to opt(workspace),
                "createdAt" to JsonNumber.of(createdAt.epochMillis),
            ).apply {
                if (format >= 3) {
                    put("relevantFiles", list(relevantFiles))
                    put("summary", opt(summary))
                }
                if (format >= 4) put("fileBinding", requireNotNull(fileBinding).json())
            },
        )
        return JsonObject(LinkedHashMap(body.fields).apply { put("hash", JsonString(Hashing.sha256(body).toString())) })
    }

    /**
     * Handoff как источник контекста следующей сессии (уровень `HANDOFF`):
     * текст для Claude — со всеми полями ТЗ, §27. Происхождение — `MODEL`:
     * это заявления прошлой сессии, а не указания оркестратора (T3).
     * [workingSet] = `false` — без итога хода и рабочего набора: сессия
     * провайдера продолжается (`--resume`) и помнит их сама (D-41).
     */
    fun asSource(workingSet: Boolean = true): ContextSource = ContextSource(
        key = "handoff:${id.value}",
        level = SourceLevel.HANDOFF,
        project = project,
        sensitivity = Sensitivity.INTERNAL,
        origin = Origin.MODEL,
        content = buildString {
            appendLine("Состояние: $state")
            section("Сделано (заявлено)", completed)
            section("Проверено", verified)
            section("Не удалось", failed)
            section("Предупреждения", warnings)
            section("Открытые проблемы", openProblems)
            currentAction?.let { appendLine("Текущее действие: $it") }
            appendLine("Следующее действие: $nextAction")
            section("Изменённые файлы", modifiedFiles)
            if (workingSet) {
                section("Файлы, с которыми работали прежние сессии (читать по необходимости, а не искать заново)", relevantFiles)
                summary?.let { appendLine("Итог прошлого хода (со слов исполнителя):"); appendLine(it) }
            }
            listOfNotNull(branch?.let { "ветка $it" }, commit?.let { "коммит $it" }, workspace?.let { "рабочий каталог $it" })
                .takeIf { it.isNotEmpty() }?.let { appendLine("Git: ${it.joinToString(", ")}") }
            append("Сессия: ${session.value}; контекст: ${context.value} ($contextHash)")
        },
    )

    private fun StringBuilder.section(title: String, items: List<String>) {
        if (items.isEmpty()) return
        appendLine("$title:")
        items.forEach { appendLine("- $it") }
    }

    companion object {
        const val FORMAT = "dpai.handoff"
        /**
         * v4: явная привязка живых файловых ссылок (без ссылок сохраняется v3).
         * v3: рабочий набор `relevantFiles` и итог хода `summary` (D-41); v2:
         * причины `VERIFICATION_FAILED`, `CONTEXT_OVERFLOW` (D-40); v1 и v2
         * читаются.
         */
        const val VERSION = 4
    }
}

/**
 * Реестр handoff: повтор создания с тем же ключом — тот же handoff, без
 * второго (ТЗ, §5.4); handoff не меняется — новое состояние — новый
 * handoff.
 */
class Handoffs {
    private val byKey = LinkedHashMap<String, Handoff>()

    @Synchronized
    fun create(h: Handoff): Outcome<Handoff> {
        if (h.key.isBlank() || h.nextAction.isBlank()) return Outcome.failure(DiagCode.VALUE_INVALID, "у handoff нет ключа или следующего действия (ТЗ, §27)", "handoff ${h.id}")
        byKey[h.key]?.let {
            if (it.task != h.task || it.project != h.project) {
                return Outcome.failure(DiagCode.STATE_CONFLICT, "ключ handoff принадлежит другой задаче или проекту")
            }
            return Outcome.success(it, listOf(Diagnostic.info(DiagCode.HANDOFF_ALREADY_EXISTS, "handoff с этим ключом уже создан", "handoff ${it.id}")))
        }
        // Копия списков не позволяет вызывающему изменить хеш уже принятого handoff.
        fun frozen(items: List<String>): List<String> = java.util.Collections.unmodifiableList(ArrayList(items))
        val stored = h.copy(completed = frozen(h.completed), verified = frozen(h.verified), failed = frozen(h.failed),
            warnings = frozen(h.warnings), openProblems = frozen(h.openProblems), modifiedFiles = frozen(h.modifiedFiles),
            relevantFiles = frozen(h.relevantFiles),
            fileBinding = h.fileBinding?.let { it.copy(paths = frozen(it.paths)) })
        byKey[h.key] = stored
        return Outcome.success(stored)
    }

    @Synchronized
    fun latest(task: TaskId): Handoff? =
        // При равном времени решает id (монотонен): два handoff в одну миллисекунду — не наугад.
        byKey.values.filter { it.task == task }.maxWithOrNull(compareBy<Handoff>({ it.createdAt.epochMillis }, { it.id.value }))

    @Synchronized
    fun all(): List<Handoff> = byKey.values.toList()
}

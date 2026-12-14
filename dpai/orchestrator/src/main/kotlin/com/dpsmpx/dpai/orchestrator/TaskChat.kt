package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.chat.PollQuestion
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.execution.claude.TurnStatus

/** Чья запись ленты чата (D-59). */
enum class ChatRole {
    /** Запрос человека: цель задачи, сообщение в сессию, ответ на запрос, повтор с текстом. */
    USER,

    /** Рассуждение модели — кратко: экран показывает его свёрнутым. */
    THINKING,

    /** Текст модели. */
    ASSISTANT,

    /** Событие контура одной строкой: сессия начата на слоте, передана, остановлена. */
    EVENT,
}

/** Запись ленты: [session] — в какой сессии (у цели задачи — нет). */
data class ChatEntry(val at: Timestamp, val role: ChatRole, val text: String, val session: SessionId? = null, val work: ChatWork? = null,
                     val poll: TaskPoll? = null, val turnStatus: TurnStatus? = null,
                     val request: ChatRequestLink? = null)

/** Опрос принадлежит сессии записи и её исполнителю. */
data class TaskPoll(val id: OperationId, val question: PollQuestion, val executor: Executor, val answer: String? = null) {
    internal fun toJson(): JsonObject = JsonObject(linkedMapOf<String, JsonValue>(
        "id" to JsonString(id.value),
        "question" to question.toJson(),
        "executor" to JsonString(executor.key),
    ).apply { answer?.let { put("answer", JsonString(it)) } })

    companion object {
        internal fun read(f: JsonFields): TaskPoll? {
            val id = f.string("id")?.let { IdKinds.OPERATION.parse(it).valueOrNull() }
            val question = f.obj("question")?.let(PollQuestion::read)
            val executor = f.string("executor")?.let(Executor::byKey)
            val answer = f.optString("answer")
            f.finish()
            if (id == null || question == null || executor == null || answer != null && !question.acceptsAnswer(answer)) {
                f.diagnostics.error(DiagCode.VALUE_INVALID, "неверный опрос задачи", f.path)
                return null
            }
            return TaskPoll(id, question, executor, answer)
        }
    }
}

/**
 * Лента чата задачи — документ `dpai.task-chat` v6 (D-59): все её сессии в
 * одном пространстве по порядку — запросы человека, рассуждения и тексты
 * модели, события контура и сводки вызовов в итогах хода.
 * Текст — через редактор секретов (D-14), с пределом длины по роли;
 * хранятся последние [MAX] записей.
 */
object TaskChat {
    const val FORMAT = "dpai.task-chat"
    const val VERSION = 6
    private const val ORIGIN_FORMAT = "dpai.chat-tokens"

    fun origin(tokens: ChatTokens): JsonObject =
        JsonObject(FormatHeader.write(ORIGIN_FORMAT, 1).toMap() + tokens.toJson().fields)

    fun origin(json: JsonObject): Outcome<ChatTokens> {
        val d = DiagnosticCollector()
        val f = JsonFields(json, "$", d)
        FormatHeader.read(f, ORIGIN_FORMAT, 1..1, d) ?: return Outcome.Failure(d.all)
        val tokens = ChatTokens.read(f)
        return if (d.hasErrors) Outcome.Failure(d.all) else Outcome.success(tokens)
    }

    const val MAX = 400

    /** Пределы длины записи: рассуждение — кратко, текст модели — целиком в разумных пределах. */
    fun limit(role: ChatRole): Int = when (role) {
        ChatRole.THINKING -> 4_000
        ChatRole.ASSISTANT -> 32 * 1024
        ChatRole.USER -> 16 * 1024
        ChatRole.EVENT -> 300
    }

    fun entry(at: Timestamp, role: ChatRole, text: String, session: SessionId? = null): ChatEntry {
        val clean = Redactor.STANDARD.redact(text.trim())
        val max = limit(role)
        return ChatEntry(at, role, if (clean.length > max) clean.take(max) + " …" else clean, session)
    }

    fun append(list: List<ChatEntry>, add: List<ChatEntry>): List<ChatEntry> = (list + add.filter { it.text.isNotBlank() || it.work != null || it.poll != null }).takeLast(MAX)

    /** Заменяет завершающий блок в ленте карточкой только после успешного итога всего хода. */
    internal fun addPoll(entries: List<ChatEntry>, session: SessionId, at: Timestamp, result: String,
                         executor: Executor, newId: () -> OperationId): List<ChatEntry> {
        if (PollQuestion.TAG !in result) return entries
        val (prose, question) = PollQuestion.extract(Redactor.STANDARD.redact(result)) ?: return entries
        val poll = TaskPoll(newId(), question, executor)
        val index = entries.indexOfLast { it.session == session && it.role == ChatRole.ASSISTANT }
        if (index >= 0) {
            val entry = entries[index]
            val parsed = PollQuestion.extract(entry.text)
            if (parsed?.second == question) {
                return entries.toMutableList().apply { set(index, entry.copy(text = parsed.first, poll = poll)) }
            }
        }
        return append(entries, listOf(entry(at, ChatRole.ASSISTANT, prose, session).copy(poll = poll)))
    }

    fun toJson(list: List<ChatEntry>): JsonObject = JsonObject(
        linkedMapOf(
            *FormatHeader.write(FORMAT, VERSION),
            "entries" to JsonArray(
                list.map { e ->
                    JsonObject(
                        linkedMapOf<String, JsonValue>(
                            "at" to JsonNumber.of(e.at.epochMillis), "role" to JsonString(e.role.name), "text" to JsonString(e.text),
                        ).apply {
                            e.session?.let { put("session", JsonString(it.value)) }
                            e.work?.let { put("work", it.toJson()) }
                            e.request?.let { put("request", it.toJson()) }
                            e.turnStatus?.let { put("turnStatus", JsonString(it.name)) }
                            e.poll?.let { put("poll", it.toJson()) }
                        },
                    )
                },
            ),
        ),
    )

    fun fromJson(json: JsonObject): Outcome<List<ChatEntry>> {
        val d = DiagnosticCollector()
        val f = JsonFields(json, "$", d)
        val version = FormatHeader.read(f, FORMAT, 1..VERSION, d) ?: return Outcome.Failure(d.all)
        val out = f.array("entries")?.items.orEmpty().mapIndexedNotNull { i, v ->
            (v as? JsonObject)?.let { o ->
                val r = JsonFields(o, "$.entries[$i]", d)
                val at = r.long("at")?.let(::Timestamp)
                val role = r.string("role")?.let { name -> ChatRole.entries.firstOrNull { it.name == name } }
                val text = r.string("text")
                val session = r.optString("session")?.let { IdKinds.SESSION.parse(it).valueOrNull() }
                val work = if (version >= 2) r.optObj("work")?.let(ChatWork::read) else null
                val poll = if (version >= 3) r.optObj("poll")?.let(TaskPoll::read) else null
                val status = if (version < 5) null else r.optString("turnStatus")?.let { name ->
                    TurnStatus.entries.firstOrNull { it.name == name }.also {
                        if (it == null || role != ChatRole.EVENT || session == null || work == null)
                            d.error(DiagCode.VALUE_INVALID, "неверный итог хода или нет измерений сессии", "${r.path}.turnStatus")
                    }
                }
                val request = if (version < 6) null else r.optObj("request")?.let { ChatRequestLink.read(it, role) }
                if (request != null && (session == null || work != null || text.isNullOrBlank()))
                    d.error(DiagCode.VALUE_INVALID, "связь запроса требует сообщения или запуска сессии", "${r.path}.request")
                if (poll != null && (role != ChatRole.ASSISTANT || session == null))
                    d.error(DiagCode.VALUE_INVALID, "опросу нужен ответ рабочей сессии", "${r.path}.poll")
                r.finish()
                if (at != null && role != null && text != null) ChatEntry(at, role, text, session, work, poll, status, request) else null
            }
        }
        f.finish()
        return if (d.hasErrors) Outcome.Failure(d.all) else Outcome.success(out)
    }
}

package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.CliFileBinding
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue

/** Сообщение в сессию, ждущее конца хода (D-60): текст человека, модель и усилие запроса. */
data class QueuedMessage(val text: String, val at: Timestamp, val model: String? = null, val effort: String? = null,
                         val id: OperationId? = null, val fileBinding: CliFileBinding? = null)

/** Только для сверки человеком, не активная очередь. */
data class QueueRecoveryReview(val revision: String, val messages: List<QueuedMessage>, val rawOnly: Boolean = false,
                              val rawSizes: List<Int?> = emptyList())

/**
 * Очередь сообщений задачи — документ `dpai.task-queued` v2/v3 (D-60): ход
 * не прерывается, сообщения уходят в ту же сессию после него;
 * последние [MAX].
 */
object QueuedMessages {
    const val FORMAT = "dpai.task-queued"
    const val VERSION = 4
    const val MAX = 20
    internal const val LEGACY_PENDING = "в очереди: уйдёт в сессию после текущего хода, ход не прерывается"
    internal const val DELIVERED = "сообщение из очереди отправлено в сессию"

    /** Снимок для отмены: индекс нельзя применить к уже изменившейся очереди. */
    fun revision(list: List<QueuedMessage>): String = Hashing.sha256(toJson(list)).hex

    fun toJson(list: List<QueuedMessage>, deliveryPending: Boolean = false): JsonObject = JsonObject(
        linkedMapOf<String, JsonValue>(
            *FormatHeader.write(FORMAT, if (deliveryPending) VERSION else if (list.any { it.fileBinding != null }) 3 else 2),
            "messages" to JsonArray(
                list.map { m ->
                    JsonObject(
                        linkedMapOf<String, JsonValue>("text" to JsonString(m.text), "at" to JsonNumber.of(m.at.epochMillis)).apply {
                            m.model?.let { put("model", JsonString(it)) }
                            m.effort?.let { put("effort", JsonString(it)) }
                            m.id?.let { put("id", JsonString(it.value)) }
                            m.fileBinding?.let { put("fileBinding", it.json()) }
                        },
                    )
                },
            ),
        ).apply { if (deliveryPending) put("delivery", JsonString("pending")) },
    )

    fun isDeliveryPending(json: JsonObject): Boolean =
        json["delivery"] == JsonString("pending") && readForRecovery(json).isSuccess

    fun fromJson(json: JsonObject): Outcome<List<QueuedMessage>> = parse(json, false)

    fun readForRecovery(json: JsonObject): Outcome<List<QueuedMessage>> = parse(json, true)

    private fun parse(json: JsonObject, allowPending: Boolean): Outcome<List<QueuedMessage>> {
        val d = DiagnosticCollector()
        val f = JsonFields(json, "$", d)
        val version = FormatHeader.read(f, FORMAT, 1..VERSION, d) ?: return Outcome.Failure(d.all)
        val delivery = if (version == VERSION) f.string("delivery") else null
        if (version == VERSION && delivery != "pending")
            d.error(DiagCode.VALUE_INVALID, "неизвестное состояние доставки", "$.delivery")
        if (delivery == "pending" && !allowPending)
            d.error(DiagCode.STATE_CONFLICT, "исход доставки очереди неизвестен; нужна ручная сверка", "$.delivery")
        val items = f.array("messages")?.items.orEmpty()
        if (delivery == "pending" && items.isEmpty())
            d.error(DiagCode.VALUE_INVALID, "пустая передаваемая очередь", "$.messages")
        if (items.size > MAX) d.error(DiagCode.VALUE_INVALID, "очередь больше $MAX сообщений", "$.messages")
        val seen = mutableSetOf<OperationId>()
        val out = items.mapIndexedNotNull { i, v ->
            if (v !is JsonObject) {
                d.error(DiagCode.FIELD_TYPE, "ожидался объект сообщения", "$.messages[$i]")
                return@mapIndexedNotNull null
            }
            v.let { o ->
                val r = JsonFields(o, "$.messages[$i]", d)
                val text = r.string("text")
                val at = r.long("at")?.let(::Timestamp)
                val model = r.optString("model")
                val effort = r.optString("effort")
                val id = if (version == 1) null else r.optString("id")?.let { value ->
                    IdKinds.OPERATION.parse(value).valueOrNull() ?: null.also { d.error(DiagCode.ID_INVALID, "ожидался OperationId", "$.messages[$i].id") }
                }
                val binding = if (version >= 3 && r.has("fileBinding")) r.obj("fileBinding")?.let { CliFileBinding.read(it) } else null
                if (binding != null && binding.paths.size > CliFileBinding.MAX_MESSAGE_PATHS)
                    d.error(DiagCode.VALUE_INVALID, "слишком много ссылок в сообщении", "$.messages[$i].fileBinding")
                if (id != null && !seen.add(id)) d.error(DiagCode.VALUE_INVALID, "повтор id сообщения", "$.messages[$i].id")
                if (text != null && text.isBlank()) d.error(DiagCode.VALUE_INVALID, "пустое сообщение очереди", "$.messages[$i].text")
                r.finish()
                if (text != null && at != null) QueuedMessage(text, at, model, effort, id, binding) else null
            }
        }
        f.finish()
        return if (d.hasErrors) Outcome.Failure(d.all) else Outcome.success(out)
    }

    /** V1 дублировала ожидающий вопрос в ленте. Узнаём его по соседней отметке очереди. */
    internal fun legacyEchoes(list: List<QueuedMessage>, chat: List<ChatEntry>): Map<Int, Int> {
        if (list.none { it.id == null }) return emptyMap()
        val boundary = chat.indexOfLast { it.role == ChatRole.EVENT && it.text == DELIVERED }
        val echoes = mutableMapOf<Int, Int>()
        var end = chat.lastIndex
        for (index in list.indices.reversed()) {
            val message = list[index]
            if (message.id != null) continue
            val text = TaskChat.entry(message.at, ChatRole.USER, message.text).text
            val marker = (end downTo maxOf(1, boundary + 2)).firstOrNull { i ->
                val entry = chat[i - 1]
                chat[i].role == ChatRole.EVENT && chat[i].text == LEGACY_PENDING &&
                    entry.role == ChatRole.USER && entry.session == chat[i].session && entry.text == text &&
                    entry.at.epochMillis >= message.at.epochMillis
            } ?: continue
            echoes[index] = marker - 1
            end = marker - 2
        }
        return echoes
    }
}

/** Фоновая команда прошлой сессии (D-66): когда, в какой сессии, что запущено. */
data class BackgroundJob(val at: Timestamp, val session: com.dpsmpx.dpai.core.ids.SessionId, val command: String)

/**
 * Фоновые команды задачи — документ `dpai.task-background` v1 (D-66): что
 * прошлые сессии запустили в фоне; свежая сессия на другом слоте узнаёт о
 * них из контекста. Последние [MAX].
 */
object BackgroundJobs {
    const val FORMAT = "dpai.task-background"
    const val VERSION = 1
    const val MAX = 20

    fun toJson(list: List<BackgroundJob>): JsonObject = JsonObject(
        linkedMapOf(
            *FormatHeader.write(FORMAT, VERSION),
            "jobs" to JsonArray(
                list.map { j ->
                    JsonObject(linkedMapOf<String, JsonValue>("at" to JsonNumber.of(j.at.epochMillis), "session" to JsonString(j.session.value), "command" to JsonString(j.command)))
                },
            ),
        ),
    )

    fun fromJson(json: JsonObject): Outcome<List<BackgroundJob>> {
        val d = DiagnosticCollector()
        val f = JsonFields(json, "$", d)
        FormatHeader.read(f, FORMAT, VERSION..VERSION, d) ?: return Outcome.Failure(d.all)
        val out = f.array("jobs")?.items.orEmpty().mapIndexedNotNull { i, v ->
            (v as? JsonObject)?.let { o ->
                val r = JsonFields(o, "$.jobs[$i]", d)
                val at = r.long("at")?.let(::Timestamp)
                val session = r.string("session")?.let { com.dpsmpx.dpai.core.ids.IdKinds.SESSION.parse(it).valueOrNull() }
                val command = r.string("command")
                r.finish()
                if (at != null && session != null && command != null) BackgroundJob(at, session, command) else null
            }
        }
        f.finish()
        return if (d.hasErrors) Outcome.Failure(d.all) else Outcome.success(out)
    }
}

/** Слот следующего хода задачи по выбору человека (D-66) — документ `dpai.task-pin` v1. */
object TaskPin {
    const val FORMAT = "dpai.task-pin"
    const val VERSION = 1

    fun toJson(target: com.dpsmpx.dpai.core.ids.ExecutionTargetId): JsonObject =
        JsonObject(linkedMapOf(*FormatHeader.write(FORMAT, VERSION), "target" to JsonString(target.value)))

    fun fromJson(json: JsonObject): Outcome<com.dpsmpx.dpai.core.ids.ExecutionTargetId> {
        val d = DiagnosticCollector()
        val f = JsonFields(json, "$", d)
        FormatHeader.read(f, FORMAT, VERSION..VERSION, d) ?: return Outcome.Failure(d.all)
        val t = f.string("target")?.let { com.dpsmpx.dpai.core.ids.IdKinds.TARGET.parse(it).valueOrNull() }
        f.finish()
        return if (d.hasErrors || t == null) Outcome.Failure(d.all) else Outcome.success(t)
    }
}

package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.chat.ChatPoll
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.AccountId
import com.dpsmpx.dpai.core.ids.CorrelationId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.measure.ChatDecisions
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue

/**
 * Как кончилась реплика: [OK] — ответ целиком; [LENGTH] — по пределу
 * длины; [REFUSED] — модель отказалась; [CANCELLED] — прервал человек;
 * [FAILED] — отказ сети или провайдера ([ChatEntry.note]).
 */
enum class EntryStatus { OK, LENGTH, REFUSED, CANCELLED, FAILED }

/** Ссылка на локальную зашифрованную копию. Содержимое не участвует в контексте. */
data class ChatImageReceipt(val id: OperationId, val name: String)

/** Реплика чата; у ответа — модель, расход (если провайдер сообщил) и как он кончился. */
data class ChatEntry(
    val role: ChatRole,
    val text: String,
    val model: String? = null,
    val status: EntryStatus = EntryStatus.OK,
    val note: String? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val contextScope: String? = null,
    val contextSources: Map<String, String?> = emptyMap(),
    val contextCommit: String? = null,
    val work: ChatWork? = null,
    val imported: Boolean = false,
    val poll: ChatPoll? = null,
    val image: ChatImageReceipt? = null,
    /** Последние ответы DeepSeek могут продолжаться в том же чате до закрытия процесса. */
    val deepSeekTurn: DeepSeekTurn? = null,
    val additionalImages: List<ChatImageReceipt> = emptyList(),
    val decisions: ChatDecisions? = null,
) {
    val images: List<ChatImageReceipt> get() = listOfNotNull(image) + additionalImages
    val contextText: String get() = poll?.question?.forContext(text) ?: text

    val chatWork: ChatWork? get() = if (role != ChatRole.ASSISTANT || imported) null
        else work ?: ChatWork(ChatTokens.of(inputTokens, outputTokens), null)
}

/**
 * Разговор с API-профилем (D-98): переписка — в данных приложения, без
 * ключей; в журнал событий и в контекст задач не попадает.
 */
data class Conversation(val id: CorrelationId, val profile: AccountId, val title: String, val entries: List<ChatEntry>,
                        val project: com.dpsmpx.dpai.core.ids.ProjectId? = null, val earlierTokens: ChatTokens = ChatTokens(),
                        val updatedAt: Long = IdKinds.CORRELATION.createdAt(id).epochMillis) {
    /**
     * Переписка для следующего запроса: ответы, прерванные и неудачные, не
     * уходят — модель продолжала бы оборванный или отвергнутый текст;
     * пустые реплики Anthropic отвергает.
     */
    fun context(scope: String? = null): List<ChatMessage> = entries
        .filter { (scope == null || it.contextScope == scope) && it.contextText.isNotBlank() &&
            (it.role == ChatRole.USER || it.status == EntryStatus.OK || it.status == EntryStatus.LENGTH) }
        .map { ChatMessage(it.role, it.contextText) }

    /** Резервируем те же реплики, которые projectContext обязательно оставляет в запросе. */
    fun projectRequest(scope: String, allowLegacy: Boolean, maxMessages: Int, text: String): ProjectRequest {
        val latest = entries.lastOrNull()
        val first = if (maxMessages == 0) null else entries.dropLast(1).firstOrNull {
            it.role == ChatRole.USER && it.contextText.isNotBlank() &&
                (it.contextScope == scope || allowLegacy && it.contextScope == null)
        }
        val required = listOfNotNull(first?.contextText, text)
        val objective = if (first == null || first.contextText == text) text else
            "Исходная цель человека:\n${first.contextText}\nТекущий запрос:\n$text"
        // Источник со ссылками может быть отозван проверкой свежести. Не ссылаемся на него.
        if (objective.length < 512 || latest?.role != ChatRole.USER || latest.contextText != text ||
            !first?.contextSources.isNullOrEmpty()) return ProjectRequest(required, objective)
        val where = if (first == null) "Запрос — последняя реплика человека."
            else "Исходная цель — первая реплика человека, текущий запрос — последняя."
        val digest = Hashing.sha256(JsonArray(required.map(::JsonString))).hex
        return ProjectRequest(required, "$where SHA-256: $digest")
    }

    /** Смена области/байтов отзывает прошлые ответы; история в UI сохраняется полностью. */
    fun projectContext(scope: String, hashes: Map<String, String?>, allowLegacy: Boolean, maxMessages: Int,
        maxChars: Int, maxTokens: Long, commit: String? = null, commitVerified: Boolean = true): Outcome<ProjectChatContext> {
        val candidates = entries.withIndex().filter { (i, e) ->
            e.contextText.isNotBlank() && (e.role == ChatRole.USER || e.status == EntryStatus.OK || e.status == EntryStatus.LENGTH) &&
                (i == entries.lastIndex && e.role == ChatRole.USER || e.contextScope == scope && (e.role == ChatRole.USER || commitVerified && e.contextCommit == commit) && e.contextSources.all { (p, h) -> hashes.containsKey(p) && hashes[p] == h } ||
                    allowLegacy && e.contextScope == null && e.role == ChatRole.USER)
        }
        val latest = candidates.lastOrNull()?.takeIf { it.value.role == ChatRole.USER }
            ?: return Outcome.failure(DiagCode.VALUE_INVALID, "нет текущего запроса человека")
        fun wire(e: ChatEntry) = com.dpsmpx.dpai.core.serialization.CanonicalJson.write(JsonString(e.contextText))
        var chars = maxChars - wire(latest.value).length
        var tokens = maxTokens - com.dpsmpx.dpai.contexts.TokenEstimate.of(wire(latest.value))
        if (chars < 0 || tokens < 0) return Outcome.failure(DiagCode.CONTEXT_BUDGET_EXCEEDED, "текущий запрос человека превышает бюджет контекста")
        val chosen = linkedSetOf(latest)
        // Первая цель + недавнее; старые промежуточные ответы остаются в журнале, не в каждом запросе.
        val first = candidates.firstOrNull { it.value.role == ChatRole.USER }
        if (maxMessages > 0 && first != null && first != latest && (wire(first.value).length > chars ||
            com.dpsmpx.dpai.contexts.TokenEstimate.of(wire(first.value)) > tokens))
            return Outcome.failure(DiagCode.CONTEXT_BUDGET_EXCEEDED, "исходная цель вместе с текущим запросом не помещается в бюджет")
        val ranked = listOfNotNull(first?.takeIf { maxMessages > 0 }) + candidates.dropLast(1).takeLast(maxMessages).asReversed()
        for (e in ranked.distinct()) {
            if (e in chosen || chosen.size >= maxMessages + 1) continue
            val text = wire(e.value)
            val cost = com.dpsmpx.dpai.contexts.TokenEstimate.of(text)
            if (text.length <= chars && cost <= tokens) { chosen += e; chars -= text.length; tokens -= cost }
        }
        val messages = chosen.sortedBy { it.index }.map { ChatMessage(it.value.role, it.value.contextText, it.value.deepSeekTurn) }
        val sources = chosen.flatMap { it.value.contextSources.entries }.associate { it.key to it.value }
        return Outcome.success(ProjectChatContext(messages, entries.size - messages.size, sources))
    }

    /** Новая реплика закрывает предыдущий вопрос. Повторная отправка того же выбора невозможна. */
    fun answerPoll(id: OperationId, option: Int?, freeText: String): Pair<Conversation, String>? {
        val entry = entries.lastOrNull() ?: return null
        val poll = entry.poll?.takeIf { it.id == id } ?: return null
        val (answered, text) = poll.reply(option, freeText) ?: return null
        return copy(entries = entries.dropLast(1) + entry.copy(poll = answered)) to text
    }

    val tokens: ChatTokens get() = entries.tokensSince(earlierTokens)

    fun plus(e: ChatEntry): Conversation {
        val all = entries + e
        val retained = all.takeLast(ChatBook.MAX_ENTRIES)
        val recent = retained.size - DeepSeekChat.RECENT_ENTRIES
        return copy(entries = retained.mapIndexed { index, entry ->
            if (index < recent && entry.deepSeekTurn != null) entry.copy(deepSeekTurn = null) else entry
        }, earlierTokens = all.dropLast(ChatBook.MAX_ENTRIES).tokensSince(earlierTokens))
    }

    companion object {
        /** Заголовок — начало первой реплики человека. */
        fun title(firstMessage: String): String = firstMessage.replace(Regex("\\s+"), " ").trim().let { if (it.length > 60) it.take(60) + "…" else it }
    }
}

private fun List<ChatEntry>.tokensSince(initial: ChatTokens): ChatTokens =
    fold(initial) { sum, entry -> entry.chatWork?.let { sum + it.tokens } ?: sum }

data class ProjectRequest(val required: List<String>, val objective: String)

data class ProjectChatContext(val messages: List<ChatMessage>, val omitted: Int, val sources: Map<String, String?>)

/**
 * Переписка чатов — документ `dpai.api-chats` v9, читает v1–v8 (`docs/DATA_MODEL.md`).
 * Пределы держат документ небольшим: старые разговоры и реплики
 * вытесняются новыми; текст длиннее [MAX_TEXT] обрезается при записи.
 */
object ChatBook {
    const val FORMAT = "dpai.api-chats"
    const val VERSION = 9
    const val MAX_CONVERSATIONS = 50
    const val MAX_ENTRIES = 400
    const val MAX_TEXT = 200_000

    fun toJson(conversations: List<Conversation>): JsonObject = JsonObject(
        linkedMapOf(
            *FormatHeader.write(FORMAT, VERSION),
            "conversations" to JsonArray(
                conversations.takeLast(MAX_CONVERSATIONS).map { c ->
                    JsonObject(linkedMapOf<String, JsonValue>(
                        "id" to JsonString(c.id.value),
                        "profile" to JsonString(c.profile.value),
                        "title" to JsonString(c.title),
                        "updatedAt" to JsonNumber.of(c.updatedAt),
                        "entries" to JsonArray(c.entries.takeLast(MAX_ENTRIES).map(::entry)),
                    ).also { fields ->
                        c.project?.let { fields["project"] = JsonString(it.value) }
                        val earlier = c.entries.dropLast(MAX_ENTRIES).tokensSince(c.earlierTokens)
                        if (!earlier.empty) fields["earlierTokens"] = earlier.toJson()
                    })
                },
            ),
        ),
    )

    private fun entry(e: ChatEntry): JsonObject = JsonObject(
        linkedMapOf<String, JsonValue>(
            "role" to JsonString(e.role.name.lowercase()),
            "text" to JsonString(e.text.take(MAX_TEXT)),
            "status" to JsonString(e.status.name.lowercase()),
        ).also { m ->
            e.model?.let { m["model"] = JsonString(it) }
            e.note?.let { m["note"] = JsonString(it) }
            e.inputTokens?.let { m["inputTokens"] = JsonNumber.of(it) }
            e.outputTokens?.let { m["outputTokens"] = JsonNumber.of(it) }
            e.decisions?.let {
                m["decisions"] = JsonObject.of("approved" to JsonNumber.of(it.approved),
                    "declined" to JsonNumber.of(it.declined), "unanswered" to JsonNumber.of(it.unanswered))
            }
            e.work?.let { m["work"] = it.toJson() }
            e.poll?.let { m["poll"] = it.toJson() }
            e.image?.let { m["image"] = imageJson(it) }
            if (e.additionalImages.isNotEmpty()) m["additionalImages"] = JsonArray(e.additionalImages.map(::imageJson))
            if (e.imported) m["imported"] = JsonBool(true)
            e.contextScope?.let { m["contextScope"] = JsonString(it) }
            e.contextCommit?.let { m["contextCommit"] = JsonString(it) }
            if (e.contextSources.isNotEmpty()) m["contextSources"] = JsonObject(e.contextSources.mapValues { (_, hash) -> hash?.let(::JsonString) ?: com.dpsmpx.dpai.core.serialization.JsonNull })
        },
    )

    private fun imageJson(ref: ChatImageReceipt): JsonObject =
        JsonObject.of("id" to JsonString(ref.id.value), "name" to JsonString(ref.name))

    /** Чтение строгое (D-09): находка в любом разговоре — отказ с путём, а не молча урезанная переписка. */
    fun fromJson(value: JsonValue): Outcome<List<Conversation>> {
        val d = DiagnosticCollector()
        val f = JsonFields.root(value, d) ?: return Outcome.Failure(d.all)
        val version = FormatHeader.read(f, FORMAT, 1..VERSION, d) ?: return Outcome.Failure(d.all)
        val items = f.array("conversations")?.items.orEmpty()
        f.finish()
        val out = items.takeLast(MAX_CONVERSATIONS).mapIndexedNotNull { i, item ->
            val at = "$.conversations[$i]"
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null.also { d.error(DiagCode.FIELD_TYPE, "ожидался объект", at) }
            val c = JsonFields(obj, at, d)
            val id = c.string("id")?.let { IdKinds.CORRELATION.parse(it).valueOrNull() }
            val profile = c.string("profile")?.let { IdKinds.ACCOUNT.parse(it).valueOrNull() }
            val title = c.string("title")
            val projectText = c.optString("project")
            if (version == 1 && projectText != null) d.error(DiagCode.VALUE_INVALID, "привязка проекта требует версии 2", "$at.project")
            val project = projectText?.let { IdKinds.PROJECT.parse(it).valueOrNull() }
            if (projectText != null && project == null) d.error(DiagCode.VALUE_INVALID, "неверный id проекта разговора", "$at.project")
            val updated = if (version >= 7) c.optLong("updatedAt") else null
            val earlier = if (version >= 4) c.optObj("earlierTokens")?.let(ChatTokens::read) ?: ChatTokens() else ChatTokens()
            val entries = c.array("entries")?.items.orEmpty().mapIndexedNotNull { j, e -> entry(e, "$at.entries[$j]", version, d) }
            c.finish()
            if (id == null || profile == null || title == null) {
                d.error(DiagCode.VALUE_INVALID, "разговор неполон или id чужого вида", at)
                null
            } else {
                Conversation(id, profile, title, entries.takeLast(MAX_ENTRIES), project, entries.dropLast(MAX_ENTRIES).tokensSince(earlier),
                    updated ?: IdKinds.CORRELATION.createdAt(id).epochMillis)
            }
        }
        return if (d.hasErrors) Outcome.Failure(d.all) else Outcome.success(out)
    }

    private fun entry(v: JsonValue, at: String, version: Int, d: DiagnosticCollector): ChatEntry? {
        val obj = v as? JsonObject ?: return null.also { d.error(DiagCode.FIELD_TYPE, "ожидался объект", at) }
        val e = JsonFields(obj, at, d)
        val role = e.string("role")?.let { r -> ChatRole.entries.firstOrNull { it.name.lowercase() == r } }
        val text = e.string("text")
        val status = e.string("status")?.let { s -> EntryStatus.entries.firstOrNull { it.name.lowercase() == s } }
        val model = e.optString("model")
        val note = e.optString("note")
        val input = e.optLong("inputTokens")
        val output = e.optLong("outputTokens")
        val work = if (version >= 4) e.optObj("work")?.let(ChatWork::read) else null
        val imported = version >= 4 && e.optBoolean("imported") == true
        val decisions = if (version >= 9) e.optObj("decisions")?.let { fields ->
            val approved = fields.int("approved")
            val declined = fields.int("declined")
            val unanswered = fields.int("unanswered")
            fields.finish()
            if (role != ChatRole.ASSISTANT || imported || approved == null || declined == null || unanswered == null ||
                minOf(approved, declined, unanswered) < 0) {
                d.error(DiagCode.VALUE_INVALID, "неверные счётчики разрешений хода", "$at.decisions")
                null
            } else ChatDecisions(approved, declined, unanswered)
        } else null
        val poll = if (version >= 5) e.optObj("poll")?.let(ChatPoll::read) else null
        if (poll != null && (role != ChatRole.ASSISTANT || status != EntryStatus.OK || imported || model.isNullOrBlank()))
            d.error(DiagCode.VALUE_INVALID, "вопросу нужен завершённый ответ модели", "$at.poll")
        fun readImage(fields: JsonFields, path: String): ChatImageReceipt? {
            val id = fields.string("id")?.let { IdKinds.OPERATION.parse(it).valueOrNull() }
            val name = fields.string("name")
            fields.finish()
            return if (role != ChatRole.USER || id == null || name.isNullOrBlank() || name.length > 255 || name.any(Char::isISOControl)) {
                d.error(DiagCode.VALUE_INVALID, "неверная ссылка на изображение чата", path)
                null
            } else ChatImageReceipt(id, name)
        }
        val image = if (version >= 7) e.optObj("image")?.let { readImage(it, "$at.image") } else null
        val additional = if (version >= 8) e.raw("additionalImages", required = false)?.let { raw ->
            if (raw !is JsonArray || raw.items.size + (if (image == null) 0 else 1) > ApiChatOptions.MAX_BINARY_ATTACHMENTS) {
                d.error(DiagCode.VALUE_INVALID, "неверное число изображений чата", "$at.additionalImages")
                emptyList()
            } else raw.items.mapIndexedNotNull { i, item ->
                val path = "$at.additionalImages[$i]"
                val fields = item as? JsonObject
                if (fields == null) {
                    d.error(DiagCode.FIELD_TYPE, "ожидался объект", path)
                    null
                } else readImage(JsonFields(fields, path, d), path)
            }
        }.orEmpty() else emptyList()
        val receipts = listOfNotNull(image) + additional
        if (receipts.map { it.id }.distinct().size != receipts.size)
            d.error(DiagCode.VALUE_INVALID, "повтор ссылки на изображение чата", "$at.additionalImages")
        val contextScope = e.optString("contextScope")
        val contextCommit = e.optString("contextCommit")
        if (contextCommit != null && (contextScope == null || !contextCommit.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}"))))
            d.error(DiagCode.VALUE_INVALID, "неверный commit контекста", at)
        val rawSources = e.raw("contextSources", required = false)
        val contextSources = linkedMapOf<String, String?>()
        if (rawSources != null) {
            if (rawSources !is JsonObject || rawSources.fields.size > 128) d.error(DiagCode.FIELD_TYPE, "неверные ссылки контекста", at)
            else for ((path, hash) in rawSources.fields) {
                val value = (hash as? JsonString)?.value
                if (!com.dpsmpx.dpai.contexts.ContextProfile.path(path) || hash != com.dpsmpx.dpai.core.serialization.JsonNull && value?.matches(Regex("[a-f0-9]{64}")) != true)
                    d.error(DiagCode.VALUE_INVALID, "неверный путь или хеш источника", at)
                else contextSources[path] = value
            }
        }
        if (contextScope != null && !contextScope.matches(Regex("[a-f0-9]{64}")) || contextScope == null && contextSources.isNotEmpty() ||
            version < 3 && (contextScope != null || rawSources != null || contextCommit != null)) d.error(DiagCode.VALUE_INVALID, "неверная привязка контекста реплики", at)
        e.finish()
        if (role == null || text == null || status == null) {
            d.error(DiagCode.VALUE_INVALID, "реплика неполна или значение не из перечня", at)
            return null
        }
        return ChatEntry(role, text, model, status, note, input, output, contextScope, contextSources, contextCommit, work, imported, poll, image, additionalImages = additional, decisions = decisions)
    }
}

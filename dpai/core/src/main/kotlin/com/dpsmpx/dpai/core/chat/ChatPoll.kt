package com.dpsmpx.dpai.core.chat

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.ids.AccountId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue

/** Вопрос из завершённого ответа модели. У вариантов нет побочных действий. */
data class PollQuestion(val text: String, val options: List<String>, val allowText: Boolean) {
    fun answer(option: Int?, freeText: String): String? =
        if (option == null) freeText.trim().takeIf { allowText && validAnswer(it) }
        else options.getOrNull(option)

    fun acceptsAnswer(value: String): Boolean = validAnswer(value) && (allowText || value in options)

    fun replyText(answer: String): String = "Ответ на вопрос «$text»:\n$answer"

    fun forContext(prose: String = ""): String = buildString {
        if (prose.isNotBlank()) append(prose).append("\n\n")
        append(text)
        options.forEachIndexed { i, label -> append("\n${i + 1}. $label") }
    }

    companion object {
        const val MAX_ANSWER = 1000
        private const val MAX_PAYLOAD = 4096
        private const val MAX_REPLY_CHARS = 200_000
        const val TAG = "dpai-poll"
        private val fence = Regex("(?m)^ {0,3}(`{3,}|~{3,})([^\r\n]*)\r?$")

        val prompt = """
            When the user needs to choose how to proceed, you may end your final answer with one
            top-level code block tagged $TAG. Put only a JSON object in it:
            ```$TAG
            {"question":"One question","options":["First option","Second option"],"allowText":true}
            ```
            Use the user's language and 2–6 distinct options of up to 120 characters, with
            a question of up to 500 characters. Stop and wait for the user's reply.
            This is a chat question. Use the standard approval flow for any action that needs authorization.
        """.trimIndent()

        /** Распознаём один завершающий блок, не пример внутри другого ограждения. */
        fun extract(text: String): Pair<String, PollQuestion>? {
            if (text.length > MAX_REPLY_CHARS || TAG !in text) return null
            var opened: MatchResult? = null
            var poll = false
            for (line in fence.findAll(text)) {
                val marks = line.groupValues[1]
                val info = line.groupValues[2]
                val start = opened
                if (start == null) {
                    if (marks[0] == '`' && '`' in info) continue
                    opened = line
                    poll = marks == "```" && line.value.startsWith(marks) && info.trim() == TAG
                } else if (marks.first() == start.groupValues[1].first() &&
                    marks.length >= start.groupValues[1].length && info.isBlank()) {
                    if (poll) {
                        if ((line.range.last + 1 until text.length).any { !text[it].isWhitespace() }) return null
                        val from = start.range.last + 1
                        if (line.range.first - from > MAX_PAYLOAD) return null
                        val payload = text.substring(from, line.range.first).trim()
                        val diagnostics = DiagnosticCollector()
                        val json = JsonParser().parse(payload).valueOrNull() ?: return null
                        val fields = JsonFields.root(json, diagnostics) ?: return null
                        val question = read(fields) ?: return null
                        return text.substring(0, start.range.first).trimEnd() to question
                    }
                    opened = null
                }
            }
            return null
        }

        internal fun validAnswer(value: String): Boolean =
            value.length in 1..MAX_ANSWER && value == value.trim() &&
                value.none { it.isISOControl() && it != '\n' && it != '\r' && it != '\t' }

        fun read(f: JsonFields): PollQuestion? {
            val question = f.string("question")?.trim()
            val values = f.array("options")?.items.orEmpty()
            val options = values.mapNotNull { (it as? JsonString)?.value?.trim() }
            val allowText = f.boolean("allowText")
            f.finish()
            if (question.isNullOrEmpty() || question.length > 500 || question.any(Char::isISOControl) ||
                options.size != values.size || options.size !in 2..6 || options.distinct().size != options.size ||
                options.any { it.isEmpty() || it.length > 120 || it.any(Char::isISOControl) } || allowText == null) {
                f.diagnostics.error(DiagCode.VALUE_INVALID, "неверный вопрос или варианты ответа", f.path)
                return null
            }
            return if (f.diagnostics.hasErrors) null else PollQuestion(question, options, allowText)
        }
    }

    fun toJson(): JsonObject = JsonObject.of(
        "question" to JsonString(text),
        "options" to JsonArray(options.map(::JsonString)),
        "allowText" to JsonBool(allowText),
    )
}

/** Идентификатор и привязку исполнителя присваивает приложение, без API-ключей. */
data class ChatPoll(
    val id: OperationId,
    val question: PollQuestion,
    val profile: AccountId,
    val binding: String,
    val effort: String?,
    val answer: String? = null,
) {
    fun reply(option: Int?, freeText: String): Pair<ChatPoll, String>? {
        if (answer != null) return null
        val selected = question.answer(option, freeText) ?: return null
        return copy(answer = selected) to question.replyText(selected)
    }

    fun toJson(): JsonObject = JsonObject(linkedMapOf<String, JsonValue>(
        "id" to JsonString(id.value),
        "question" to question.toJson(),
        "profile" to JsonString(profile.value),
        "binding" to JsonString(binding),
    ).apply {
        effort?.let { put("effort", JsonString(it)) }
        answer?.let { put("answer", JsonString(it)) }
    })

    companion object {
        private val bindingHash = Regex("[0-9a-f]{64}")

        fun read(f: JsonFields): ChatPoll? {
            val id = f.string("id")?.let { IdKinds.OPERATION.parse(it).valueOrNull() }
            val question = f.obj("question")?.let(PollQuestion::read)
            val profile = f.string("profile")?.let { IdKinds.ACCOUNT.parse(it).valueOrNull() }
            val binding = f.string("binding")
            val effort = f.optString("effort")
            val answer = f.optString("answer")
            f.finish()
            if (id == null || question == null || profile == null || binding == null || !bindingHash.matches(binding) ||
                answer != null && !question.acceptsAnswer(answer)) {
                f.diagnostics.error(DiagCode.VALUE_INVALID, "неверная запись вопроса", f.path)
                return null
            }
            return ChatPoll(id, question, profile, binding, effort, answer)
        }
    }
}

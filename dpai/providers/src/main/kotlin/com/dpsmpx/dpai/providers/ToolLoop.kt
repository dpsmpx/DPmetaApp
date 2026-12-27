package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonValue

/** Цикл API-инструментов (D-221): до завершения ответа или явной отмены, без счётчика раундов. */
internal object ToolLoop {
    const val MAX_CALLS = 64
    const val MAX_RESULT = 32_768
    private val NAME = Regex("[A-Za-z0-9_-]{1,64}")

    data class Round(val text: String, val stop: StopKind, val reason: String?, val input: Long?, val output: Long?,
        val echo: JsonValue, val calls: List<ToolCall>, val useTools: Boolean, val cacheRead: Long? = null)

    fun run(messages: MutableList<JsonValue>, tools: List<ToolSpec>, cancel: Cancel, onText: (String) -> Unit,
        turn: (List<JsonValue>) -> Outcome<Round>, results: (List<Pair<ToolCall, ToolResult>>) -> JsonValue,
        execute: (ToolCall) -> ToolResult, onUsage: ((Long?, Long?) -> Unit)? = null,
        onRequestUsage: ((ChatUsage) -> Unit)? = null, failedRoundLimit: Int? = null,
        inputBudget: ContextInputBudget? = null): Outcome<ChatReply> {
        if (tools.size > MAX_CALLS || tools.any { !NAME.matches(it.name) } || tools.map { it.name }.toSet().size != tools.size) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "неверный каталог инструментов")
        }
        val text = StringBuilder()
        val usage = ToolRoundUsage(onUsage, onRequestUsage)
        val repeated = FailedToolRounds(failedRoundLimit)
        val sent = SentResults(results)
        while (true) {
            if (cancel.cancelled) return cancelled()
            var reply = turn(messages)
            // Бюджет проверяется до отправки: сжатый запрос можно повторить без лишнего расхода (D-230).
            while (reply.overBudget() && sent.shrink(messages)) reply = turn(messages)
            val round = when (val r = reply) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
            usage.record(ChatUsage.of(round.input, round.output, round.cacheRead))
            if (cancel.cancelled) return cancelled()
            if (round.text.isNotEmpty()) {
                val piece = (if (text.isNotEmpty()) "\n\n" else "") + round.text
                text.append(piece); onText(piece)
                if (cancel.cancelled) return cancelled()
            }
            if (!round.useTools || round.calls.isEmpty()) return Outcome.success(ChatReply(text.toString(), round.stop, round.reason, usage.total()))
            // Весь ответ проверяется до первого побочного эффекта; id однозначен внутри этого ответа.
            if (round.calls.size > MAX_CALLS || round.calls.any { it.id.isBlank() || it.id.length > 256 } || round.calls.map { it.id }.toSet().size != round.calls.size) {
                return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "неверные или повторные вызовы инструментов")
            }
            val values = round.calls.map { call ->
                if (cancel.cancelled) return cancelled()
                val result = if (tools.none { it.name == call.name }) ToolResult("нет такого инструмента", true)
                    else runCatching { execute(call) }.getOrElse { ToolResult("сбой инструмента: ${it.javaClass.simpleName}", true) }
                if (cancel.cancelled) return cancelled()
                call to result.excerpt(MAX_RESULT)
            }
            repeated.check(values)?.let { return it }
            val bounded = budgetResults(values, MAX_RESULT, inputBudget)
            if (sent.circles(bounded)) return circles()
            messages += round.echo
            sent.add(messages, bounded)
        }
    }

    fun circles() = Outcome.failure(DiagCode.LOOP_DETECTED,
        "модель по кругу запрашивает то, что не помещается в бюджет контекста; увеличьте бюджет или сузьте задачу")

    private fun cancelled() = Outcome.failure(DiagCode.CANCELLED_BY_USER, "ход API прерван")

    fun schema(tool: ToolSpec) = JsonObject.of("name" to jstr(tool.name), "description" to jstr(tool.description), "parameters" to tool.inputSchema)
}

internal fun Outcome<*>.overBudget(): Boolean =
    this is Outcome.Failure && errors.any { it.code == DiagCode.CONTEXT_BUDGET_EXCEEDED }

/** Сокращаем только копию для провайдера. Полный вывод не записывается в историю. */
internal fun ToolResult.excerpt(limit: Int): ToolResult {
    if (keep || text.length <= limit) return this
    val fingerprint = if (isError) " #${com.dpsmpx.dpai.core.hashing.Hashing.sha256(text).hex.take(16)}" else ""
    val marker = "\n[… неполный вывод$fingerprint, середина пропущена. Не повторяй действие ради вывода …]\n"
    val room = limit - marker.length
    if (room < 2) return copy(text = "…".take(limit))
    var end = room / 2
    var start = text.length - (room - end)
    if (text[end - 1].isHighSurrogate()) end--
    if (text[start].isLowSurrogate()) start++
    // Не выдаём хеш целого файла вместе с усечённым результатом (D-230).
    return copy(text = (text.take(end) + marker + text.substring(start)).replace(FILE_DIGEST, "[хеш скрыт]"))
}

private val FILE_DIGEST = Regex("[a-f0-9]{64}")

/** В пределах раунда короткие ответы оставляем целиком, остаток делим между длинными. */
internal fun budgetResults(values: List<Pair<ToolCall, ToolResult>>, limit: Int,
                           budget: ContextInputBudget?): List<Pair<ToolCall, ToolResult>> {
    var remaining = if (budget == null) limit else minOf(limit, budget.maxChars / 2)
    if (values.sumOf { it.second.text.length.toLong() } <= remaining.toLong()) return values
    // Обязательные пакеты не сокращаются даже при первом ограничении результата.
    remaining = (remaining.toLong() - values.filter { it.second.keep }.sumOf { it.second.text.length.toLong() }).coerceAtLeast(0).toInt()
    val output = values.toMutableList()
    val order = values.indices.filterNot { values[it].second.keep }.sortedBy { values[it].second.text.length }
    for ((rank, index) in order.withIndex()) {
        val (call, result) = values[index]
        val part = result.excerpt(remaining / (order.size - rank))
        output[index] = call to part
        remaining -= part.text.length
    }
    return output
}

/** Только целиком неудачные раунды. Успех хотя бы одного инструмента разрывает цепочку. */
internal class FailedToolRounds(private val limit: Int?) {
    private val recent = ArrayDeque<List<String>>()

    fun check(results: List<Pair<ToolCall, ToolResult>>): Outcome.Failure? {
        val threshold = limit ?: return null
        if (results.isEmpty() || results.any { !it.second.isError }) {
            recent.clear()
            return null
        }
        // Идентификаторы и порядок параллельных вызовов провайдер может менять.
        val key = results.map { (call, result) ->
            com.dpsmpx.dpai.core.hashing.Hashing.sha256(JsonObject.of(
                "name" to jstr(call.name), "input" to call.input, "error" to jstr(result.text),
                "exit" to jstr(result.exitCode?.toString().orEmpty()),
            )).hex
        }.sorted()
        recent.addLast(key)
        val repeats = threshold.coerceAtLeast(1)
        if (recent.size.toLong() > 4L * repeats) recent.removeFirst()
        for (period in 1..minOf(4, recent.size / repeats)) {
            val from = recent.size - period * repeats
            if ((from + period until recent.size).all { recent[it] == recent[it - period] }) {
                return Outcome.failure(DiagCode.LOOP_DETECTED,
                    "Повторяются ошибки инструментов (цикл из $period раундов). Проверьте причину перед продолжением.")
            }
        }
        return null
    }
}

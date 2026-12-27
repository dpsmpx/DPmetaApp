package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonValue

/**
 * Итоги инструментов, уже положенные в запрос (D-230). Не влезли в бюджет —
 * прежние убираются целиком, свежие укорачиваются: ход продолжается. Реплики и
 * вызовы модели, её подписи рассуждений и результаты с [ToolResult.keep] не меняются.
 */
internal class SentResults(private val encode: (List<Pair<ToolCall, ToolResult>>) -> JsonValue) {
    private class Round(val index: Int, val fresh: List<Pair<ToolCall, ToolResult>>,
        var sent: List<Pair<ToolCall, ToolResult>> = fresh)

    private val rounds = mutableListOf<Round>()
    private val removed = HashMap<String, Int>()

    /** Модель по кругу просит только то, что уже дважды убиралось: дальше запросы тратятся впустую. */
    fun circles(values: List<Pair<ToolCall, ToolResult>>): Boolean =
        values.isNotEmpty() && values.all { (removed[key(it)] ?: 0) >= 2 }

    fun add(messages: MutableList<JsonValue>, values: List<Pair<ToolCall, ToolResult>>) {
        rounds += Round(messages.size, values)
        messages += encode(values)
    }

    /** Один шаг сжатия; false — сжимать больше нечего. */
    fun shrink(messages: MutableList<JsonValue>): Boolean {
        val latest = rounds.lastOrNull() ?: return false
        for (round in rounds.dropLast(1)) {
            val changed = replace(messages, round) { pair ->
                if (pair.second.text.length <= STUB.length) pair.second else {
                    removed.merge(key(round.fresh.first { it.first.id == pair.first.id }), 1, Int::plus)
                    pair.second.copy(text = STUB)
                }
            }
            if (changed) return true
        }
        val longest = latest.sent.filterNot { it.second.keep }.maxOfOrNull { it.second.text.length } ?: return false
        if (longest <= SHORTEST) return false
        val limit = maxOf(SHORTEST, longest / 2)
        // Отрывок не даёт права на запись: без sha256 файл нельзя заменить по неполному чтению.
        return replace(messages, latest) { (_, result) ->
            if (result.text.length <= limit) result
            else result.excerpt(limit)
        }
    }

    private fun replace(messages: MutableList<JsonValue>, round: Round,
                        change: (Pair<ToolCall, ToolResult>) -> ToolResult): Boolean {
        val next = round.sent.map { pair -> pair.first to if (pair.second.keep) pair.second else change(pair) }
        if (next == round.sent) return false
        round.sent = next
        messages[round.index] = encode(next)
        return true
    }

    private fun key(pair: Pair<ToolCall, ToolResult>): String = Hashing.sha256(JsonObject.of(
        "name" to jstr(pair.first.name), "input" to pair.first.input, "result" to jstr(pair.second.text),
    )).hex

    private companion object {
        const val SHORTEST = 600
        const val STUB = "[Итог убран из запроса, чтобы уложиться в бюджет контекста. " +
            "Если он снова нужен, вызови инструмент ещё раз; не записывай файлы по памяти.]"
    }
}

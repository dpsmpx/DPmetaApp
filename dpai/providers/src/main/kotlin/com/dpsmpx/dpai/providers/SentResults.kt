package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue

/**
 * Итоги инструментов, уже положенные в запрос (D-230). Не влезли в бюджет —
 * прежние убираются целиком, свежие укорачиваются: ход продолжается. Реплики и
 * вызовы модели, её подписи рассуждений и результаты с [ToolResult.keep] не меняются.
 */
internal class SentResults(private val encode: (List<Pair<ToolCall, ToolResult>>) -> JsonValue) {
    private class Round(val index: Int, val fresh: List<Pair<ToolCall, ToolResult>>) {
        val pages = fresh.map(::readPage)
        var current = fresh
        var sent = emptyList<Pair<ToolCall, ToolResult>>()
    }

    private val visible = hashSetOf<ReadPage>()
    private val rounds = mutableListOf<Round>()
    private val removed = HashMap<String, Int>()

    /** Модель по кругу просит только то, что уже дважды убиралось: дальше запросы тратятся впустую. */
    fun circles(values: List<Pair<ToolCall, ToolResult>>): Boolean =
        values.isNotEmpty() && values.all { (removed[key(it)] ?: 0) >= 2 }

    fun add(messages: MutableList<JsonValue>, values: List<Pair<ToolCall, ToolResult>>) {
        val round = Round(messages.size, values)
        rounds += round
        round.sent = compact(round)
        messages += encode(round.sent)
    }

    // Первую копию оставляем на месте, чтобы не менять уже отправленный префикс.
    private fun compact(round: Round) = round.current.mapIndexed { i, pair ->
        val page = round.pages[i]
        if (page == null || pair.second != round.fresh[i].second || visible.add(page)) pair
        else pair.first to page.repeat
    }

    /** Один шаг сжатия; false — сжимать больше нечего. */
    fun shrink(messages: MutableList<JsonValue>): Boolean {
        val latest = rounds.lastOrNull() ?: return false
        for (round in rounds.dropLast(1)) {
            val changed = replace(messages, round) { pair ->
                if (pair.second.text.length <= STUB.length) pair.second else pair.second.copy(text = STUB)
            }
            if (changed) return true
        }
        val longest = latest.current.filterNot { it.second.keep }.maxOfOrNull { it.second.text.length } ?: return false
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
        val previous = round.current
        val next = previous.map { pair -> pair.first to if (pair.second.keep) pair.second else change(pair) }
        if (next == previous) return false
        round.current = next
        // После вытеснения оригинала следующая копия становится полной. Ссылок на отрывки нет.
        visible.clear()
        for (item in rounds) {
            val sent = compact(item)
            if (sent != item.sent) {
                item.sent = sent
                messages[item.index] = encode(sent)
            }
        }
        if (round !== rounds.last()) for (i in next.indices) {
            val page = round.pages[i]
            if (previous[i] != next[i] && (page == null || page !in visible))
                removed.merge(key(round.fresh[i]), 1, Int::plus)
        }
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

/** Только заново выполненное чтение той же страницы с теми же аргументами и полным ответом. */
private data class ReadPage(val input: JsonObject, val full: ToolResult, val repeat: ToolResult)

private val PAGE_DIGEST = Regex("[a-f0-9]{64}")

private fun readPage(pair: Pair<ToolCall, ToolResult>): ReadPage? {
    val (call, result) = pair
    if (call.name != "read_file" || result.keep || result.isError || result.exitCode != null ||
        result.text.length < 1024 || call.input["path"] !is JsonString) return null
    val page = JsonParser().parse(result.text).valueOrNull() as? JsonObject ?: return null
    val digest = (page["sha256"] as? JsonString)?.value ?: return null
    if (!PAGE_DIGEST.matches(digest) || page["content"] !is JsonString || page["offset"] !is JsonNumber ||
        page["nextOffset"] !is JsonNumber || page["complete"] !is JsonBool) return null
    val notice = "Страница перечитана без изменений. См. полный ответ read_file выше с теми же sha256 и offset."
    val summary = CanonicalJson.write(JsonObject(page.fields - "content" + ("reusedContent" to jstr(notice))))
    if (summary.length >= result.text.length) return null
    return ReadPage(call.input, result, result.copy(text = summary))
}

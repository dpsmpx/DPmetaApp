package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.Handoff
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.HandoffId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString

/**
 * Один запрос на один handoff. Части 1..count — записи человека в старой
 * сессии, часть 0 — событие запуска новой. Связь не дублирует текст.
 */
data class ChatRequestLink(val handoff: HandoffId, val part: Int, val count: Int) {
    internal fun toJson() = JsonObject.of(
        "handoff" to JsonString(handoff.value),
        "part" to JsonNumber.of(part.toLong()),
        "count" to JsonNumber.of(count.toLong()),
    )

    /** Старая часть могла выпасть из окна ленты. Суффикс очереди не является запросом. */
    fun prompt(parts: List<Pair<ChatRequestLink, String>>): String? {
        if (part != 0 || parts.size != count || count !in 1..QueuedMessages.MAX) return null
        for ((i, item) in parts.withIndex()) {
            if (item.first != copy(part = i + 1) || item.second.isBlank()) return null
        }
        return parts.joinToString("\n\n") { it.second }
    }

    companion object {
        internal fun read(f: JsonFields, role: ChatRole?): ChatRequestLink? {
            val id = f.string("handoff")?.let { IdKinds.HANDOFF.parse(it).valueOrNull() }
            val part = f.int("part")
            val count = f.int("count")
            f.finish()
            if (id == null || part == null || count == null || count !in 1..QueuedMessages.MAX ||
                !(role == ChatRole.EVENT && part == 0 || role == ChatRole.USER && part in 1..count)) {
                f.diagnostics.error(DiagCode.VALUE_INVALID, "неверная связь запроса с ходом", f.path)
                return null
            }
            return ChatRequestLink(id, part, count)
        }
    }
}

internal fun userAction(text: String) = "запрос пользователя: $text"

/** После редактирования секретов и ограничения длины запрос может уже отличаться от отправленного. */
internal fun List<ChatEntry>.linkRequest(handoff: Handoff?): List<ChatEntry> {
    if (handoff == null || size !in 1..QueuedMessages.MAX ||
        any { it.role != ChatRole.USER || it.session != handoff.session } ||
        handoff.nextAction != userAction(joinToString("\n\n") { it.text })) return this
    return mapIndexed { index, entry -> entry.copy(request = ChatRequestLink(handoff.id, index + 1, size)) }
}

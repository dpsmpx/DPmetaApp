package com.dpsmpx.dpai.core.measure

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonValue

/** Известная часть расхода. Неизвестное количество не заменяется нулём (D-13). */
data class ChatTokens(val known: Long? = null, val incomplete: Boolean = false) {
    init {
        require(known == null || known >= 0) { "расход меньше нуля" }
    }

    val empty: Boolean get() = known == null && !incomplete

    operator fun plus(other: ChatTokens): ChatTokens {
        val a = known
        val b = other.known
        val overflow = a != null && b != null && a > Long.MAX_VALUE - b
        val sum = when {
            a == null -> b
            b == null -> a
            overflow -> Long.MAX_VALUE
            else -> a + b
        }
        return ChatTokens(sum, incomplete || other.incomplete || overflow)
    }

    fun toJson(): JsonObject = JsonObject(buildMap<String, JsonValue> {
        known?.let { put("known", JsonNumber.of(it)) }
        if (incomplete) put("incomplete", JsonBool(true))
    })

    companion object {
        fun of(vararg parts: Long?): ChatTokens = parts.fold(ChatTokens()) { total, part ->
            total + if (part == null || part < 0) ChatTokens(incomplete = true) else ChatTokens(part)
        }

        fun read(fields: JsonFields): ChatTokens {
            val known = fields.optLong("known")
            val incomplete = fields.optBoolean("incomplete") ?: false
            if (known != null && known < 0) fields.diagnostics.error(DiagCode.VALUE_INVALID, "расход меньше нуля", fields.path)
            fields.finish()
            return ChatTokens(known?.takeIf { it >= 0 }, incomplete)
        }
    }
}

data class ChatWork(val tokens: ChatTokens, val durationMs: Long?, val tools: ChatTools? = null) {
    fun toJson(): JsonObject = JsonObject(buildMap<String, JsonValue> {
        put("tokens", tokens.toJson())
        durationMs?.let { put("durationMs", JsonNumber.of(it)) }
        tools?.let { put("tools", it.toJson()) }
    })

    companion object {
        fun read(fields: JsonFields): ChatWork {
            val tokens = fields.obj("tokens")?.let(ChatTokens::read) ?: ChatTokens(incomplete = true)
            val duration = fields.optLong("durationMs")
            if (duration != null && duration < 0) fields.diagnostics.error(DiagCode.VALUE_INVALID, "длительность меньше нуля", fields.path)
            val tools = fields.optObj("tools")?.let(ChatTools::read)
            fields.finish()
            return ChatWork(tokens, duration?.takeIf { it >= 0 }, tools)
        }
    }
}

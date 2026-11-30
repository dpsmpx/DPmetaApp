package com.dpsmpx.dpai.core.measure

import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue

enum class ChatToolState { UNKNOWN, FINISHED, FAILED, STOPPED }

/** Поля для истории. Вход и содержимое результата не сохраняются. */
data class ChatToolCall(
    val name: String,
    val purpose: String?,
    val command: Boolean,
    val state: ChatToolState = ChatToolState.UNKNOWN,
    val durationMs: Long? = null,
    val resultBytes: Long? = null,
    val exitCode: Long? = null,
)

data class ChatTools(
    val tools: Long,
    val commands: Long,
    val calls: List<ChatToolCall>,
    val elapsedMs: Long? = null,
    val sumMs: Long? = null,
    val partial: Boolean = false,
) {
    val omitted: Long get() = tools + commands - calls.size

    fun toJson(): JsonObject = JsonObject(buildMap<String, JsonValue> {
        put("tools", JsonNumber.of(tools))
        put("commands", JsonNumber.of(commands))
        put("calls", JsonArray(calls.map { call ->
            JsonObject(buildMap<String, JsonValue> {
                put("name", JsonString(call.name))
                put("command", JsonBool(call.command))
                put("state", JsonString(call.state.name))
                call.purpose?.let { put("purpose", JsonString(it)) }
                call.durationMs?.let { put("durationMs", JsonNumber.of(it)) }
                call.resultBytes?.let { put("resultBytes", JsonNumber.of(it)) }
                call.exitCode?.let { put("exitCode", JsonNumber.of(it)) }
            })
        }))
        elapsedMs?.let { put("elapsedMs", JsonNumber.of(it)) }
        sumMs?.let { put("sumMs", JsonNumber.of(it)) }
        if (partial) put("partial", JsonBool(true))
    })

    companion object {
        private const val MAX_PURPOSE = 220
        private val NAME = Regex("[A-Za-z0-9_.:-]{1,100}")

        fun read(f: JsonFields): ChatTools? {
            val tools = f.long("tools")
            val commands = f.long("commands")
            val elapsed = f.optLong("elapsedMs")
            val sum = f.optLong("sumMs")
            val partial = f.optBoolean("partial") == true
            val items = f.array("calls")?.items.orEmpty()
            val calls = items.mapIndexedNotNull { i, item ->
                val path = "${f.path}.calls[$i]"
                val obj = item as? JsonObject ?: return@mapIndexedNotNull null.also {
                    f.diagnostics.error(DiagCode.FIELD_TYPE, "ожидался вызов инструмента", path)
                }
                val row = JsonFields(obj, path, f.diagnostics)
                val name = row.string("name")
                val purpose = row.optString("purpose")
                val command = row.boolean("command")
                val state = row.string("state")?.let { raw -> ChatToolState.entries.firstOrNull { it.name == raw } }
                val duration = row.optLong("durationMs")
                val bytes = row.optLong("resultBytes")
                val exitCode = row.optLong("exitCode")
                row.finish()
                if (name == null || name != "?" && !NAME.matches(name) || purpose != null && (purpose.length > MAX_PURPOSE || purpose.any(Char::isISOControl)) ||
                    command == null || state == null || duration != null && duration < 0 || bytes != null && bytes < 0) {
                    f.diagnostics.error(DiagCode.VALUE_INVALID, "неверный вызов инструмента", path)
                    null
                } else ChatToolCall(name, purpose, command, state, duration, bytes, exitCode)
            }
            f.finish()
            val observedCommands = calls.count { it.command }
            if (tools == null || commands == null || tools < calls.size - observedCommands || commands < observedCommands ||
                tools > Long.MAX_VALUE - commands || elapsed != null && (elapsed < 0 || sum != null && elapsed > sum) ||
                sum != null && sum < 0 || calls.size != items.size) {
                f.diagnostics.error(DiagCode.VALUE_INVALID, "неверная сводка инструментов", f.path)
                return null
            }
            return ChatTools(tools, commands, calls, elapsed, sum, partial)
        }
    }

    /**
     * Наблюдения в порядке поступления на одном потоке. Часы используются только у
     * запусков, которые делает приложение. Интервалы с пересечением входят в общее
     * время один раз. Снимок текущего хода может показать только первые строки.
     */
    class Recorder(private val clock: Clock? = null) {
        class Handle internal constructor(internal val index: Int, internal val started: Long?) {
            internal var finished = false
        }

        private val calls = mutableListOf<ChatToolCall>()
        private var tools = 0L
        private var commands = 0L
        private var active = 0L
        private var busySince = 0L
        private var busyNanos = 0L
        private var sumNanos = 0L

        fun begin(name: String, purpose: String? = null, command: Boolean = false): Handle {
            if (command) commands++ else tools++
            val index = calls.size
            val safeName = Redactor.STANDARD.redact(name).takeIf(NAME::matches) ?: "?"
            val safePurpose = purpose?.let { Redactor.STANDARD.redact(it).map { c -> if (c.isISOControl()) ' ' else c }.joinToString("").trim() }
                ?.take(MAX_PURPOSE)?.takeIf(String::isNotBlank)
            calls += ChatToolCall(safeName, safePurpose, command)
            val started = clock?.monotonicNanos()
            if (active++ == 0L && started != null) busySince = started
            return Handle(index, started)
        }

        fun finish(handle: Handle, state: ChatToolState, resultBytes: Long? = null, exitCode: Long? = null) {
            check(!handle.finished)
            handle.finished = true
            val ended = clock?.monotonicNanos()
            val duration = if (ended != null && handle.started != null) (ended - handle.started).coerceAtLeast(0) else null
            if (--active == 0L && ended != null) busyNanos += (ended - busySince).coerceAtLeast(0)
            if (duration != null) sumNanos += duration
            calls[handle.index] = calls[handle.index].copy(state = state, durationMs = duration?.div(1_000_000),
                resultBytes = resultBytes, exitCode = exitCode)
        }

        fun snapshot(partial: Boolean = false, maxRows: Int = Int.MAX_VALUE): ChatTools? {
            if (tools == 0L && commands == 0L && !partial) return null
            val timed = clock != null && active == 0L && !partial
            return ChatTools(tools, commands, calls.take(maxRows),
                busyNanos.div(1_000_000).takeIf { timed }, sumNanos.div(1_000_000).takeIf { timed }, partial)
        }
    }
}

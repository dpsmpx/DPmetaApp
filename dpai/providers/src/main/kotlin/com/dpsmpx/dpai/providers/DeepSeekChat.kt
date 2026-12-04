package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.AccountId
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonValue

/** Дословные ответы и результаты инструментов DeepSeek доступны только адаптеру и только в памяти. */
class DeepSeekTurn internal constructor(
    internal val binding: DeepSeekChat.Binding,
    internal val userHash: String,
    internal val answerHash: String,
    internal val messages: List<JsonValue>,
)

internal object DeepSeekChat {
    private val models = setOf("deepseek-flash", "deepseek-v4-pro", "deepseek-v4-flash", "deepseek-v4-flash-vision-exp")
    val efforts = listOf("none", "low", "high", "max")
    private const val MAX_CONTINUATION = 48 * 1024
    const val RECENT_ENTRIES = 6

    data class Binding(val profile: AccountId, val endpoint: String, val model: String, val scope: String)

    fun supports(profile: ApiProfile, model: String): Boolean = profile.kind == ProviderKind.OPENAI_COMPATIBLE &&
        (profile.baseUrl == ApiPresets.DEEPSEEK_BASE_URL || profile.baseUrl == "https://${ApiPresets.DEEPSEEK_HOST}") && model in models

    fun parameters(body: MutableMap<String, JsonValue>, effort: String?) {
        body["thinking"] = JsonObject.of("type" to jstr(if (effort == "none") "disabled" else "enabled"))
        effort?.takeUnless { it == "none" }?.let { body["reasoning_effort"] = jstr(it) }
    }

    fun binding(profile: ApiProfile, request: ChatRequest): Binding? = request.continuationScope?.let {
        Binding(profile.id, profile.baseUrl, request.model, it)
    }

    fun remember(binding: Binding?, request: ChatRequest, reply: ChatReply, messages: List<JsonValue>): DeepSeekTurn? {
        val user = request.messages.lastOrNull()?.takeIf { it.role == ChatRole.USER } ?: return null
        if (binding == null || reply.stop != StopKind.END || reply.text.isBlank() ||
            messages.lastOrNull().obj()?.get("reasoning_content").str() == null ||
            CanonicalJson.write(JsonArray(messages)).length > MAX_CONTINUATION
        ) return null
        return DeepSeekTurn(binding, Hashing.sha256(user.text).hex, Hashing.sha256(reply.text).hex, messages)
    }

    /** Прошлые сообщения без подходящего ответа DeepSeek передаются как справка в новом запросе. */
    fun history(history: List<ChatMessage>, binding: Binding?, reuse: Boolean): List<JsonValue>? {
        val current = history.lastOrNull()?.takeIf { it.role == ChatRole.USER } ?: return null
        val turns = ArrayDeque<Pair<ChatMessage, DeepSeekTurn>>()
        var first = history.lastIndex
        if (reuse && binding != null) {
            while (first >= 2 && turns.size < RECENT_ENTRIES / 2) {
                val user = history[first - 2]
                val assistant = history[first - 1]
                val turn = assistant.deepSeekTurn ?: break
                if (user.role != ChatRole.USER || assistant.role != ChatRole.ASSISTANT || turn.binding != binding ||
                    turn.userHash != Hashing.sha256(user.text).hex || turn.answerHash != Hashing.sha256(assistant.text).hex
                ) break
                turns.addFirst(user to turn)
                first -= 2
            }
        }
        val question = if (first == 0) current.text else buildString {
            appendLine("Предыдущие реплики разговора для справки:")
            for (entry in history.take(first)) {
                appendLine(if (entry.role == ChatRole.USER) "Человек" else "Ассистент")
                for (line in entry.text.lineSequence()) appendLine("> $line")
            }
            appendLine()
            appendLine("Текущий запрос:")
            append(current.text)
        }
        return buildList {
            for ((user, turn) in turns) {
                add(userMessage(user.text))
                addAll(turn.messages)
            }
            add(userMessage(question))
        }
    }

    private fun userMessage(text: String) = JsonObject.of("role" to jstr("user"), "content" to jstr(text))
}

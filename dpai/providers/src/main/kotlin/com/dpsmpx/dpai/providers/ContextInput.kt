package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.contexts.TokenEstimate
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonValue

data class ChatContextUpdate(val messages: List<ChatMessage>, val system: String)

/**
 * Меняем только начальную историю и системный пакет. Вызовы и ответы инструментов этого
 * хода остаются у провайдера с прежними id, подписями и индексами для сжатия (D-230).
 */
internal class ToolRoundContext(
    private var request: ChatRequest,
    private var prefix: List<JsonValue>,
    private val encode: (ChatRequest) -> List<JsonValue>,
) {
    private var failure: Outcome.Failure? = null
    var refreshed = false
        private set

    fun <T> turn(send: (ChatRequest, List<JsonValue>) -> Outcome<T>): (List<JsonValue>) -> Outcome<T> = round@{ rounds ->
        // Сжатие вывода инструментов не исправляет отказ сборки обязательного пакета.
        failure?.let { return@round it }
        when (val update = request.refreshContext?.invoke()) {
            is Outcome.Failure -> return@round update.also { failure = it }
            is Outcome.Success -> update.value?.let { fresh ->
                request = request.copy(messages = fresh.messages, system = fresh.system)
                prefix = encode(request)
                refreshed = true
            }
            null -> Unit
        }
        send(request, prefix + rounds)
    }
}

/** Бюджет учитывает текст тела запроса и визуальные токены изображения. */
data class ContextInputBudget(val maxChars: Int, val maxTokens: Long) {
    init { require(maxChars > 0 && maxTokens > 0) }
    internal fun fits(chars: Int, tokens: Long, visualTokens: Long = 0): Boolean =
        chars <= maxChars && visualTokens <= maxTokens && tokens <= maxTokens - visualTokens
}

internal fun ChatRequest.checkContext(body: JsonObject, visualTokens: Long = 0): Outcome<Unit> {
    beforeSend?.invoke()?.let { if (it is Outcome.Failure) return it }
    val budget = inputBudget
    val reserve = beforeRequest
    if (budget == null && reserve == null) return Outcome.success(Unit)
    val text = CanonicalJson.write(body)
    val estimated = TokenEstimate.of(text)
    if (budget != null && !budget.fits(text.length, estimated, visualTokens))
        return Outcome.failure(DiagCode.CONTEXT_BUDGET_EXCEEDED, "тело запроса с инструментами превышает бюджет контекста; завершите ход и подготовьте меньшую выборку")
    return reserve?.invoke(estimated + visualTokens.coerceIn(0L, Long.MAX_VALUE - estimated)) ?: Outcome.success(Unit)
}

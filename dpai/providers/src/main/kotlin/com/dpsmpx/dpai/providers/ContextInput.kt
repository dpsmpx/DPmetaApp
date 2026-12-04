package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.contexts.TokenEstimate
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject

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

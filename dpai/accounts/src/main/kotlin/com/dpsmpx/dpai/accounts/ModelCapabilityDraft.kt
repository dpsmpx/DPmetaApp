package com.dpsmpx.dpai.accounts

import com.dpsmpx.dpai.core.measure.Measure

/** Ручные сведения не становятся наблюдениями и не добавляют доказательства проверки. */
data class ModelCapabilityDraft(
    val roles: Set<ModelRole>,
    val tools: Set<String>?,
    val contextTokens: Long?,
    val code: Boolean?,
    val reasoning: Boolean?,
    val relativeCost: Long?,
    val remainingCalls: Long?,
    val maximumComplexity: Long?,
    val availability: ModelAvailability?,
) {
    fun applyTo(previous: ModelCapabilities): ModelCapabilities = previous.copy(
        roles = roles,
        tools = edit(previous.tools, tools),
        contextTokens = edit(previous.contextTokens, contextTokens),
        code = edit(previous.code, code),
        reasoning = edit(previous.reasoning, reasoning),
        relativeCost = edit(previous.relativeCost, relativeCost),
        remainingCalls = edit(previous.remainingCalls, remainingCalls),
        maximumComplexity = edit(previous.maximumComplexity, maximumComplexity),
        availability = edit(previous.availability, availability),
    )

    private fun <T> edit(previous: Measure<T>, value: T?): Measure<T> = when {
        previous.orNull() == value -> previous
        value == null -> Measure.unknown("оценка удалена пользователем")
        else -> Measure.estimated(value)
    }

    companion object {
        fun from(caps: ModelCapabilities) = ModelCapabilityDraft(
            caps.roles, caps.tools.orNull(), caps.contextTokens.orNull(), caps.code.orNull(),
            caps.reasoning.orNull(), caps.relativeCost.orNull(), caps.remainingCalls.orNull(),
            caps.maximumComplexity.orNull(), caps.availability.orNull(),
        )
    }
}

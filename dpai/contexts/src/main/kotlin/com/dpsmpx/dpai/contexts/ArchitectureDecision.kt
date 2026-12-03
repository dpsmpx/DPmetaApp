package com.dpsmpx.dpai.contexts

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString

/** Предложение для журнала решений. Подтверждение хранится в связанном запросе владельцу. */
class ArchitectureDecision private constructor(
    val problem: String,
    val options: List<String>,
    val rationale: String,
    val consequences: String,
) {
    fun json() = JsonObject.of("version" to JsonNumber.of(1), "problem" to JsonString(problem),
        "options" to JsonArray(options.map(::JsonString)), "rationale" to JsonString(rationale),
        "consequences" to JsonString(consequences))

    companion object {
        const val MAX_PROBLEM = 160
        const val MAX_OPTION = 40
        const val MAX_DETAIL = 240

        fun create(problem: String, options: List<String>, rationale: String, consequences: String): Outcome<ArchitectureDecision> {
            fun clean(text: String) = Redactor.STRICT.redact(text).trim()
            val draft = ArchitectureDecision(clean(problem), options.map(::clean), clean(rationale), clean(consequences))
            if (draft.problem.length !in 1..MAX_PROBLEM || draft.options.size !in 2..4 ||
                draft.options.any { it.length !in 1..MAX_OPTION || it.any(Char::isISOControl) } ||
                draft.options.distinct().size != draft.options.size ||
                draft.rationale.length !in 1..MAX_DETAIL || draft.consequences.length !in 1..MAX_DETAIL)
                return Outcome.failure(DiagCode.VALUE_INVALID, "заполните проблему, 2–4 различных варианта, аргументы и последствия в пределах длины")
            return Outcome.success(draft)
        }
    }
}

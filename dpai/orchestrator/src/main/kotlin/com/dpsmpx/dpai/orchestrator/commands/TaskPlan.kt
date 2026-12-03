package com.dpsmpx.dpai.orchestrator.commands

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.tasks.Tasks

/** Разбор редактора плана идёт без модели. Каждая строка — самостоятельная проверяемая работа. */
object TaskPlan {
    const val MAX_STEPS = 12
    const val MAX_DRAFT = 12_000

    data class Step(val slug: String, val title: String, val scope: Set<String>, val after: Set<String>)

    fun parse(text: String): Outcome<List<Step>> {
        if (text.length > MAX_DRAFT) return invalid("план длиннее $MAX_DRAFT знаков")
        val steps = mutableListOf<Step>()
        for ((i, line) in text.lineSequence().filter(String::isNotBlank).withIndex()) {
            val parts = line.split('|').map(String::trim)
            if (parts.size != 4) return invalid("строка ${i + 1}: нужны код, название, пути и зависимости")
            fun split(value: String) = value.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
            steps.add(Step(parts[0], parts[1], split(parts[2]), split(parts[3])))
            if (steps.size > MAX_STEPS) return invalid("в плане больше $MAX_STEPS шагов")
        }
        return order(steps)
    }

    /** Проверяет ссылки, циклы и область до постановки. Порядок при равных условиях задаёт автор. */
    fun order(steps: List<Step>): Outcome<List<Step>> {
        if (steps.size !in 2..MAX_STEPS) return invalid("план должен содержать от 2 до $MAX_STEPS шагов")
        if (steps.any { !SLUG.matches(it.slug) || it.title.isBlank() || it.title.length > 200 || it.title.any(Char::isISOControl) }) {
            return invalid("код: 1–24 знака латиницей, название: 1–200 знаков")
        }
        val bySlug = steps.associateBy { it.slug }
        if (bySlug.size != steps.size) return invalid("коды шагов повторяются")
        for (step in steps) {
            if (step.scope.size > 64 || step.scope.any { !Tasks.validScopePath(it) }) return invalid("${step.slug}: укажите действительные пути внутри репозитория")
            step.after.firstOrNull { it !in bySlug }?.let { return invalid("${step.slug}: нет шага $it") }
        }
        val result = mutableListOf<Step>()
        val ordered = mutableSetOf<String>()
        while (result.size < steps.size) {
            val next = steps.firstOrNull { it.slug !in ordered && ordered.containsAll(it.after) }
                ?: return Outcome.failure(DiagCode.DEPENDENCY_CYCLE, "цикл в плане: ${steps.filter { it.slug !in ordered }.joinToString(", ") { it.slug }}")
            result.add(next)
            ordered.add(next.slug)
        }
        return Outcome.success(result)
    }

    private fun invalid(message: String): Outcome<Nothing> = Outcome.failure(DiagCode.VALUE_INVALID, message)

    private val SLUG = Regex("[a-z][a-z0-9_-]{0,23}")
}

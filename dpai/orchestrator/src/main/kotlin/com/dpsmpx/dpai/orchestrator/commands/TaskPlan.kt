package com.dpsmpx.dpai.orchestrator.commands

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.git.OverlapPolicy
import com.dpsmpx.dpai.tasks.Tasks

/** Разбор редактора плана идёт без модели. Каждая строка — самостоятельная проверяемая работа. */
object TaskPlan {
    const val MAX_STEPS = 12
    const val MAX_DRAFT = 12_000

    data class Step(val slug: String, val title: String, val scope: Set<String>, val after: Set<String>)

    fun parse(text: String): Outcome<List<Step>> {
        if (text.length > MAX_DRAFT) return invalid("план длиннее $MAX_DRAFT знаков")
        val steps = mutableListOf<Step>()
        for ((i, line) in text.lineSequence().withIndex()) {
            if (line.isBlank()) continue
            val parts = line.split('|').map(String::trim)
            if (parts.size != 4) return invalid("строка ${i + 1}: нужны код, название, пути и зависимости")
            fun split(value: String) = value.split(',').map(String::trim).filter(String::isNotEmpty).toSet()
            steps.add(Step(parts[0], parts[1], split(parts[2]), split(parts[3])))
            if (steps.size > MAX_STEPS) return invalid("в плане больше $MAX_STEPS шагов")
        }
        return order(steps)
    }

    fun suggestionPrompt(title: String, objective: String, paths: String): String = """
        Предложи рабочий граф задач для заданной цели. Разбивай только там, где есть отдельный
        проверяемый результат или независимая область и выигрыш оправдывает отдельный ход ИИ.
        Не придумывай файлы. Используй только перечисленные пути, если они заданы.
        Сохрани связи через общие интерфейсы, данные и проверки. Включай шаг проверки после реализации.
        Ответь только планом из 2–12 строк. Формат строки: код | название | пути через запятую | коды зависимостей через запятую.
        Код начинается с латинской буквы и содержит до 24 знаков. Для неизвестных путей или отсутствующих
        зависимостей оставь поле пустым. Если работу выгоднее выполнить одним ходом, ответь ONE | причина.

        Название задачи:
        ${title.take(200)}
        Цель:
        ${objective.take(MAX_DRAFT)}
        Известные пути:
        ${paths.take(MAX_DRAFT)}
    """.trimIndent()

    fun suggestion(reply: String, allowedScope: Set<String> = emptySet()): Outcome<String> {
        val text = reply.trim()
        if (text.length > MAX_DRAFT + 32) return invalid("предложение длиннее $MAX_DRAFT знаков")
        val lines = text.lines()
        val draft = if (lines.size > 2 && lines.first().startsWith("```") && lines.last() == "```") {
            lines.drop(1).dropLast(1).joinToString("\n").trim()
        } else text
        if (draft.startsWith("ONE |") && '\n' !in draft) {
            return invalid(draft.substringAfter('|').trim().take(400).ifBlank { "модель предлагает один ход" })
        }
        return when (val parsed = parse(draft)) {
            is Outcome.Failure -> parsed
            is Outcome.Success -> schedule(parsed.value, allowedScope, parallel = false).map { draft }
        }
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

    fun schedule(steps: List<Step>, defaultScope: Set<String>, parallel: Boolean): Outcome<List<Step>> {
        // Предпросмотр, предложение модели и постановка используют одну границу.
        if (defaultScope.size > 500 || defaultScope.any { !Tasks.validScopePath(it) }) {
            return invalid("область плана — до 500 относительных путей внутри репозитория")
        }
        val ordered = when (val checked = order(steps)) {
            is Outcome.Failure -> return checked
            is Outcome.Success -> checked.value
        }
        val result = mutableListOf<Step>()
        for (step in ordered) {
            val paths = step.scope.ifEmpty { defaultScope }.toSet()
            if (defaultScope.isNotEmpty() && !defaultScope.containsAll(paths)) {
                return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "${step.slug}: путь выходит за согласованную область плана")
            }
            val before = if (parallel) result.filter { related(paths, it.scope) } else result.takeLast(1)
            result += step.copy(scope = paths, after = step.after + before.map { it.slug })
        }
        return Outcome.success(result)
    }

    private fun related(first: Set<String>, second: Set<String>): Boolean {
        if (first.isEmpty() || second.isEmpty()) return true
        if ((first + second).any { path -> CRITICAL.any { it.matches(path) } }) return true
        return first.any { left -> second.any { right ->
            val a = left.lowercase()
            val b = right.lowercase()
            a == b || a.startsWith("$b/") || b.startsWith("$a/") || a.substringBeforeLast('/', "") == b.substringBeforeLast('/', "")
        } }
    }

    private fun invalid(message: String): Outcome<Nothing> = Outcome.failure(DiagCode.VALUE_INVALID, message)

    private val SLUG = Regex("[a-z][a-z0-9_-]{0,23}")
    private val CRITICAL = OverlapPolicy.DEFAULT_CRITICAL.map { Regex(it.pattern, it.options + RegexOption.IGNORE_CASE) }
}

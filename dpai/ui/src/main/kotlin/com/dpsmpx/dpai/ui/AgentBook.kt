package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.TokenEstimate
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan

/** План и записи принадлежат человеку. Модель может предложить черновик, но не отмечает выполнение. */
data class AgentBook(
    val goal: String = "",
    val plan: String = "",
    val results: Map<String, String> = emptyMap(),
    val notes: Map<String, String> = emptyMap(),
    val skills: Map<String, AgentSkill> = emptyMap(),
    val checkpoints: Map<String, AgentCheckpoint> = emptyMap(),
    val checks: Map<String, String> = emptyMap(),
) {
    fun steps(): Outcome<List<TaskPlan.Step>> =
        if (plan.isBlank()) Outcome.success(emptyList()) else TaskPlan.parse(plan)

    fun checked(profile: ContextProfile): Outcome<List<TaskPlan.Step>> = steps().then { steps ->
        when {
            !valid(goal, 2000) || (steps.isNotEmpty() && goal.isBlank()) -> invalid("Укажите цель до 2000 знаков")
            steps.any { s -> s.scope.any { !DevelopmentTools.safePath(it) || !profile.canRead(it) } } ->
                Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "Путь шага вне профиля чтения")
            results.any { (id, value) -> !valid(value, 1000) || value.isBlank() ||
                steps.none { it.slug == id && results.keys.containsAll(it.after) } } -> invalid("Проверьте результаты и зависимости шагов")
            checks.any { (id, source) -> steps.none { it.slug == id && AgentChecks.valid(source, it.scope, profile) } } ->
                invalid("Проверьте условия приёмки, область шага и профиль чтения")
            checkpoints.any { (id, point) -> !point.valid() || steps.none { it.slug == id && available(it) } } ->
                invalid("Точка продолжения требует доступного шага, прогресса и следующего действия до 1000 знаков каждое")
            notes.size > 24 || notes.any { (name, body) -> !valid(name, 80) || name.isBlank() || name.any(Char::isISOControl) ||
                !valid(body, 4000) || body.isBlank() } -> invalid("До 24 заметок, название до 80 и текст до 4000 знаков")
            skills.size > 16 || skills.any { (name, skill) -> name != skill.name || !skill.valid() } ->
                invalid("До 16 навыков. Имя из a–z, цифр и дефиса, описание до 1024, инструкции до 8000 знаков")
            else -> Outcome.success(steps)
        }
    }

    fun available(step: TaskPlan.Step) = step.slug !in results && results.keys.containsAll(step.after)

    /** При повторном открытии шага результаты зависимых шагов также устаревают. */
    fun reopen(id: String): AgentBook {
        val retained = results.toMutableMap()
        retained.remove(id)
        for (step in steps().valueOrNull().orEmpty()) {
            if (!retained.keys.containsAll(step.after)) retained.remove(step.slug)
        }
        val updated = copy(results = retained)
        val ready = updated.steps().valueOrNull().orEmpty().filter(updated::available).map { it.slug }
        return updated.copy(checkpoints = checkpoints.filterKeys { it in ready })
    }

    fun complete(id: String, proof: String) =
        copy(results = results + (id to proof.trim()), checkpoints = checkpoints - id)

    fun handoff(profile: ContextProfile, selection: AgentSelection): Outcome<AgentHandoff> {
        val id = selection.step ?: return invalid("Выберите шаг для передачи")
        return packet(profile, selection).then { text ->
            val step = steps().valueOrNull().orEmpty().first { it.slug == id }
            Outcome.success(AgentHandoff(step.title.take(60), text, step.scope.toSet()))
        }
    }

    fun packet(profile: ContextProfile, selection: AgentSelection): Outcome<String> = checked(profile).then { steps ->
        val step = selection.step?.let { id -> steps.find { it.slug == id && available(it) } }
        if (step == null && selection.step != null) return@then invalid("Шаг недоступен или уже завершён")
        if (!notes.keys.containsAll(selection.notes) || !skills.keys.containsAll(selection.skills))
            return@then invalid("Выбранные записи изменились")
        val text = buildString {
            if (selection.includeGoal && goal.isNotBlank()) appendLine("Цель: $goal")
            if (step != null) {
                appendLine("Выполни шаг ${step.slug}: ${step.title}")
                if (step.scope.isNotEmpty()) appendLine("Пути: ${step.scope.joinToString()}")
                for (id in step.after) appendLine("Результат $id: ${results.getValue(id)}")
                checkpoints[step.slug]?.let {
                    appendLine("Уже сделано: ${it.progress}")
                    appendLine("Продолжи отсюда: ${it.next}")
                    appendLine("Сначала проверь текущее состояние. Не повторяй выполненные действия.")
                }
                appendLine("Укажи результат, проверку и оставшиеся ограничения.")
            }
            for ((name, body) in notes) if (name in selection.notes) appendLine("Заметка «$name»:\n$body")
            for ((name, skill) in skills) if (name in selection.skills) appendLine("Применить навык $name:\n${skill.body}")
        }.trim()
        when {
            text.isEmpty() -> invalid("Выберите шаг, цель, заметку или навык")
            text.length > profile.maxChars || TokenEstimate.of(text) > profile.maxTokens ->
                Outcome.failure(DiagCode.CONTEXT_BUDGET_EXCEEDED, "Выбор превышает бюджет контекста проекта")
            else -> Outcome.success(text)
        }
    }

    companion object {
        /** Каждая строка — самостоятельный результат. Не угадываем пути и зависимости. */
        fun decompose(goal: String): Outcome<String> {
            val lines = goal.lines().map(String::trim).filter(String::isNotBlank)
            if (lines.size !in 1..TaskPlan.MAX_STEPS - 1 || lines.any { it.length > 200 || '|' in it })
                return invalid("Укажите 1–11 результатов по одному в строке, до 200 знаков без |")
            if (lines.size == 1) return TaskPlan.suggestion(
                "inspect | Уточнить границы задачи, затронутые файлы и критерии приёмки | |\n" +
                    "implement | ${lines.single()} | | inspect\n" +
                    "verify | Проверить критерии приёмки и регрессии | | inspect,implement")
            val tasks = lines.mapIndexed { i, line -> "s${i + 1} | $line | |" }
            val dependencies = lines.indices.joinToString(",") { "s${it + 1}" }
            return TaskPlan.suggestion((tasks + "verify | Проверить результаты и сообщить об ограничениях | | $dependencies").joinToString("\n"))
        }
    }
}

data class AgentCheckpoint(val progress: String, val next: String) {
    fun valid() = progress.isNotBlank() && next.isNotBlank() && valid(progress, 1000) && valid(next, 1000)
}

/** Только явно выбранные данные. История чата и права остаются у отправителя. */
data class AgentHandoff(val title: String, val text: String, val scope: Set<String>)

data class AgentSelection(
    val includeGoal: Boolean = true,
    val step: String? = null,
    val notes: Set<String> = emptySet(),
    val skills: Set<String> = emptySet(),
)

data class AgentSkill(val name: String, val description: String, val body: String) {
    fun valid() = name.length in 1..64 && name.matches(Regex("[a-z0-9]+(-[a-z0-9]+)*")) &&
        description.isNotBlank() && valid(description, 1024) && description.none(Char::isISOControl) &&
        body.isNotBlank() && valid(body, 8000)

    companion object {
        /** Поддерживаем только два однострочных поля. Никаких внешних ресурсов или выдачи разрешений. */
        fun parse(source: String): Outcome<AgentSkill> {
            val lines = source.removePrefix("\uFEFF").lines()
            if (lines.size < 5 || lines[0] != "---" || lines[3] != "---") return badSkill()
            val fields = lines.subList(1, 3).associate {
                it.substringBefore(':').trim() to it.substringAfter(':', "").trim().removeSurrounding("\"").removeSurrounding("'")
            }
            val skill = AgentSkill(fields["name"] ?: return badSkill(), fields["description"] ?: return badSkill(),
                lines.drop(4).joinToString("\n").trim())
            return if (skill.valid()) Outcome.success(skill) else badSkill()
        }

        private fun badSkill() = invalid("Нужен SKILL.md с полями name и description между --- и текстом инструкций")
    }
}

private fun valid(value: String, limit: Int) = value.length <= limit && '\u0000' !in value &&
    Charsets.UTF_8.newEncoder().canEncode(value)

private fun invalid(message: String) = Outcome.failure(DiagCode.VALUE_INVALID, message)

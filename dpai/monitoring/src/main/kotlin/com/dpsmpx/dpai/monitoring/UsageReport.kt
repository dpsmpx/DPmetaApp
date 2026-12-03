package com.dpsmpx.dpai.monitoring

import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.execution.claude.ToolCount
import com.dpsmpx.dpai.execution.claude.TurnTools
import com.dpsmpx.dpai.sessions.PromptMode
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.sessions.ToolTotals
import com.dpsmpx.dpai.sessions.SessionsState
import com.dpsmpx.dpai.tasks.ReviewVerdict
import com.dpsmpx.dpai.tasks.TasksState
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * Отчёт расхода (D-40; `docs/EFFICIENCY.md`, §9): из состояния сессий и
 * задач, без отдельного хранилища. Наблюдаемое (со слов провайдера) и
 * оценка оркестратора разделены и так и подписаны; ходы без итога —
 * [unknownTurns]: суммы тогда — нижняя граница (D-13).
 *
 * D-41: [tools] — замер инструментов по потоку (байты точные, токены —
 * оценка); [toolCallsByMode] — вызовов инструментов на сессию по режиму
 * prompt: так видно, сколько исследования экономит рабочий набор
 * контрольной точки. [contextTokensAtEnd] — контекст в конце последнего
 * хода сессий (наблюдаемое).
 */
data class UsageReport(
    val sessions: Int,
    val turns: Int,
    val unknownTurns: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheReadTokens: Long,
    val cacheCreationTokens: Long,
    val thinkingTokens: Long,
    val apiCalls: Long,
    val subagents: Long,
    val costUsd: BigDecimal,
    val costEstimated: Boolean,
    val models: Map<String, Long>,
    val compactedSessions: Int,
    val prompts: Int,
    val promptTokens: Long,
    val omittedTokens: Long,
    val reusedTokens: Long,
    val modes: Map<PromptMode, Int>,
    val routes: Map<String, Int>,
    val tasksDone: Int,
    val tasksFailed: Int,
    val retries: Int,
    val continuations: Int,
    val topTasks: List<Pair<TaskId, Long>>,
    val expensive: Set<String>,
    val tools: ToolTotals = ToolTotals.EMPTY,
    val toolCallsByMode: Map<PromptMode, Double> = emptyMap(),
    val contextTokensAtEnd: List<Long> = emptyList(),
    val durationMs: Long = 0,
    /** С какой попытки задачи проходят проверку и ревью — по классу и модели (D-73, п. 4); ключ — «КЛАСС · модель». */
    val passAtK: Map<String, PassAtK> = emptyMap(),
    val cycles: Map<TaskId, TaskCycleUsage> = emptyMap(),
    val unpricedTurns: Long = 0,
    val pricedTurns: Long = 0,
    val observedUsd: BigDecimal? = null,
) {
    /** Вход модели целиком: без кеша, чтение и запись кеша. */
    val totalInput: Long get() = inputTokens + cacheReadTokens + cacheCreationTokens

    /** Доля входа, прочитанная из кеша prompt (наблюдаемое); входа нет — `null`. */
    val cacheReadShare: Double? get() = ratio(cacheReadTokens, totalInput)

    /** Токены (вход и выход) на выполненную задачу — грубая мера «работа на расход»; задач нет — `null`. */
    val tokensPerDoneTask: Long? get() = if (tasksDone == 0) null else (totalInput + outputTokens) / tasksDone

    /** Доля токенов на дорогих моделях (имя содержит одно из [expensive]). */
    val expensiveShare: Double? get() = ratio(models.filterKeys { m -> expensive.any { it in m } }.values.sum(), models.values.sum())

    /**
     * Доля контекста задачи, которую слой не послал (оценка): повтор при
     * `--resume` и не вошедшее по бюджету против всего, что было бы послано.
     */
    val contextSavedShare: Double? get() = ratio(reusedTokens + omittedTokens, promptTokens + reusedTokens + omittedTokens)

    /** Вывод инструментов в контексте ходов, оценка в токенах (байты точные). */
    val toolTokens: Long get() = TurnTools.tokens(tools.total.resultBytes)

    /** Доля вывода инструментов, полученная повторными вызовами без изменений между ними (нижняя граница). */
    val duplicateShare: Double? get() = ratio(tools.total.duplicateBytes, tools.total.resultBytes)

    /**
     * Сколько входа модели — вывод инструментов: оценка против
     * наблюдаемого. Каждый вызов API перечитывает историю, поэтому это
     * доля впервые пришедшего, а не всего прочитанного.
     */
    val toolShareOfInput: Double? get() = ratio(toolTokens, totalInput)

    /** Средний контекст в конце хода (наблюдаемое). */
    val avgContextTokens: Long? get() = if (contextTokensAtEnd.isEmpty()) null else contextTokensAtEnd.sum() / contextTokensAtEnd.size

    /** Доля выполненных среди завершённых задач. */
    val successShare: Double? get() = ratio(tasksDone.toLong(), (tasksDone + tasksFailed).toLong())

    /** Средняя длительность хода, мс (наблюдаемое). */
    val avgTurnMs: Long? get() = if (turns == 0) null else durationMs / turns

    /** Средний prompt хода (оценка). */
    val avgPromptTokens: Long? get() = if (prompts == 0) null else promptTokens / prompts

    fun render(): String = buildString {
        fun pct(v: Double?) = v?.let { String.format(Locale.ROOT, "%.1f %%", it * 100) } ?: "—"
        appendLine("## Расход модели (наблюдаемое, со слов провайдера)")
        appendLine()
        appendLine("| Мера | Значение |")
        appendLine("|---|---|")
        appendLine("| сессий / ходов | $sessions / $turns" + (if (unknownTurns > 0) " (+$unknownTurns без итога: суммы — нижняя граница)" else "") + " |")
        appendLine("| вызовов API | $apiCalls |")
        appendLine("| вход без кеша / чтение кеша / запись кеша | $inputTokens / $cacheReadTokens / $cacheCreationTokens |")
        appendLine("| доля входа из кеша | ${pct(cacheReadShare)} |")
        appendLine("| выход (из них размышления) | $outputTokens ($thinkingTokens) |")
        appendLine("| субагентов | $subagents |")
        appendLine("| сжатий истории | $compactedSessions |")
        val cost = formatCost(costUsd.takeIf { pricedTurns > 0 || it.signum() > 0 }, observedUsd, costEstimated, unpricedTurns > 0)
        appendLine("| стоимость, USD | $cost |")
        appendLine("| доля дорогих моделей (${expensive.sorted().joinToString()}) | ${pct(expensiveShare)} |")
        appendLine("| токенов на выполненную задачу | ${tokensPerDoneTask ?: "—"} |")
        appendLine()
        appendLine("## Контекст (оценка оркестратора)")
        appendLine()
        appendLine("| Мера | Значение |")
        appendLine("|---|---|")
        appendLine("| prompt хода, средний | ${avgPromptTokens ?: "—"} |")
        appendLine("| не послано повторно / не вошло по бюджету | $reusedTokens / $omittedTokens |")
        appendLine("| доля контекста, не посланная слоем | ${pct(contextSavedShare)} |")
        appendLine("| режимы | ${modes.entries.sortedBy { it.key }.joinToString { "${it.key} ${it.value}" }.ifEmpty { "—" }} |")
        appendLine("| маршруты | ${routes.entries.sortedBy { it.key }.joinToString { "${it.key} ${it.value}" }.ifEmpty { "—" }} |")
        appendLine()
        appendLine("## Работа")
        appendLine()
        appendLine("| Мера | Значение |")
        appendLine("|---|---|")
        appendLine("| выполнено / провалено | $tasksDone / $tasksFailed |")
        appendLine("| повторов / продолжений | $retries / $continuations |")
        appendLine("| выполненных среди завершённых | ${pct(successShare)} |")
        appendLine("| средний ход, с | ${avgTurnMs?.let { String.format(Locale.ROOT, "%.1f", it / 1000.0) } ?: "—"} |")
        appendLine("| средний контекст в конце хода | ${avgContextTokens ?: "—"} |")
        appendLine("| модели, токенов | ${models.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${it.value}" }.ifEmpty { "—" }} |")
        append("| больше всех расходуют | ${topTasks.joinToString { "${it.first.value} ${it.second}" }.ifEmpty { "—" }} |")
        if (cycles.isNotEmpty()) {
            appendLine()
            appendLine()
            appendLine("## Расход по задачам")
            appendLine()
            appendLine("| Задача | Этап | Обращения | Токены | Время, мс | Модели | Приёмка | Повторы | Находки | Стоимость задачи, USD |")
            append("|---|---|---|---|---|---|---|---|---|---|")
            for ((task, cycle) in cycles) for ((index, phase) in cycle.phases.withIndex()) {
                val tokens = phase.tokens.known?.let { (if (phase.tokens.incomplete) "≥ " else "") + it } ?: "—"
                val total = if (index == 0) formatCost(cycle.costUsd, cycle.observedUsd, cycle.costEstimated, cycle.costPartial) else ""
                val names = phase.models.joinToString { name -> name.filterNot { it.isISOControl() }.replace("|", "｜") }.ifEmpty { "—" }
                append("\n| ${task.value} | ${phase.phase} | ${phase.calls} | $tokens | ${phase.durationMs} | $names |")
                append(" ${cycle.acceptance} | ${cycle.retries} | ${cycle.reviewFindings} | $total |")
            }
        }
        if (tools.turns > 0) {
            val t = tools.total
            appendLine()
            appendLine()
            appendLine("## Инструменты в ходе (замер оркестратора по потоку)")
            appendLine()
            appendLine("| Мера | Значение |")
            appendLine("|---|---|")
            appendLine("| ходов с замером / вызовов / с ошибкой | ${tools.turns} / ${t.calls} / ${t.errors} |")
            appendLine("| вывод в контекст, байт (≈токенов, оценка) | ${t.resultBytes} (≈$toolTokens) |")
            appendLine("| доля входа модели — вывод инструментов (оценка) | ${pct(toolShareOfInput)} |")
            appendLine("| повторов без изменений между вызовами (нижняя граница) / их вывод, байт | ${t.duplicates} / ${t.duplicateBytes} (${pct(duplicateShare)}) |")
            appendLine("| файлов прочитано / изменено (по ходам) | ${tools.filesRead} / ${tools.filesEdited} |")
            appendLine("| наибольший результат, байт | ${tools.largestResultBytes} |")
            appendLine("| субагенты: вызовов / вывод, байт | ${tools.subagentCalls} / ${tools.subagentResultBytes} |")
            appendLine("| больше всего вывода | ${topTools().joinToString { "${it.key} ${it.value.calls}× ${it.value.resultBytes} Б" }} |")
            append("| вызовов на сессию по режиму prompt | ${toolCallsByMode.entries.sortedBy { it.key }.joinToString { "${it.key} ${String.format(Locale.ROOT, "%.1f", it.value)}" }.ifEmpty { "—" }} |")
            if (tools.unmatchedResults > 0) append("\n\nРезультатов без известного вызова: ${tools.unmatchedResults} — суммы инструментов — нижняя граница.")
        }
        if (passAtK.isNotEmpty()) {
            appendLine()
            appendLine()
            appendLine("## С какой попытки (pass@k, D-73)")
            appendLine()
            appendLine("Задачи с итогом: выполненные по проверке и ревью и проваленные; принятые без проверки или без ревью не считаются.")
            appendLine()
            appendLine("| класс · модель | задач | pass@1 | pass@3 |")
            append("|---|---|---|---|")
            for ((k, v) in passAtK.entries.sortedBy { it.key }) append("\n| $k | ${v.tasks} | ${pct(v.share1)} | ${pct(v.share3)} |")
        }
    }

    /** Инструменты с наибольшим выводом в контекст. */
    fun topTools(n: Int = 5): List<Map.Entry<String, ToolCount>> =
        tools.byTool.entries.sortedWith(compareByDescending<Map.Entry<String, ToolCount>> { it.value.resultBytes }.thenBy { it.key }).take(n)

    companion object {
        private fun ratio(a: Long, b: Long): Double? = if (b <= 0) null else a.toDouble() / b

        fun formatCost(total: BigDecimal?, observed: BigDecimal?, estimated: Boolean, partial: Boolean, prefix: String = ""): String {
            if (total == null) return "неизвестна"
            fun display(amount: BigDecimal) = prefix + amount.setScale(4, RoundingMode.HALF_UP).toPlainString()
            val parts = buildList {
                if (observed != null) add(display(observed) + " (по данным провайдера)")
                val rest = total - (observed ?: BigDecimal.ZERO)
                if (observed == null || rest.signum() > 0) add(display(rest) + if (estimated) " (оценка)" else "")
            }
            return (if (partial) "≥ " else "") + parts.joinToString(" + ")
        }

        /** Отчёт по состоянию; [top] — сколько задач с наибольшим расходом назвать. */
        fun build(sessions: SessionsState, tasks: TasksState, expensive: Set<String> = setOf("opus"), top: Int = 5): UsageReport {
            val all = sessions.sessions.values
            val u = all.map { it.usage }
            val groups = all.groupBy { it.task }
            val byTask = groups.mapValues { (_, ss) -> ss.sumOf { it.usage.chatTokens.known ?: 0L } }
            val mostUsed = byTask.entries.sortedWith(compareByDescending<Map.Entry<TaskId, Long>> { it.value }.thenBy { it.key.value })
            return UsageReport(
                sessions = all.size,
                turns = u.sumOf { it.turns },
                unknownTurns = all.sumOf { s ->
                    val awaiting = if (s.apiModel == null) 0 else (s.turn - s.usage.turns - s.usage.unknownTurns).coerceAtLeast(0)
                    s.usage.unknownTurns + awaiting
                },
                inputTokens = u.sumOf { it.inputTokens },
                outputTokens = u.sumOf { it.outputTokens },
                cacheReadTokens = u.sumOf { it.cacheReadTokens },
                cacheCreationTokens = u.sumOf { it.cacheCreationTokens },
                thinkingTokens = u.sumOf { it.thinkingTokens },
                apiCalls = all.sumOf { s -> if (s.apiModel == null) s.usage.apiCalls else maxOf(s.turn.toLong(), s.usage.apiCalls) },
                subagents = u.sumOf { it.subagents },
                costUsd = u.fold(BigDecimal.ZERO) { acc, x -> acc + x.costUsd },
                costEstimated = u.any { it.costEstimated },
                models = u.flatMap { it.models.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() },
                compactedSessions = u.count { it.compacted },
                prompts = u.sumOf { it.prompts },
                promptTokens = u.sumOf { it.promptTokens },
                omittedTokens = u.sumOf { it.omittedTokens },
                reusedTokens = u.sumOf { it.reusedTokens },
                modes = u.mapNotNull { it.lastPrompt?.mode }.groupingBy { it }.eachCount(),
                routes = u.mapNotNull { it.lastPrompt?.route }.groupingBy { it.substringBefore(':') }.eachCount(),
                tasksDone = tasks.tasks.values.count { it.state == TaskState.DONE },
                tasksFailed = tasks.tasks.values.count { it.state == TaskState.FAILED },
                retries = tasks.tasks.values.sumOf { it.retries },
                continuations = tasks.tasks.values.sumOf { it.continuations },
                topTasks = mostUsed.filter { it.value > 0 }.take(top).map { it.key to it.value },
                expensive = expensive,
                tools = all.fold(ToolTotals.EMPTY) { acc, r -> acc.merge(r.usage.tools) },
                toolCallsByMode = all.filter { it.usage.tools.turns > 0 && it.usage.lastPrompt != null }
                    .groupBy { it.usage.lastPrompt!!.mode }
                    .mapValues { (_, ss) -> ss.sumOf { it.usage.tools.total.calls }.toDouble() / ss.size },
                contextTokensAtEnd = u.mapNotNull { it.lastContextTokens },
                durationMs = u.sumOf { it.durationMs },
                passAtK = passAtK(all, tasks),
                cycles = mostUsed.take(top).mapNotNull { (id, _) -> tasks.tasks[id]?.let { id to TaskCycleUsage.build(it, groups.getValue(id)) } }
                    .filter { (_, cycle) -> cycle.phases.isNotEmpty() }.toMap(),
                unpricedTurns = all.sumOf { (maxOf(it.turn, it.usage.turns + it.usage.unknownTurns) - it.usage.costTurns).coerceAtLeast(0).toLong() },
                pricedTurns = u.sumOf { it.costTurns.toLong() },
                observedUsd = u.mapNotNull { it.costObservedUsd }.reduceOrNull(BigDecimal::add),
            )
        }

        /**
         * pass@k (D-73, п. 4): задача с итогом — `DONE` по проверке (не
         * исключение) без ревью, принятого без итога, — прошла с попытки
         * `retries + 1`; `FAILED` — не прошла. Остальные итога не имеют и не
         * считаются, а не идут нулём (D-13). Попытка — повтор после отказа
         * любого рода (проверка, ревью, сбой хода); повтор человеком счёт
         * сбрасывает. Модель — последней рабочей сессии задачи (`по
         * умолчанию` — модель аккаунта).
         */
        fun passAtK(sessions: Collection<SessionRecord>, tasks: TasksState): Map<String, PassAtK> {
            val lastWork = sessions.filter { it.review == null }.groupBy { it.task }
                .mapValues { (_, ss) -> ss.maxWith(compareBy({ it.createdAt.epochMillis }, { it.id.value })) }
            return tasks.tasks.values.mapNotNull { t ->
                val passed = when {
                    t.state == TaskState.FAILED -> false
                    t.state == TaskState.DONE && t.verification?.verdict == "PASSED" && t.reviews.values.none { it.verdict == ReviewVerdict.WAIVED } -> true
                    else -> return@mapNotNull null
                }
                val session = lastWork[t.id]
                val model = session?.apiModel?.model ?: session?.usage?.lastPrompt?.model ?: "по умолчанию"
                "${t.policy.taskClass} · $model" to (if (passed) t.retries + 1 else null)
            }.groupBy({ it.first }, { it.second }).mapValues { (_, attempts) ->
                PassAtK(attempts.size, attempts.count { it != null && it <= 1 }, attempts.count { it != null && it <= 3 })
            }
        }
    }
}

/** pass@k группы задач (D-73, п. 4): [tasks] — с итогом; [pass1], [pass3] — прошли с первой и не позже третьей попытки. */
data class PassAtK(val tasks: Int, val pass1: Int, val pass3: Int) {
    init {
        require(tasks >= 0 && pass1 in 0..pass3 && pass3 <= tasks) { "pass@1 ≤ pass@3 ≤ задач" }
    }

    val share1: Double? get() = if (tasks == 0) null else pass1.toDouble() / tasks
    val share3: Double? get() = if (tasks == 0) null else pass3.toDouble() / tasks
}

/** Сумма замеров двух наборов сессий (`turns` складываются). */
private fun ToolTotals.merge(o: ToolTotals): ToolTotals = ToolTotals(
    turns = turns + o.turns,
    byTool = o.byTool.entries.fold(byTool) { acc, (k, v) -> acc + (k to (acc[k] ?: ToolCount.ZERO) + v) },
    subagentCalls = subagentCalls + o.subagentCalls,
    subagentResultBytes = subagentResultBytes + o.subagentResultBytes,
    filesRead = filesRead + o.filesRead,
    filesEdited = filesEdited + o.filesEdited,
    largestResultBytes = maxOf(largestResultBytes, o.largestResultBytes),
    unmatchedResults = unmatchedResults + o.unmatchedResults,
)

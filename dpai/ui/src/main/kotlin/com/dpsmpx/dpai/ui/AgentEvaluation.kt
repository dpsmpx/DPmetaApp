package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.measure.ChatDecisions
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.claude.TurnStatus
import com.dpsmpx.dpai.files.TextFile

/** Локальные условия приёмки. Не интерпретируем команды, регулярные выражения и пути из ответа. */
object AgentChecks {
    const val MAX_BYTES = 256L * 1024
    const val MAX_CHARS = 2048

    private fun rules(source: String) = source.lineSequence().filter(String::isNotBlank).map {
        it.substringBefore('|').trim() to it.substringAfter('|', "").trim()
    }.toList()

    fun valid(source: String, scope: Set<String>, profile: ContextProfile): Boolean {
        if (source.length > MAX_CHARS || '\u0000' in source || !Charsets.UTF_8.newEncoder().canEncode(source)) return false
        val checks = rules(source)
        return checks.size in 1..8 && checks.all { (path, expected) ->
            expected.isNotEmpty() && DevelopmentTools.safePath(path) && profile.canRead(path) &&
                (scope.isEmpty() || scope.any { path == it || path.startsWith("$it/") })
        }
    }

    fun verify(source: String, scope: Set<String>, profile: ContextProfile,
               read: (String, Long) -> Outcome<ByteArray>): Outcome<Unit> {
        if (!valid(source, scope, profile))
            return Outcome.failure(DiagCode.VALUE_INVALID, "Проверьте условия шага, пути и профиль чтения")
        for ((path, checks) in rules(source).groupBy { it.first }) {
            val bytes = read(path, MAX_BYTES)
            if (bytes is Outcome.Failure) return bytes
            val decoded = TextFile.decode(requireNotNull(bytes.valueOrNull()), MAX_BYTES)
            if (decoded is Outcome.Failure) return decoded
            val text = requireNotNull(decoded.valueOrNull())
            for ((_, expected) in checks) if (expected !in text)
                return Outcome.failure(DiagCode.STATE_CONFLICT, "В файле $path не найден фрагмент «${expected.take(80)}»")
        }
        return Outcome.success(Unit)
    }
}

/** Один наблюдаемый ход. Не суммируем всю историю и не подменяем затраты оценкой. */
data class AgentTrial(
    val prompt: String, val executor: String, val answer: String, val work: ChatWork?,
    val finished: Boolean?, val position: Int,
    val identity: TrialExecutor = TrialExecutor("cli", executor, executor),
    val poll: TrialPoll? = null,
    val decisions: ChatDecisions? = null,
) {
    fun evaluate(required: List<String>, requireCommand: Boolean): AgentScore {
        val tools = work?.tools
        val calls = tools?.calls.orEmpty()
        val failed = calls.any { it.state == ChatToolState.FAILED || it.state == ChatToolState.STOPPED ||
            (it.exitCode != null && it.exitCode != 0L) }
        val clean = when {
            failed -> false
            tools == null || tools.partial || tools.omitted != 0L || calls.any { it.state == ChatToolState.UNKNOWN } -> null
            else -> true
        }
        val command = if (requireCommand) calls.any {
            it.command && it.state == ChatToolState.FINISHED && it.exitCode == 0L
        } else null
        return AgentScore(finished, answer.isNotBlank(), clean, command, required.associateWith { it in answer })
    }

    fun compareToBaseline(base: AgentTrial): AgentDelta? {
        if (prompt.isBlank() || prompt != base.prompt) return null
        fun difference(value: Long?, reference: Long?) = if (value == null || reference == null) null else value - reference
        fun tokens(trial: AgentTrial) = trial.work?.tokens?.takeUnless { it.incomplete }?.known
        return AgentDelta(difference(work?.durationMs, base.work?.durationMs), difference(tokens(this), tokens(base)))
    }
}

data class AgentDelta(val durationMs: Long?, val tokens: Long?)

data class AgentScore(val completed: Boolean?, val nonempty: Boolean, val toolsClean: Boolean?,
                      val command: Boolean?, val fragments: Map<String, Boolean>) {
    private val checks = listOf(completed, nonempty, toolsClean) + listOfNotNull(command) + fragments.values
    val passed = checks.count { it == true }
    val total = checks.size
    val unknown = checks.count { it == null }
}

/** Метрики терминального хода приходят отдельным событием после фрагментов ответа. */
fun cliTrials(lines: List<ChatLine>, executor: String): List<AgentTrial> = buildList {
    var prompt: String? = null
    var poll: TrialPoll? = null
    val answer = StringBuilder()
    for ((index, line) in lines.withIndex()) {
        if (!line.here || line.mine) {
            prompt = line.text.takeIf { line.mine && line.here && it.isNotBlank() && it.length < 16 * 1024 }
            answer.clear()
            poll = null
            continue
        }
        val question = prompt ?: continue
        if (line.thinking) continue
        if (!line.event) {
            answer.append(line.text)
            line.poll?.let { poll = if (it.answer == null) TrialPoll.OPEN else TrialPoll.ANSWERED }
        }
        if (line.event && line.work != null) {
            // Если финальный блок не уместился в одном фрагменте, TaskChat.addPoll
            // добавляет отдельную карточку сразу после измерений этой же сессии.
            val extra = lines.getOrNull(index + 1)?.takeIf { it.here && !it.mine && !it.event && !it.thinking }?.poll
            val observed = poll ?: extra?.let { if (it.answer == null) TrialPoll.OPEN else TrialPoll.ANSWERED }
            val finished = if (observed != null) false else line.turnStatus?.let { it == TurnStatus.COMPLETED }
            add(AgentTrial(question, executor, answer.toString(), line.work, finished, index + 1,
                poll = observed ?: line.turnStatus?.let { TrialPoll.NONE }))
            prompt = null
            answer.clear()
        }
    }
}

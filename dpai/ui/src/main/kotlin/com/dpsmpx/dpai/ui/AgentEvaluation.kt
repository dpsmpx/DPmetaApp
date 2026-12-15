package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.measure.ChatDecisions
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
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
        val command = if (requireCommand) commandEvidence(tools) else null
        return AgentScore(finished, answer.isNotBlank(), clean, command, required.associateWith { it in answer })
    }

    fun compareToBaseline(base: AgentTrial): AgentDelta? {
        if (prompt.isBlank() || prompt != base.prompt) return null
        fun difference(value: Long?, reference: Long?) = if (value == null || reference == null) null else value - reference
        fun tokens(trial: AgentTrial) = trial.work?.tokens?.takeUnless { it.incomplete }?.known
        return AgentDelta(difference(work?.durationMs, base.work?.durationMs), difference(tokens(this), tokens(base)))
    }
}

enum class CommandEvidence(val passed: Boolean?) {
    SUCCESS(true), FAILED(false), ABSENT(false), UNKNOWN(null),
}

/** Достаточно одной успешной команды. Ошибки других вызовов учитывает отдельное условие. */
private fun commandEvidence(tools: ChatTools?): CommandEvidence {
    if (tools == null) return CommandEvidence.UNKNOWN
    var recorded = 0L
    var uncertain = tools.partial
    for (call in tools.calls) {
        if (!call.command) continue
        recorded++
        when (call.state) {
            ChatToolState.FINISHED -> when (call.exitCode) {
                0L -> return CommandEvidence.SUCCESS
                null -> uncertain = true
                else -> Unit
            }
            ChatToolState.UNKNOWN -> if (call.exitCode == null || call.exitCode == 0L) uncertain = true
            ChatToolState.FAILED, ChatToolState.STOPPED -> Unit
        }
    }
    return when {
        uncertain || recorded != tools.commands -> CommandEvidence.UNKNOWN
        recorded == 0L -> CommandEvidence.ABSENT
        else -> CommandEvidence.FAILED
    }
}

data class AgentDelta(val durationMs: Long?, val tokens: Long?)

data class AgentScore(val completed: Boolean?, val nonempty: Boolean, val toolsClean: Boolean?,
                      val commandEvidence: CommandEvidence?, val fragments: Map<String, Boolean>) {
    val command = commandEvidence?.passed
    // Неизвестный результат входит в число выбранных условий. Отключённое условие не входит.
    private val checks = buildList {
        add(completed)
        add(nonempty)
        add(toolsClean)
        if (commandEvidence != null) add(command)
        addAll(fragments.values)
    }
    val passed = checks.count { it == true }
    val total = checks.size
    val unknown = checks.count { it == null }
}

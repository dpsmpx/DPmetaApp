package com.dpsmpx.dpai.ui

/** Полный ключ профиля остаётся локальным. Метка чата не определяет исполнителя. */
data class TrialExecutor(val source: String, val model: String, val label: String)

enum class TrialPoll { NONE, OPEN, ANSWERED }

data class TrialMedian(val value: Long?, val samples: Int)

data class AgentSeries(
    val executor: TrialExecutor,
    val attempts: Int,
    val completed: Int,
    val completionUnknown: Int,
    val accepted: Int,
    val inconclusive: Int,
    val commands: Map<CommandEvidence, Int>,
    val polls: Int,
    val answered: Int,
    val pollSamples: Int,
    val decisionSamples: Int,
    val approved: Long,
    val declined: Long,
    val unanswered: Long,
    val durationMs: TrialMedian,
    val tokens: TrialMedian,
    val acceptedDurationMs: TrialMedian,
    val acceptedTokens: TrialMedian,
)

/** Одна и та же задача, все попытки, включая прерванные. Пропуски не заменяются нулями. */
fun agentSeries(trials: List<AgentTrial>, required: List<String>, requireCommand: Boolean): List<AgentSeries> {
    val prompt = trials.firstOrNull()?.prompt ?: return emptyList()
    require(prompt.isNotBlank() && trials.all { it.prompt == prompt })
    return trials.groupBy { it.identity }.map { (executor, group) ->
        var inconclusive = 0
        val commands = mutableMapOf<CommandEvidence, Int>()
        val accepted = mutableListOf<AgentTrial>()
        for (trial in group) {
            val score = trial.evaluate(required, requireCommand)
            score.commandEvidence?.let { commands[it] = commands.getOrDefault(it, 0) + 1 }
            if (score.passed == score.total) accepted += trial
            else if (score.passed + score.unknown == score.total) inconclusive++
        }
        // Короткое прерывание не должно снижать медиану времени принятых ответов.
        val duration = group.durationMedian()
        val tokens = group.tokenMedian()
        val allAccepted = accepted.size == group.size
        val polls = group.mapNotNull { it.poll }
        val decisions = group.mapNotNull { it.decisions }
        AgentSeries(
            executor, group.size, group.count { it.finished == true }, group.count { it.finished == null },
            accepted = accepted.size,
            inconclusive = inconclusive,
            commands = commands,
            polls = polls.count { it != TrialPoll.NONE }, answered = polls.count { it == TrialPoll.ANSWERED },
            pollSamples = polls.size,
            decisionSamples = decisions.size,
            approved = decisions.sumOf { it.approved.toLong() },
            declined = decisions.sumOf { it.declined.toLong() },
            unanswered = decisions.sumOf { it.unanswered.toLong() },
            durationMs = duration,
            tokens = tokens,
            acceptedDurationMs = if (allAccepted) duration else accepted.durationMedian(),
            acceptedTokens = if (allAccepted) tokens else accepted.tokenMedian(),
        )
    }
}

private fun List<AgentTrial>.durationMedian() = median(mapNotNull { it.work?.durationMs })

private fun List<AgentTrial>.tokenMedian() =
    median(mapNotNull { it.work?.tokens?.takeUnless { usage -> usage.incomplete }?.known })

private fun median(values: List<Long>): TrialMedian {
    if (values.isEmpty()) return TrialMedian(null, 0)
    val sorted = values.sorted()
    val low = sorted[(sorted.size - 1) / 2]
    val high = sorted[sorted.size / 2]
    return TrialMedian(low + (high - low) / 2, values.size)
}

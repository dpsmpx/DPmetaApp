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
    val polls: Int,
    val answered: Int,
    val pollSamples: Int,
    val decisionSamples: Int,
    val approved: Long,
    val declined: Long,
    val unanswered: Long,
    val durationMs: TrialMedian,
    val tokens: TrialMedian,
)

/** Одна и та же задача, все попытки, включая прерванные. Пропуски не заменяются нулями. */
fun agentSeries(trials: List<AgentTrial>, required: List<String>, requireCommand: Boolean): List<AgentSeries> {
    val prompt = trials.firstOrNull()?.prompt ?: return emptyList()
    require(prompt.isNotBlank() && trials.all { it.prompt == prompt })
    return trials.groupBy { it.identity }.map { (executor, group) ->
        val scores = group.map { it.evaluate(required, requireCommand) }
        val polls = group.mapNotNull { it.poll }
        val decisions = group.mapNotNull { it.decisions }
        AgentSeries(
            executor, group.size, group.count { it.finished == true }, group.count { it.finished == null },
            accepted = scores.count { it.passed == it.total },
            inconclusive = scores.count { it.unknown > 0 && it.passed + it.unknown == it.total },
            polls = polls.count { it != TrialPoll.NONE }, answered = polls.count { it == TrialPoll.ANSWERED },
            pollSamples = polls.size,
            decisionSamples = decisions.size,
            approved = decisions.sumOf { it.approved.toLong() },
            declined = decisions.sumOf { it.declined.toLong() },
            unanswered = decisions.sumOf { it.unanswered.toLong() },
            durationMs = median(group.mapNotNull { it.work?.durationMs }),
            tokens = median(group.mapNotNull { it.work?.tokens?.takeUnless { usage -> usage.incomplete }?.known }),
        )
    }
}

private fun median(values: List<Long>): TrialMedian {
    if (values.isEmpty()) return TrialMedian(null, 0)
    val sorted = values.sorted()
    val low = sorted[(sorted.size - 1) / 2]
    val high = sorted[sorted.size / 2]
    return TrialMedian(low + (high - low) / 2, values.size)
}

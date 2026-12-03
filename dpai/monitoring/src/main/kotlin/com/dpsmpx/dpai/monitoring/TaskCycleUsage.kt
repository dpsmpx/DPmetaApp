package com.dpsmpx.dpai.monitoring

import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.tasks.AcceptanceVerdict
import com.dpsmpx.dpai.tasks.ReviewRole
import com.dpsmpx.dpai.tasks.TaskRecord
import com.dpsmpx.dpai.tasks.acceptance
import java.math.BigDecimal

enum class UsagePhase { PLANNING, WORK, PRIMARY_AUDIT, EXPERT_AUDIT }

data class CyclePhaseUsage(
    val phase: UsagePhase,
    val calls: Long,
    val tokens: ChatTokens,
    val durationMs: Long,
    val models: Set<String>,
)

data class TaskCycleUsage(
    val phases: List<CyclePhaseUsage>,
    val costUsd: BigDecimal?,
    val costPartial: Boolean,
    val costEstimated: Boolean,
    val observedUsd: BigDecimal?,
    val acceptance: AcceptanceVerdict,
    val retries: Int,
    val reviewFindings: Int,
) {
    val calls: Long get() = phases.sumOf { it.calls }

    companion object {
        fun build(task: TaskRecord, records: List<SessionRecord>): TaskCycleUsage {
            val performed = records.filter { it.turn > 0 || !it.usage.chatTokens.empty }
            val phases = performed.groupBy {
                when (it.review) {
                    ReviewRole.CODE.name -> UsagePhase.PRIMARY_AUDIT
                    ReviewRole.SECURITY.name -> UsagePhase.EXPERT_AUDIT
                    else -> if (task.policy.routeApi && task.policy.apiRole in ANALYSIS_ROLES) UsagePhase.PLANNING else UsagePhase.WORK
                }
            }.map { (phase, sessions) ->
                val tokens = sessions.fold(ChatTokens()) { result, s ->
                    val actual = s.usage.chatTokens
                    result + actual.copy(incomplete = actual.incomplete || s.turn > s.usage.turns + s.usage.unknownTurns)
                }
                CyclePhaseUsage(phase, sessions.sumOf { maxOf(it.turn, it.usage.turns + it.usage.unknownTurns).toLong() }, tokens,
                    sessions.sumOf { it.usage.durationMs }, sessions.flatMap {
                        if (it.usage.models.isEmpty()) listOfNotNull(it.apiModel?.model ?: it.usage.lastPrompt?.model) else it.usage.models.keys
                    }.toSortedSet())
            }.sortedBy { it.phase }
            val cost = performed.map { it.usage }.filter { it.costTurns > 0 || it.costUsd.signum() != 0 }
            return TaskCycleUsage(phases,
                cost.takeIf { it.isNotEmpty() }?.fold(BigDecimal.ZERO) { acc, s -> acc + s.costUsd },
                performed.any { it.usage.costTurns < maxOf(it.turn, it.usage.turns + it.usage.unknownTurns) },
                cost.any { it.costEstimated }, cost.mapNotNull { it.costObservedUsd }.reduceOrNull(BigDecimal::add),
                task.acceptance().verdict, task.retries,
                task.reviews.values.sumOf { it.findings.size + it.omitted })
        }

        private val ANALYSIS_ROLES = setOf(com.dpsmpx.dpai.accounts.ModelRole.ARCHITECT,
            com.dpsmpx.dpai.accounts.ModelRole.COORDINATOR, com.dpsmpx.dpai.accounts.ModelRole.RESEARCHER)
    }
}

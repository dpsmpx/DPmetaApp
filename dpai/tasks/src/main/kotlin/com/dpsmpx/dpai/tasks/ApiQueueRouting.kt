package com.dpsmpx.dpai.tasks

import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.ids.TaskId

/** Диагностический план существующей очереди, не команда запуска. */
data class ApiQueueRoute(
    val task: TaskId,
    val assessment: DifficultyAssessment,
    val selection: ModelRouteSelection,
)

object ApiQueueRouting {
    /**
     * Порядок ровно как у Tasks.ready, без второго планировщика и без мутации.
     * Факты получает вызывающий код; отсутствующие остаются неизвестными.
     * Подтверждение предпросмотра не принимается здесь как разрешение.
     */
    fun plan(
        tasks: Tasks,
        state: TasksState,
        now: Timestamp,
        profiles: List<ApiProfile>,
        policy: AiModePolicy,
        fresh: (TaskRecord) -> TaskFacts = { TaskFacts() },
        eligible: (TaskRecord) -> Boolean = { true },
        limit: Int = 64,
        economy: EconomyMode = EconomyMode.BALANCED,
        history: (TaskRecord) -> Map<AiModelRef, RouteHistory> = { emptyMap() },
    ): List<ApiQueueRoute> {
        require(limit in 1..64)
        return tasks.ready(state, now).asSequence()
            .filter { !it.archived && it.excludedSlot == null && it.dependencies.all { id -> state.tasks[id]?.state == com.dpsmpx.dpai.core.state.TaskState.DONE } && eligible(it) }
            .take(limit)
            .map { task ->
                val assessment = task.policy.routingAssessment(fresh(task))
                // Явную модель нельзя молча заменить. CLI target capabilities
                // не означают API tools: требования конкретного runtime добавит исполнитель.
                val allowed = task.policy.model?.let { model ->
                    policy.allowed.filter { it.api && it.model == model }.toSet()
                }
                val request = ModelRouteRequest(task.policy.apiRole, assessment,
                    requiresCode = true, requiresReasoning = assessment.difficulty >= TaskDifficulty.COMPLEX,
                    allowedProfiles = allowed,
                    confirmedAssessment = task.policy.routeApi && assessment.unknown.isEmpty() &&
                        ReviewRole.SECURITY in task.policy.plannedReviews(),
                    economy = economy, history = history(task),
                    recoveringQuality = task.failures.keys.any { it.startsWith("verification:") || it.startsWith("review:") })
                ApiQueueRoute(task.id, assessment, ModelTaskRouter.select(profiles, policy, request))
            }.toList()
    }
}

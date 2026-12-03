package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ModelCapabilities
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.git.Worktree
import com.dpsmpx.dpai.tasks.DifficultyAssessment
import com.dpsmpx.dpai.tasks.TaskFacts
import com.dpsmpx.dpai.tasks.TaskRecord

/** Снимок для явного выбора: не разрешение на сеть или инструменты. Только в памяти. */
data class ApiTaskLaunchPlan(
    val project: ProjectId,
    val task: TaskRecord,
    val target: ExecutionTargetId,
    val model: AiModelRef,
    val capabilities: ModelCapabilities,
    val context: ContextProfile,
    val facts: TaskFacts,
    val assessment: DifficultyAssessment,
    val modeRevision: String,
)

/** Подготовленная в общем журнале сессия; резерв передаётся только её API-провайдеру.
 * close освобождает лишь локальную подготовку. Незавершённая сессия остаётся для сверки.
 */
data class PreparedApiTask(
    val plan: ApiTaskLaunchPlan,
    val session: SessionId,
    val tree: Worktree,
    val preparation: AiAdmission.ApiPreparation,
    val journal: ApiTaskRunStore,
    val baseHead: String,
) : AutoCloseable {
    init { require(ApiTaskRunIdentity.validHead(baseHead)) }
    override fun close() { preparation.close() }
}

/** Удерживает одноразовый резерв чтения на время независимого ревью. */
data class PreparedApiReview(
    val session: SessionId,
    val model: AiModelRef,
    val preparation: AiAdmission.ApiPreparation,
    val prompt: String,
    val context: ContextProfile,
    val head: String,
    val communication: String? = null,
) : AutoCloseable {
    override fun close() { preparation.close() }
}

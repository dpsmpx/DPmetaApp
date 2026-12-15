package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.RepositoryId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.WorktreeId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.git.Worktree

/** Локальный снимок от доверенного контроллера, не результат git status или самопроверки гостя. */
internal data class WorkspaceObservation(
    val target: ExecutionTargetId,
    val instance: String,
    val generation: String,
    val bindingRevision: String,
    val rulesRevision: String,
    val repository: RepositoryId,
    val tree: WorktreeId,
    val path: String,
    val branch: String,
    val mountRevision: String,
    val trustedHost: Boolean,
    val observedAt: Timestamp,
    val expiresAt: Timestamp,
)

/** Не создаёт дерево и не даёт прав на запуск. Смена идентичности требует нового допуска. */
internal class CliWorkspaceBinding private constructor(
    private val proof: EnvironmentProof,
    private val tree: Worktree,
    private val mountRevision: String,
    private val observation: (WorktreeId) -> WorkspaceObservation?,
    private val now: () -> Timestamp,
) {
    fun recheck(current: Worktree?, owner: SessionId?, workDir: String?): Outcome<Unit> {
        if (current == null || current.removed || current.copy(owner = tree.owner) != tree ||
            current.owner != owner || workDir != tree.path)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "рабочее дерево или его владелец изменились после допуска")
        val facts = observation(tree.id)
        if (!matches(proof, tree, facts, now()))
            return denied()
        if (facts?.mountRevision != mountRevision)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "привязка каталога изменилась после допуска")
        return Outcome.success(Unit)
    }

    companion object {
        fun bind(proof: EnvironmentProof, tree: Worktree, facts: WorkspaceObservation?,
                 observation: (WorktreeId) -> WorkspaceObservation?, now: () -> Timestamp): Outcome<CliWorkspaceBinding?> {
            if (facts == null || !matches(proof, tree, facts, now())) return denied()
            return Outcome.success(CliWorkspaceBinding(proof, tree, facts.mountRevision, observation, now))
        }

        private fun matches(proof: EnvironmentProof, tree: Worktree, facts: WorkspaceObservation?, now: Timestamp): Boolean =
            facts != null && facts.trustedHost && facts.observedAt <= now && now < facts.expiresAt &&
                facts.target == proof.target && facts.instance == proof.instance && facts.generation == proof.generation &&
                facts.bindingRevision == proof.bindingRevision && facts.rulesRevision == proof.rulesRevision &&
                facts.repository == tree.repository && facts.tree == tree.id && facts.path == tree.path &&
                facts.branch == tree.branch && facts.mountRevision.isNotBlank() && tree.path.isNotBlank()

        private fun denied(): Outcome.Failure =
            Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет актуального подтверждения привязки рабочего дерева")
    }
}

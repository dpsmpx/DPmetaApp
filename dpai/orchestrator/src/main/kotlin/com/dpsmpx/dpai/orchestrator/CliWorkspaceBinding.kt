package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.RepositoryId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.WorktreeId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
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
    val fingerprint: String,
    private val observation: (WorktreeId) -> WorkspaceObservation?,
    private val now: () -> Timestamp,
) {
    fun isFor(expected: EnvironmentProof): Boolean = proof == expected

    fun recheck(current: Worktree?, owner: SessionId?, workDir: String?): Outcome<Unit> {
        if (current == null || current.removed || current.copy(owner = tree.owner) != tree ||
            current.owner != owner || workDir != tree.path)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "рабочее дерево или его владелец изменились после допуска")
        val facts = observation(tree.id)
        if (facts == null || !matches(proof, current, facts, now()))
            return denied()
        if (fingerprint(proof, current, facts.mountRevision) != fingerprint)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "привязка каталога изменилась после допуска")
        return Outcome.success(Unit)
    }

    companion object {
        fun bind(proof: EnvironmentProof, tree: Worktree, facts: WorkspaceObservation?,
                 observation: (WorktreeId) -> WorkspaceObservation?, now: () -> Timestamp): Outcome<CliWorkspaceBinding?> {
            if (facts == null || !matches(proof, tree, facts, now())) return denied()
            return Outcome.success(CliWorkspaceBinding(proof, tree, fingerprint(proof, tree, facts.mountRevision), observation, now))
        }

        // Обновление наблюдения и захват ожидаемым владельцем не меняют идентичность.
        // Хеш не подтверждает свежесть и сам по себе не даёт разрешения на запуск.
        private fun fingerprint(proof: EnvironmentProof, tree: Worktree, mountRevision: String): String =
            Hashing.sha256(JsonObject.of(
                "schema" to JsonString("dpai.workspace-binding.v1"),
                "environment" to JsonString(proof.fingerprint()),
                "repository" to JsonString(tree.repository.value),
                "tree" to JsonString(tree.id.value),
                "path" to JsonString(tree.path),
                "branch" to JsonString(tree.branch),
                "mount" to JsonString(mountRevision),
            )).hex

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

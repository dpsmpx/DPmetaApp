package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.git.Worktree

/** Результат предварительного выбора, не аренда и не разрешение на внешний эффект. */
internal class CliRouteCandidate(
    val target: ExecutionTargetId,
    private val environment: CliEnvironmentAdmission,
    private val proof: EnvironmentProof?,
) {
    fun recheck(): Outcome<Unit> = environment.recheck(target, proof)

    fun bindWorkspace(repository: Repository?, remote: Boolean,
                      tree: Worktree?, owner: SessionId?): Outcome<CliWorkspaceBinding?> =
        environment.workspaceBinding(proof, repository, remote, tree, owner)

    /** Строгий выбранный маршрут резервируется только с точной привязкой дерева. */
    fun reservationFingerprint(workspace: CliWorkspaceBinding?): Outcome<String?> = when {
        proof == null && workspace == null -> Outcome.success(null)
        proof != null && workspace != null && workspace.isFor(proof) -> Outcome.success(workspace.fingerprint)
        else -> wrongWorkspace()
    }

    /** Единый барьер перед драйвером. Legacy не читает сведения о дереве. */
    fun recheckBeforeDriver(
        workspace: CliWorkspaceBinding?, current: () -> Worktree?, owner: SessionId?, workDir: String?,
    ): Outcome<Unit> {
        if (proof == null) {
            if (workspace != null) return wrongWorkspace()
            return recheck()
        }
        if (workspace == null || !workspace.isFor(proof)) return wrongWorkspace()
        val tree = workspace.recheck(current(), owner, workDir)
        if (tree is Outcome.Failure) return tree
        return recheck()
    }

    private fun wrongWorkspace(): Outcome.Failure =
        Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство рабочего дерева не относится к выбранному маршруту")
}

/** Фильтр заданного порядка targets: не добавляет другие targets и не резервирует слоты. */
internal object CliRouteCandidates {
    data class Selection(val accepted: List<CliRouteCandidate>, val firstFailure: Outcome.Failure?)

    fun select(order: List<ExecutionTargetId>, environment: CliEnvironmentAdmission): Selection {
        val accepted = mutableListOf<CliRouteCandidate>()
        var firstFailure: Outcome.Failure? = null
        for (target in order.distinct()) {
            when (val checked = environment.check(target)) {
                is Outcome.Failure -> if (firstFailure == null) firstFailure = checked
                is Outcome.Success -> accepted += CliRouteCandidate(target, environment, checked.value)
            }
        }
        return Selection(accepted, firstFailure)
    }
}

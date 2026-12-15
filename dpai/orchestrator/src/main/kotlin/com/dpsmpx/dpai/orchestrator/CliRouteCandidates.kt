package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.result.Outcome

/** Результат предварительного выбора, не аренда и не разрешение на внешний эффект. */
internal class CliRouteCandidate(
    val target: ExecutionTargetId,
    private val environment: CliEnvironmentAdmission,
    private val proof: EnvironmentProof?,
) {
    fun recheck(): Outcome<Unit> = environment.recheck(target, proof)
    fun environmentFingerprint(): String? = proof?.fingerprint()

    fun bindWorkspace(repository: com.dpsmpx.dpai.git.Repository?, remote: Boolean,
                      tree: com.dpsmpx.dpai.git.Worktree?, owner: com.dpsmpx.dpai.core.ids.SessionId?): Outcome<CliWorkspaceBinding?> =
        environment.workspaceBinding(proof, repository, remote, tree, owner)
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

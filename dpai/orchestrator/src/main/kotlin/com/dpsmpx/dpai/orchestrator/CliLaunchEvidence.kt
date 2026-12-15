package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.git.Worktree

/**
 * Привязка одной сессии к уже выбранной среде и дереву. Источники читают
 * только локальные снимки доверенного контроллера и журнала. Не право
 * запуска: проверка должна пройти вместе с долговечным резервом.
 */
internal class CliLaunchEvidence(
    private val candidate: CliRouteCandidate,
    private val workspace: CliWorkspaceBinding,
    private val session: SessionId,
    private val owner: SessionId?,
    private val currentTree: () -> Worktree?,
) {
    fun fingerprintFor(selected: CliRouteCandidate, expected: SessionId): Outcome<String> {
        if (selected !== candidate || expected != session || owner != null && owner != session ||
            candidate.environmentFingerprint() != workspace.environmentFingerprint())
            return mismatch()
        return Outcome.success(workspace.launchFingerprint(session, owner))
    }

    /** Проверяется при каждом эффекте, в том числе при подхвате после перезапуска. */
    fun verify(target: ExecutionTargetId, expected: SessionId, workDir: String? = null,
               requirePath: Boolean = false): Outcome<String> {
        if (target != candidate.target || requirePath && workDir != workspace.path) return mismatch()
        val fingerprint = when (val bound = fingerprintFor(candidate, expected)) {
            is Outcome.Failure -> return bound
            is Outcome.Success -> bound.value
        }
        when (val fresh = candidate.recheck()) {
            is Outcome.Failure -> return fresh
            is Outcome.Success -> Unit
        }
        when (val fresh = workspace.recheck(currentTree(), owner, workspace.path)) {
            is Outcome.Failure -> return fresh
            is Outcome.Success -> Unit
        }
        return Outcome.success(fingerprint)
    }

    private fun mismatch(): Outcome.Failure =
        Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство не соответствует сессии, среде или рабочему каталогу")
}

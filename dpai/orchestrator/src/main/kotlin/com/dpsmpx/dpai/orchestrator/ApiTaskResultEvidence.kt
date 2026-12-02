package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.git.GitStatus

/**
 * Предварительная сверка Git, а не разрешение на commit/DONE.
 * Porcelain status не доказывает неизменность игнорируемых файлов,
 * полноту rename-путей или отсутствие внешней правки между проверками.
 */
data class ApiTaskResultEvidence(
    val run: ApiTaskRunRecord,
    val branch: String,
    val head: String,
    val observedPaths: List<String>,
    val fingerprint: String? = null,
) {
    companion object {
        fun inspect(run: ApiTaskRunRecord, branch: String, scope: Set<String>, status: GitStatus, fingerprint: String? = null): Outcome<ApiTaskResultEvidence> {
            fun denied(message: String): Outcome<ApiTaskResultEvidence> =
                Outcome.failure(DiagCode.STATE_CONFLICT, message)
            if (run.phase != ApiTaskRunPhase.REPORTED) return denied("API-ответ не подтверждён")
            val base = run.identity.baseHead ?: return denied("исходный HEAD не записан; требуется сверка")
            if (status.head != base || status.branch != branch)
                return denied("HEAD или ветка изменились после подготовки")
            if (status.conflicted.isNotEmpty()) return denied("в дереве есть конфликты")
            val paths = (status.changed + status.untracked).distinct().sorted()
            if (scope.isEmpty() || paths.any { it !in scope })
                return denied("наблюдаемые изменения выходят за заявленную область")
            return Outcome.success(ApiTaskResultEvidence(run, branch, base, paths, fingerprint))
        }
    }
}

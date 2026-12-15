package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.git.Worktree

/** Решение о запрете повторного запуска. Не снимает маркер, не меняет дерево и не принимает коммит. */
internal object ApiRecoveryFence {
    fun reason(
        run: Outcome<ApiTaskRunRecord?>,
        worktree: () -> Worktree?,
        repositoryTarget: ExecutionTargetId?,
        readAcceptance: (ApiTaskRunIdentity) -> Outcome<ApiTaskAcceptanceIntent?>,
    ): String? = when (run) {
        is Outcome.Failure -> "API-задача требует сверки: " + run.errors.first().message
        is Outcome.Success -> run.value?.let { record ->
            val tree = worktree()
            val same = tree != null && !tree.removed && tree.id == record.identity.tree &&
                tree.owner == record.identity.session && repositoryTarget == record.identity.target
            if (!same) "API-задача требует сверки привязки рабочего дерева"
            else when (record.phase) {
                ApiTaskRunPhase.PREPARED -> "дерево подготовлено, запрос не отправлен"
                ApiTaskRunPhase.STARTED -> "исход API-хода не подтверждён; требуется сверка"
                ApiTaskRunPhase.REPORTED -> when (val intent = readAcceptance(record.identity)) {
                    is Outcome.Failure -> "API-задача требует сверки намерения принятия: " + intent.errors.first().message
                    is Outcome.Success -> if (intent.value != null) "API-коммит подготовлен; требуется сверка принятия"
                        else "API-модель ответила; требуется штатная проверка"
                }
                ApiTaskRunPhase.RECONCILE -> "API-ход прерван; требуется сверка рабочего дерева"
            }
        }
    }
}

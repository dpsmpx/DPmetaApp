package com.dpsmpx.dpai.monitoring

import com.dpsmpx.dpai.accounts.AiBackend
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.tasks.TaskEconomy

/** API — зарезервированные запросы; CLI — запущенные ходы. Токены берутся из отчётов провайдера. */
data class QuotaUsage(val task: TaskId, val session: String, val account: String?, val backend: AiBackend?,
                      val calls: Long, val tokens: Long) {
    companion object {
        fun of(record: SessionRecord, executor: Executor?): QuotaUsage = QuotaUsage(
            record.task, record.quotaSession(), record.apiModel?.profile?.value ?: record.subscription?.value,
            record.apiModel?.backend ?: executor?.let { AiModelRef.native(it, null).backend },
            maxOf(record.turn, record.usage.turns + record.usage.unknownTurns).toLong(), record.usage.chatTokens.known ?: 0,
        )
    }
}

fun SessionRecord.quotaSession(): String = provider?.value ?: id.value

object TaskQuota {
    fun allow(policy: TaskEconomy, task: TaskId, session: String?, account: String?, backend: AiBackend, expert: Boolean,
              project: List<QuotaUsage>, neighbours: () -> List<QuotaUsage>, expectedInput: Long = 0): Outcome<Unit> {
        fun check(limit: Long?, usage: Iterable<QuotaUsage>, scope: String, tokens: Boolean = false, reserve: Long = 0L): Outcome.Failure? {
            if (limit == null) return null
            var remaining = limit - reserve
            for (record in usage) {
                val spent = if (tokens) record.tokens else record.calls
                if (spent >= remaining) return Outcome.failure(DiagCode.RUN_BUDGET_EXHAUSTED,
                    "достигнут предел $scope" + if (reserve > 0L) "; часть бюджета зарезервирована для эксперта" else "")
                remaining -= spent
            }
            if (tokens && expectedInput > remaining)
                return Outcome.failure(DiagCode.RUN_BUDGET_EXHAUSTED, "оценка входа превышает оставшийся предел $scope")
            return null
        }
        val reserve = if (expert) 0L else policy.auditReserve
        val own = project.filter { it.task == task }
        check(policy.taskCalls, own, "обращений задачи", reserve = reserve)?.let { return it }
        check(policy.projectCalls, project, "обращений проекта", reserve = reserve)?.let { return it }
        check(policy.taskTokens, own, "токенов задачи", tokens = true)?.let { return it }
        check(policy.projectTokens, project, "токенов проекта", tokens = true)?.let { return it }
        if (session != null) check(policy.sessionCalls, own.filter { it.session == session }, "обращений сессии")?.let { return it }
        if (policy.accountCalls != null || policy.providerCalls != null) {
            val all = project + neighbours()
            if (account != null) check(policy.accountCalls, all.filter { it.account == account }, "обращений аккаунта")?.let { return it }
            check(policy.providerCalls, all.filter { it.backend == backend }, "обращений провайдера")?.let { return it }
        }
        return Outcome.success(Unit)
    }
}

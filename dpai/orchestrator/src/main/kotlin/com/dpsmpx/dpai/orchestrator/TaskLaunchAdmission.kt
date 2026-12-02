package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision

/** Проверка и локальный атомарный резерв точного CLI-маршрута. */
internal object TaskLaunchAdmission {
    fun prepare(gate: AiAdmission, session: com.dpsmpx.dpai.core.ids.SessionId,
        target: com.dpsmpx.dpai.core.ids.ExecutionTargetId, executor: Executor, route: RouteDecision): Outcome<Unit> {
        when (val checked = check(gate, executor, route)) {
            is Outcome.Failure -> return checked
            is Outcome.Success -> Unit
        }
        // prepareNative заново проверяет политику и занятость под общим замком.
        return gate.prepareNative(session.value, AiModelRef.native(executor, route.model), target)
    }

    fun check(gate: AiAdmission, executor: Executor, route: RouteDecision): Outcome<Unit> {
        val model = try {
            AiModelRef.native(executor, route.model)
        } catch (_: IllegalArgumentException) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "недопустимый идентификатор CLI-модели")
        }
        return gate.check(model)
    }

    fun resolve(gate: AiAdmission, executor: Executor, route: RouteDecision): RouteDecision {
        val mode = gate.snapshot().policy ?: return route
        val ref = AiModelRef.native(executor, null)
        val default = mode.allowed.firstOrNull { it.backend == ref.backend }
        return route.copy(model = route.model ?: default?.model, fallbackModel = null, subagents = false)
    }
}

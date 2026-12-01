package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision

/** Предварительная проверка точной модели. Не резервирует и не заменяет допуск раннера. */
internal object TaskLaunchAdmission {
    fun check(gate: AiAdmission, executor: Executor, route: RouteDecision): Outcome<Unit> {
        if (gate.configured() && executor != Executor.CLAUDE) {
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "для этого CLI ещё не подтверждён запрет делегирования в общем режиме ИИ")
        }
        val model = try {
            AiModelRef.native(executor, route.model)
        } catch (_: IllegalArgumentException) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "недопустимый идентификатор CLI-модели")
        }
        return gate.check(model)
    }
}

package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision

/** Проверка и локальный атомарный резерв точного CLI-маршрута. */
internal object TaskLaunchAdmission {
    internal class Prepared(private val candidate: CliRouteCandidate) {
        fun recheck(): Outcome<Unit> = candidate.recheck()
    }

    fun prepare(gate: AiAdmission, session: SessionId, target: ExecutionTargetId, executor: Executor, route: RouteDecision,
                environment: CliEnvironmentAdmission = CliEnvironmentAdmission()): Outcome<Prepared> {
        val proof = when (val checked = environment.check(target)) {
            is Outcome.Failure -> return checked
            is Outcome.Success -> checked.value
        }
        return reserve(gate, session, executor, route, CliRouteCandidate(target, environment, proof))
    }

    /** Не заменяет ранее выбранную привязку более свежей: изменение требует нового выбора. */
    fun prepareSelected(gate: AiAdmission, session: SessionId, executor: Executor, route: RouteDecision,
                        candidate: CliRouteCandidate, evidence: CliLaunchEvidence? = null): Outcome<Prepared> {
        when (val verified = candidate.recheck()) {
            is Outcome.Failure -> return verified
            is Outcome.Success -> Unit
        }
        val fingerprint = if (evidence == null) candidate.environmentFingerprint() else
            when (val bound = evidence.fingerprintFor(candidate, session)) {
                is Outcome.Failure -> return bound
                is Outcome.Success -> bound.value
            }
        return reserve(gate, session, executor, route, candidate, fingerprint)
    }

    private fun reserve(gate: AiAdmission, session: SessionId, executor: Executor, route: RouteDecision,
                        candidate: CliRouteCandidate, fingerprint: String? = candidate.environmentFingerprint()): Outcome<Prepared> {
        when (val checked = check(gate, executor, route)) {
            is Outcome.Failure -> return checked
            is Outcome.Success -> Unit
        }
        // prepareNative заново проверяет политику и занятость под общим замком.
        when (val reserved = gate.prepareNative(session.value, AiModelRef.native(executor, route.model), candidate.target,
            environmentFingerprint = fingerprint)) {
            is Outcome.Failure -> return reserved
            is Outcome.Success -> Unit
        }
        val prepared = Prepared(candidate)
        return when (val verified = prepared.recheck()) {
            is Outcome.Failure -> {
                gate.abandonPreparation(session.value)
                verified
            }
            is Outcome.Success -> Outcome.success(prepared)
        }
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

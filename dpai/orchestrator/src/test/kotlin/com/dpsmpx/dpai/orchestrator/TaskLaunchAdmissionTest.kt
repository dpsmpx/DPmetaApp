package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class TaskLaunchAdmissionTest {
    private fun route(model: String?) = RouteDecision(model, null, null, false, "test")
    private fun configured(executor: Executor = Executor.CLAUDE): AiAdmission = AiAdmission().also {
        assertIs<Outcome.Success<*>>(it.configure("unconfigured", AiModePolicy(AiMode.SINGLE,
            listOf(AiModelRef.native(executor, "opus"))), true))
    }

    @Test fun exactModelAllowedButAliasesAndUnspecifiedModelAreNot() {
        val gate = configured()
        assertIs<Outcome.Success<*>>(TaskLaunchAdmission.check(gate, Executor.CLAUDE, route("opus")))
        for (model in listOf("sonnet", "opus-latest", null)) {
            val result = TaskLaunchAdmission.check(gate, Executor.CLAUDE, route(model))
            assertEquals(DiagCode.OPERATION_NOT_ALLOWED, result.errors.single().code)
        }
        assertEquals(0, gate.active())
    }

    @Test fun activeReservationBlocksWithoutTakingAnother() {
        val gate = configured()
        assertIs<Outcome.Success<*>>(gate.acquire("existing", AiModelRef.native(Executor.CLAUDE, "opus")))
        assertEquals(DiagCode.RUNNER_TURN_ACTIVE,
            TaskLaunchAdmission.check(gate, Executor.CLAUDE, route("opus")).errors.single().code)
        assertEquals(1, gate.active())
    }

    @Test fun exactConfiguredNativeExecutorAdmitsAndSuppliesTheUnpinnedModel() {
        for (executor in Executor.entries) {
            val gate = configured(executor)
            val bound = TaskLaunchAdmission.resolve(gate, executor, route(null))
            assertEquals("opus", bound.model)
            assertIs<Outcome.Success<*>>(TaskLaunchAdmission.check(gate, executor, bound))
            val explicit = TaskLaunchAdmission.resolve(gate, executor, route("other"))
            assertEquals("other", explicit.model)
            assertIs<Outcome.Failure>(TaskLaunchAdmission.check(gate, executor, explicit))
        }
    }

    @Test fun invalidModelDoesNotThrow() {
        assertEquals(DiagCode.VALUE_INVALID, TaskLaunchAdmission.check(configured(), Executor.CLAUDE, route("bad model")).errors.single().code)
    }
}

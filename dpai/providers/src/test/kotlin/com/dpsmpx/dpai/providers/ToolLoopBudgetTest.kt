package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import kotlin.test.Test
import kotlin.test.assertEquals

class ToolLoopBudgetTest {
    @Test
    fun repeatedFailuresKeepMeasuredRoundsAndStopBeforeAnotherRequest() {
        var requests = 0
        val measured = mutableListOf<Long?>()
        val result = ToolLoop.run(mutableListOf(), listOf(ToolSpec("check", "check", JsonObject.of())), Cancel(), {},
            turn = {
                requests++
                Outcome.success(ToolLoop.Round("", StopKind.OTHER, "tool_calls", 10, 4,
                    JsonObject.of(), listOf(ToolCall("call-$requests", "check", JsonObject.of())), true))
            },
            results = { JsonObject.of() },
            execute = { ToolResult("same failure", true) },
            onRequestUsage = { measured += it.input.orNull() },
            failedRoundLimit = 3,
        )
        assertEquals(DiagCode.LOOP_DETECTED, result.errors.single().code)
        assertEquals(3, requests)
        assertEquals(listOf<Long?>(10L, 10L, 10L), measured.toList())
    }

    @Test
    fun reservesOnlyAfterLocalContextValidation() {
        val body = JsonObject.of("text" to JsonString("data"))
        var requests = 0
        val request = ChatRequest("test", emptyList(), inputBudget = ContextInputBudget(2, 1),
            beforeRequest = { requests++; Outcome.success(Unit) })
        assertEquals(DiagCode.CONTEXT_BUDGET_EXCEEDED, request.checkContext(body).errors.single().code)
        assertEquals(0, requests)
        assertEquals(true, request.copy(inputBudget = null).checkContext(body).isSuccess)
        assertEquals(1, requests)
    }
}

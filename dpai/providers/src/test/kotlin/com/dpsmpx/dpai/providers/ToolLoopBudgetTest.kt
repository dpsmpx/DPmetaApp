package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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
    fun cyclesAreBoundedButProgressResetsTheWindow() {
        val guard = FailedToolRounds(3)
        fun check(index: Int, failed: Boolean = true) = guard.check(listOf(
            ToolCall("id-$index", "check", JsonObject.of("kind" to JsonString((index % 2).toString()))) to ToolResult("error", failed)))
        repeat(5) { assertNull(check(it)) }
        assertNull(check(5, false))
        repeat(5) { assertNull(check(it)) }
        assertEquals(DiagCode.LOOP_DETECTED, check(5)?.errors?.single()?.code)
        val active = FailedToolRounds(3)
        repeat(50) { i ->
            val call = ToolCall("id", "check", JsonObject.of())
            assertNull(active.check(listOf(call to ToolResult("a".repeat(900) + i + "z".repeat(900), true).excerpt(256))))
        }
    }

    @Test
    fun roundBudgetPreservesShortResultsUnicodeOrderAndFailure() {
        val text = "HEAD" + "🧪".repeat(2000) + "TAIL"
        val calls = (1..3).map { ToolCall("id-$it", "check", JsonObject.of()) }
        val results = listOf(calls[0] to ToolResult(text, true, 17), calls[1] to ToolResult("ok"), calls[2] to ToolResult(text))
        val bounded = budgetResults(results, 32768, ContextInputBudget(2048, 4096))
        assertEquals(calls, bounded.map { it.first })
        assertTrue(bounded.sumOf { it.second.text.length } <= 1024)
        assertEquals(results[1], bounded[1])
        assertEquals(17L, bounded.first().second.exitCode)
        assertTrue(bounded.first().second.isError)
        for (result in listOf(bounded.first().second, bounded.last().second)) {
            assertTrue(result.text.startsWith("HEAD") && result.text.endsWith("TAIL"))
            assertTrue("неполный вывод" in result.text)
            assertTrue(Charsets.UTF_8.newEncoder().canEncode(result.text))
        }
        assertEquals(results, budgetResults(results, 32768, null))
    }

    @Test
    fun longOutputDoesNotRepeatOrCancelCalls() {
        var requests = 0
        var executions = 0
        val answer = ToolLoop.run(mutableListOf(), listOf(ToolSpec("check", "check", JsonObject.of())), Cancel(), {},
            turn = {
                val first = requests++ == 0
                Outcome.success(ToolLoop.Round("", StopKind.END, null, null, null, JsonObject.of(),
                    listOf(ToolCall("call", "check", JsonObject.of())), first))
            },
            results = {
                assertTrue(it.single().second.text.endsWith("diagnostic"))
                assertTrue(it.single().second.text.length <= ToolLoop.MAX_RESULT)
                JsonObject.of()
            },
            execute = { executions++; ToolResult("x".repeat(60000) + "diagnostic") })
        assertTrue(answer.isSuccess)
        assertEquals(1, executions)
        assertEquals(2, requests)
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

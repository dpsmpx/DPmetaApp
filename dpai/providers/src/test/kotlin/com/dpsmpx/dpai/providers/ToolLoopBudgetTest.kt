package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue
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

    private fun budgeted(limit: Int, rounds: Int, result: (Int) -> ToolResult, sizes: MutableList<Int>,
                         messages: MutableList<JsonValue> = mutableListOf(), input: (Int) -> String = { it.toString() }): Outcome<ChatReply> {
        var sent = 0
        var executed = 0
        return ToolLoop.run(messages, listOf(ToolSpec("check", "check", JsonObject.of())), Cancel(), {},
            turn = { history ->
                val size = history.sumOf { (it as JsonString).value.length }
                if (size > limit) Outcome.failure(DiagCode.CONTEXT_BUDGET_EXCEEDED, "over") else {
                    sizes += size
                    val number = sent++
                    Outcome.success(ToolLoop.Round("", StopKind.END, null, null, null, JsonString(""),
                        listOf(ToolCall("call-$number", "check", JsonObject.of("n" to JsonString(input(number))))), number < rounds))
                }
            },
            results = { values -> JsonString(values.joinToString("") { it.second.text }) },
            execute = { result(executed++) })
    }

    @Test
    fun overflowRemovesOldResultsThenShortensTheLatestInsteadOfStopping() {
        val sizes = mutableListOf<Int>()
        val messages = mutableListOf<JsonValue>()
        val digest = "a1".repeat(32)
        val answer = budgeted(3000, 3, { ToolResult("sha256=$digest " + "x".repeat(5000)) }, sizes, messages)
        assertTrue(answer.isSuccess)
        assertEquals(4, sizes.size)
        assertTrue(sizes.all { it <= 3000 })
        val texts = messages.map { (it as JsonString).value }
        assertTrue(texts.any { "Итог убран из запроса" in it })
        assertTrue("неполный вывод" in texts.last())
        assertTrue(texts.none { digest in it })
    }

    @Test
    fun initialRoundBudgetKeepsRulesAndHidesDigestFromPartialOutput() {
        val digest = "a1".repeat(32)
        val rules = ToolResult("rule ".repeat(1000), keep = true)
        val file = ToolResult("sha256=$digest " + "x".repeat(10000))
        val pairs = listOf(ToolCall("rules", "check", JsonObject.of()) to rules,
            ToolCall("file", "check", JsonObject.of()) to file)
        val bounded = budgetResults(pairs, 32768, ContextInputBudget(12_000, 6_000))
        assertEquals(rules, bounded.first().second)
        assertTrue("неполный вывод" in bounded.last().second.text)
        assertTrue(digest !in bounded.last().second.text)
        assertEquals(rules, rules.excerpt(32))
    }

    @Test
    fun keptContextIsNeverShortened() {
        val answer = budgeted(3000, 1, { ToolResult("rules ".repeat(1000), keep = true) }, mutableListOf())
        assertEquals(DiagCode.CONTEXT_BUDGET_EXCEEDED, answer.errors.single().code)
    }

    @Test
    fun rereadingRemovedResultsForeverStops() {
        val answer = budgeted(1500, 100, { ToolResult("y".repeat(1000)) }, mutableListOf(), input = { "same" })
        assertEquals(DiagCode.LOOP_DETECTED, answer.errors.single().code)
    }
}

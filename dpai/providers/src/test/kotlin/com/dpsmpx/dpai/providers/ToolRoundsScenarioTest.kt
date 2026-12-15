package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Запросы проходят через адаптер DeepSeek и сериализацию истории. Сетевой транспорт заменён. */
class ToolRoundsScenarioTest {
    private val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.DEEPSEEK_BASE_URL, "deepseek-flash")
    private val tools = listOf("run", "check_a", "check_b").map { ToolSpec(it, it, JsonObject.of()) }
    private val request = ChatRequest(account.model, listOf(ChatMessage(ChatRole.USER, "Проверь проект")), failedToolRoundLimit = 3)

    private fun response(id: Int, tool: String?, input: Long = 100): FakeReply {
        val message = if (tool == null) """{"role":"assistant","content":"OK"}""" else
            """{"role":"assistant","content":null,"reasoning_content":"plan","tool_calls":[{"id":"id-$id","type":"function","function":{"name":"$tool","arguments":"{}"}}]}"""
        val reason = if (tool == null) "stop" else "tool_calls"
        val usage = """{"prompt_tokens":$input,"completion_tokens":12,"prompt_cache_hit_tokens":5}"""
        return FakeReply(200, """{"choices":[{"message":$message,"finish_reason":"$reason"}],"usage":$usage}""")
    }

    @Test fun alternatingFailuresStopWithoutReplayingTheSuccessfulActionOrLosingUsage() {
        val plan = listOf("run", "check_a", "check_b", "check_a", "check_b", "check_a", "check_b")
        var index = 0
        val transport = FakeTransport { response(index, plan.getOrNull(index++)) }
        val provider = Providers.of(account, null, transport) as ToolChat
        val calls = mutableListOf<String>()
        val measured = mutableListOf<ChatUsage>()
        val totals = mutableListOf<Pair<Long?, Long?>>()
        var reserved = 0
        val metered = request.copy(beforeRequest = { reserved++; Outcome.success(Unit) },
            onRequestUsage = { measured += it }, onToolRoundUsage = { input, output -> totals += input to output })
        val result = provider.chatWithTools(metered, tools, Cancel(), {}) {
            calls += it.name
            if (it.name == "run") ToolResult("START" + "🧪".repeat(24000) + "END", exitCode = 0)
            else ToolResult("error", isError = true, exitCode = 1)
        }
        assertEquals(DiagCode.LOOP_DETECTED, result.errors.single().code)
        assertEquals(plan, calls.toList())
        assertEquals(7, transport.calls.size)
        assertEquals(7, reserved)
        assertEquals(List(7) { ChatUsage.of(100, 12, 5) }, measured.toList())
        assertEquals(List<Pair<Long?, Long?>>(7) { 100L to 12L }, totals.toList())
        val history = JsonParser().parse(transport.bodyOf()).valueOrNull().obj()!!["messages"].arr()
        val outputs = history.mapNotNull { it.obj()?.takeIf { row -> row["role"].str() == "tool" } }
        assertEquals(6, outputs.size)
        val report = outputs.first()["content"].str()!!
        assertTrue(report.startsWith("START") && report.endsWith("END") && "неполный вывод" in report)
        assertTrue(report.length <= ToolLoop.MAX_RESULT && Charsets.UTF_8.newEncoder().canEncode(report))
        assertTrue(outputs.drop(1).all { it["content"].str() == "ERROR: error" })
    }

    @Test fun cancellationDuringLastToolDoesNotProduceALoopOrAnotherRequest() {
        val cancel = Cancel()
        var count = 0
        val transport = FakeTransport { response(count, "check_a") }
        val provider = Providers.of(account, null, transport) as ToolChat
        val measured = mutableListOf<ChatUsage>()
        val result = provider.chatWithTools(request.copy(onRequestUsage = { measured += it }), tools, cancel, {}) {
            if (++count == 3) cancel.cancel()
            ToolResult("failed", isError = true)
        }
        assertEquals(DiagCode.CANCELLED_BY_USER, result.errors.single().code)
        assertEquals(3, transport.calls.size)
        assertEquals(List(3) { ChatUsage.of(100, 12, 5) }, measured.toList())
    }

    @Test fun cancellingFromTheLastTextCallbackKeepsUsageAndStopsTheTurn() {
        val cancel = Cancel()
        val transport = FakeTransport { response(1, null) }
        val provider = Providers.of(account, null, transport) as ToolChat
        val measured = mutableListOf<ChatUsage>()
        val result = provider.chatWithTools(request.copy(onRequestUsage = { measured += it }), tools, cancel,
            { cancel.cancel() }) { error("Нет вызовов") }
        assertEquals(DiagCode.CANCELLED_BY_USER, result.errors.single().code)
        assertEquals(ChatUsage.of(100, 12, 5), measured.single())
        assertEquals(1, transport.calls.size)
    }

    @Test fun completeCacheCountsSurviveAndInputOverflowStaysUnknown() {
        fun run(input: Long): ChatUsage {
            var first = true
            val transport = FakeTransport {
                if (first) { first = false; response(1, "run", input) } else response(2, null)
            }
            val provider = Providers.of(account, null, transport) as ToolChat
            return provider.chatWithTools(request, tools, Cancel(), {}) { ToolResult("ok") }.valueOrNull()!!.usage
        }
        assertEquals(ChatUsage.of(200, 24, 10), run(100))
        val overflow = run(Long.MAX_VALUE)
        assertIs<Measure.Unknown>(overflow.input)
        assertEquals(24L, overflow.output.orNull())
    }
}

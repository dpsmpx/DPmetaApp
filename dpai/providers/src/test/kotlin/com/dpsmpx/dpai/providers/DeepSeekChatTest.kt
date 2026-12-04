package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeepSeekChatTest {
    private val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.DEEPSEEK_BASE_URL, "deepseek-flash")
    private val tools = listOf(ToolSpec("read_file", "Чтение", JsonObject.of()))
    private val question = ChatMessage(ChatRole.USER, "Проверь файл")
    private val request = ChatRequest(account.model, listOf(question), continuationScope = "chat:workspace")
    private val terminal = """{"role":"assistant","content":"Готово","reasoning_content":"точный итог"}"""

    @Test fun optionsApplyOnlyToSupportedModelsOnOfficialEndpoints() {
        val stream = sse(null to """{"choices":[{"delta":{"reasoning_content":"скрытая часть","content":"ответ"},"finish_reason":"stop"}],"usage":{"prompt_tokens":12,"completion_tokens":20,"prompt_cache_hit_tokens":8}}""",
            null to "[DONE]")
        val transport = FakeTransport { FakeReply(200, stream) }
        val provider = Providers.of(account, null, transport)
        assertEquals(listOf("none", "low", "high", "max"), ApiChatOptions.efforts(account, account.model))
        assertEquals(ApiChatOptions.efforts(account, account.model),
            ApiChatOptions.efforts(account.copy(baseUrl = "https://${ApiPresets.DEEPSEEK_HOST}"), "deepseek-v4-pro"))
        assertTrue(ApiChatOptions.efforts(account.copy(baseUrl = "https://${ApiPresets.DEEPSEEK_HOST}/custom"), account.model).isEmpty())
        assertTrue(ApiChatOptions.efforts(account.copy(baseUrl = "https://openrouter.ai/api/v1"), account.model).isEmpty())
        assertTrue(ApiChatOptions.efforts(account, "deepseek-chat").isEmpty())
        val visible = StringBuilder()
        val answer = provider.chat(request.copy(effort = "max"), Cancel()) { visible.append(it) }.valueOrNull()!!
        assertEquals("ответ", visible.toString())
        assertEquals(ChatUsage.of(12, 20, 8), answer.usage)
        val enabled = body(transport)
        assertEquals("enabled", enabled["thinking"].obj()?.get("type").str())
        assertEquals("max", enabled["reasoning_effort"].str())
        provider.chat(request.copy(effort = "none"), Cancel()) {}.valueOrNull()!!
        val disabled = body(transport)
        assertEquals("disabled", disabled["thinking"].obj()?.get("type").str())
        assertNull(disabled["reasoning_effort"])
    }

    @Test fun toolRoundsAndCompletedTurnAreReplayedExactlyWithinTheSameChatAndModel() {
        val responses = ArrayDeque(listOf(toolReply("первая мысль"), toolReply("вторая мысль"), reply(terminal)))
        val transport = FakeTransport { FakeReply(200, responses.removeFirst()) }
        val provider = Tools(transport)
        val answer = provider.send(request) { ToolResult("результат файла") }
        val captured = assertNotNull(answer.deepSeekTurn)
        assertEquals("Готово", answer.text)
        val third = body(transport)["messages"].arr()
        assertEquals(listOf("первая мысль", "вторая мысль"), third.mapNotNull { it.obj()?.get("reasoning_content").str() })
        val next = request.copy(messages = listOf(question, ChatMessage(ChatRole.ASSISTANT, answer.text, captured), ChatMessage(ChatRole.USER, "Что дальше?")))
        responses.add(reply(terminal))
        provider.send(next) { error("Исторические вызовы не выполняются снова") }
        val replay = body(transport)["messages"].arr()
        assertEquals(third, replay.take(third.size))
        assertEquals("точный итог", replay[replay.lastIndex - 1].obj()?.get("reasoning_content").str())
        assertEquals("Что дальше?", replay.last().obj()?.get("content").str())

        val scopeChanges = listOf(account to next.copy(continuationScope = "different-chat"),
            account to next.copy(continuationScope = "chat:changed-workspace"),
            account to next.copy(model = "deepseek-v4-pro"),
            account.copy(id = IdKinds.ACCOUNT.parse("acc_01J9ZQ3K8M7N6P5R4S3T2V1W0Y").valueOrNull()!!) to next,
            account to next.copy(messages = listOf(question.copy(text = "Другой вопрос")) + next.messages.drop(1)),
            account.copy(baseUrl = "https://${ApiPresets.DEEPSEEK_HOST}") to next)
        for ((target, input) in scopeChanges) {
            val fresh = FakeTransport { FakeReply(200, reply(terminal)) }
            Tools(fresh, target).send(input) { error("Нет нового вызова инструмента") }
            val messages = body(fresh)["messages"].arr()
            val first = messages.single().obj()!!
            assertEquals("user", first["role"].str())
            assertTrue(first["content"].str().orEmpty().contains("Готово"))
            assertTrue("reasoning_content" !in fresh.bodyOf() && "результат файла" !in fresh.bodyOf())
        }
        val other = FakeTransport { FakeReply(200, reply(terminal)) }
        Tools(other, account.copy(baseUrl = "https://openrouter.ai/api/v1")).send(next) { error("Нет вызовов") }
        assertTrue("reasoning_content" !in other.bodyOf() && "результат файла" !in other.bodyOf())
        assertNull(body(other)["thinking"])
    }

    @Test fun missingReasoningRefusesAWholeToolBatchBeforeExecution() {
        val transport = FakeTransport { FakeReply(200, toolReply(null)) }
        var executions = 0
        val p = Providers.of(account, null, transport) as ToolChat
        val result = p.chatWithTools(request, tools, Cancel(), {}) { executions++; ToolResult("unexpected") }
        assertEquals(DiagCode.PROVIDER_REPLY_INVALID, result.errors.single().code)
        assertEquals(0, executions)
    }

    @Test fun disabledThinkingKeepsToolCallsAndDiscardsUnexpectedReasoning() {
        val responses = ArrayDeque(listOf(toolReply("лишняя мысль"), reply(terminal)))
        val transport = FakeTransport { FakeReply(200, responses.removeFirst()) }
        val result = Tools(transport).send(request.copy(effort = "none")) { ToolResult("результат файла") }
        assertEquals(2, transport.calls.size)
        assertTrue("лишняя мысль" !in transport.bodyOf() && "результат файла" in transport.bodyOf())
        assertNull(result.deepSeekTurn)
    }

    @Test fun overBudgetReplayUsesVisibleHistoryAndNeverStoresTheTapeInTheChatDocument() {
        val verbose = terminal.replace("точный итог", "приватная деталь " + "рассуждение ".repeat(1500))
        val long = FakeTransport { FakeReply(200, reply(verbose)) }
        val initial = Tools(long).send(request) { error("Нет вызовов") }
        assertNotNull(initial.deepSeekTurn)
        val id = IdKinds.CORRELATION.parse("cor_01J9ZQ3K8M7N6P5R4S3T2V1W0X").valueOrNull()!!
        val scope = "1".repeat(64)
        val source = "2".repeat(64)
        val chat = Conversation(id, account.id, "Проект", listOf(
            ChatEntry(ChatRole.USER, question.text, contextScope = scope),
            ChatEntry(ChatRole.ASSISTANT, initial.text, contextScope = scope, contextSources = mapOf("a.kt" to source),
                deepSeekTurn = initial.deepSeekTurn),
            ChatEntry(ChatRole.USER, "Продолжи"),
        ))
        val history = chat.projectContext(scope, mapOf("a.kt" to source), false, 5, 4000, 1000).valueOrNull()!!.messages
        assertNotNull(history[1].deepSeekTurn)
        val stale = chat.projectContext(scope, mapOf("a.kt" to "3".repeat(64)), false, 5, 4000, 1000).valueOrNull()!!.messages
        assertTrue(stale.none { it.role == ChatRole.ASSISTANT })
        val serialized = ChatBook.toJson(listOf(chat))
        assertTrue("приватная деталь" !in CanonicalJson.write(serialized))
        val restored = ChatBook.fromJson(serialized).valueOrNull()!!.single()
        assertEquals(initial.text, restored.entries[1].text)
        assertNull(restored.entries[1].deepSeekTurn)

        var reservations = 0
        val transport = FakeTransport { FakeReply(200, reply(terminal)) }
        Tools(transport).send(request.copy(messages = history, inputBudget = ContextInputBudget(4096, 2000),
            beforeRequest = { reservations++; Outcome.success(Unit) })) { error("Нет вызовов") }
        assertEquals(1, reservations)
        assertEquals(1, transport.calls.size)
        val text = body(transport)["messages"].arr().single().obj()?.get("content").str().orEmpty()
        assertTrue("Готово" in text && "Продолжи" in text && "приватная деталь" !in transport.bodyOf())
    }

    private inner class Tools(transport: FakeTransport, profile: com.dpsmpx.dpai.accounts.ApiProfile = account) {
        private val provider = Providers.of(profile, null, transport) as ToolChat
        fun send(request: ChatRequest, run: (ToolCall) -> ToolResult): ChatReply =
            provider.chatWithTools(request, tools, Cancel(), {}, run).valueOrNull()!!
    }

    private fun body(transport: FakeTransport) = JsonParser().parse(transport.bodyOf()).valueOrNull().obj()!!

    private fun toolReply(reasoning: String?): String {
        val field = reasoning?.let { """, "reasoning_content":"$it"""" }.orEmpty()
        return reply("""{"role":"assistant","content":null,"tool_calls":[{"id":"call","type":"function","function":{"name":"read_file","arguments":"{}"}}]$field}""", "tool_calls")
    }

    private fun reply(message: String, stop: String = "stop") = """{"choices":[{"message":$message,"finish_reason":"$stop"}]}"""
}

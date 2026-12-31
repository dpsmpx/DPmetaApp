package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Контракты API-инструментов, а не только текст чата: реальный цикл чтения и правки (D-214). */
class ProjectToolsProviderTest {
    private val request = ChatRequest("model", listOf(ChatMessage(ChatRole.USER, "Исправь проект")))
    private val tools = listOf(ToolSpec("read_file", "Прочитать файл", JsonObject.of()), ToolSpec("write_file", "Записать файл", JsonObject.of()))
    private fun openAi(message: String, reason: String, usage: String = "") = """{"choices":[{"message":$message,"finish_reason":"$reason"}]$usage}"""
    private fun call(id: String, name: String, args: String = "{}") = """{"id":"$id","type":"function","function":{"name":"$name","arguments":"$args"}}"""

    @Test fun everyProviderRefusesAnOversizedContextBeforeNetworkOrTools() {
        val profiles = listOf(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1"),
            profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.XAI_BASE_URL),
            profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), profile(ProviderKind.GEMINI, "https://generativelanguage.googleapis.com/v1beta"),
            profile(ProviderKind.ANTHROPIC, "https://api.anthropic.com/v1"))
        for (profile in profiles) {
            val transport = FakeTransport { error("budget must fail before network") }
            val provider = Providers.of(profile, Secret(sampleKey("api")), transport) as ToolChat
            val result = provider.chatWithTools(request.copy(inputBudget = ContextInputBudget(100, 50)), tools, Cancel(), {}) { error("tool must not run") }
            assertEquals(com.dpsmpx.dpai.core.diagnostics.DiagCode.CONTEXT_BUDGET_EXCEEDED, result.errors.single().code)
            assertEquals(0, transport.calls.size)
        }
    }

    @Test fun scopeRevocationStopsTheNextToolRoundWithoutSendingItsOutput() {
        val t = FakeTransport { FakeReply(200, openAi("""{"role":"assistant","tool_calls":[${call("a", "read_file")}]}""", "tool_calls")) }
        val provider = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), null, t) as ToolChat
        var revoked = false
        val request = request.copy(beforeSend = {
            if (revoked) Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.OPERATION_NOT_ALLOWED, "profile revoked") else Outcome.success(Unit)
        })
        val result = provider.chatWithTools(request, tools, Cancel(), {}) { revoked = true; ToolResult("must not leave device after revocation") }
        assertEquals(com.dpsmpx.dpai.core.diagnostics.DiagCode.OPERATION_NOT_ALLOWED, result.errors.single().code)
        assertEquals(1, t.calls.size)
    }

    @Test fun changedContextReplacesTheInitialHistoryAndKeepsOnlyOneExecutionPerTool() {
        val replies = ArrayDeque(listOf(
            openAi("""{"role":"assistant","tool_calls":[${call("a", "write_file")}]}""", "tool_calls"),
            openAi("""{"role":"assistant","tool_calls":[${call("b", "read_file")}]}""", "tool_calls"),
            openAi("""{"role":"assistant","content":"Готово"}""", "stop")
        ))
        val t = FakeTransport { FakeReply(200, replies.removeFirst()) }
        val model = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), null, t) as ToolChat
        val executed = mutableListOf<String>()
        val prior = listOf(ChatMessage(ChatRole.USER, "прошлый вопрос"), ChatMessage(ChatRole.ASSISTANT, "старый ответ"))
        val input = request.copy(messages = prior + request.messages, system = "старое правило", refreshContext = {
            Outcome.success(if (executed.size == 1) ChatContextUpdate(request.messages, "свежее правило") else null)
        })
        val result = model.chatWithTools(input, tools, Cancel(), {}) { executed += it.name; ToolResult("готово-${it.id}") }
        assertEquals("Готово", result.valueOrNull()?.text)
        assertEquals(listOf("write_file", "read_file"), executed)
        assertEquals(3, t.calls.size)
        assertTrue("старый ответ" in t.bodyOf(t.calls.first()))
        for (requestSent in t.calls.drop(1)) {
            val body = t.bodyOf(requestSent)
            assertTrue("старый ответ" !in body && "старое правило" !in body)
            assertTrue("свежее правило" in body && "Исправь проект" in body && "готово-a" in body)
        }
        assertTrue("готово-b" in t.bodyOf())
    }

    @Test fun failedContextRefreshStopsBeforeNetworkOrSideEffects() {
        val t = FakeTransport { error("отправка запрещена") }
        val provider = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1"), null, t) as ToolChat
        val failure = Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.OPERATION_NOT_ALLOWED, "доступ отозван")
        val result = provider.chatWithTools(request.copy(refreshContext = { failure }), tools, Cancel(), {}) { error("запрещено") }
        assertEquals(failure, result)
        assertTrue(t.calls.isEmpty())
    }

    @Test fun officialOpenAiUsesStatelessResponsesAndPreservesReasoningItems() {
        var round = 0
        val first = """{"status":"completed","output":[{"type":"reasoning","id":"r1","summary":[],"encrypted_content":"opaque"},{"type":"function_call","id":"fc1","call_id":"c1","name":"read_file","arguments":"{}"}],"usage":{"input_tokens":3,"output_tokens":1}}"""
        val finalReply = """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Готово"}]}],"usage":{"input_tokens":4,"output_tokens":2}}"""
        val t = FakeTransport { FakeReply(200, if (round++ == 0) first else finalReply) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1"), Secret(sampleKey("api")), t) as ToolChat
        val calls = arrayListOf<String>()
        val answer = p.chatWithTools(request.copy(model = "gpt-5.5", effort = "high"), tools, Cancel(), {}) {
            calls += it.name
            ToolResult("файл")
        }.valueOrNull()!!
        assertEquals(listOf("read_file"), calls)
        assertEquals("Готово", answer.text)
        assertEquals(Measure.observed(7L), answer.usage.input)
        assertEquals("https://api.openai.com/v1/responses", t.last.url.toString())
        assertTrue(t.bodyOf().contains("\"store\":false"))
        assertTrue(t.bodyOf().contains("\"strict\":false"))
        assertTrue(t.bodyOf().contains("encrypted_content"))
        assertTrue(t.bodyOf().contains("function_call_output"))
        assertTrue(!t.bodyOf().contains("previous_response_id"))
        assertEquals(2, t.calls.size)
        for (call in t.calls) assertTrue("\"reasoning\":{\"effort\":\"high\"}" in t.bodyOf(call))
    }

    @Test fun incompleteOpenAiResponseNeverExecutesAPartialFunctionCall() {
        val t = FakeTransport { FakeReply(200, """{"status":"incomplete","output":[{"type":"function_call","call_id":"c1","name":"write_file","arguments":"{"}]}""") }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1"), null, t) as ToolChat
        var calls = 0
        val answer = p.chatWithTools(request, tools, Cancel(), {}) { calls++; ToolResult("ошибка") }.valueOrNull()!!
        assertEquals(0, calls)
        assertEquals(StopKind.LENGTH, answer.stop)
    }

    @Test fun openAiResponsesKeepsTheGifInTheUserMessageDuringToolRounds() {
        var round = 0
        val first = """{"status":"completed","output":[{"type":"function_call","call_id":"c1","name":"read_file","arguments":"{}"}]}"""
        val last = """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Готово"}]}]}"""
        val t = FakeTransport { FakeReply(200, if (round++ == 0) first else last) }
        val provider = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1"), Secret(sampleKey("api")), t) as ToolChat
        val image = sampleChatGif()
        val input = request.copy(model = "gpt-5.5", system = "Инструкции проекта", image = image, inputBudget = ContextInputBudget(2000, 2000))
        assertEquals("Готово", provider.chatWithTools(input, tools, Cancel(), {}) { ToolResult("прочитан файл") }.valueOrNull()?.text)
        assertEquals(2, t.calls.size)
        val bodies = t.calls.map { JsonParser().parse(t.bodyOf(it)).valueOrNull().obj()!! }
        val user = bodies[0]["input"].arr().single()
        assertEquals(user, bodies[1]["input"].arr().first())
        val parts = user.obj()?.get("content").arr()
        assertEquals("input_text", parts[0].obj()?.get("type").str())
        assertEquals("input_image", parts[1].obj()?.get("type").str())
        assertEquals("data:${image.mediaType};base64,${image.base64}", parts[1].obj()?.get("image_url").str())
        assertEquals("Инструкции проекта", bodies[1]["instructions"].str())
        assertTrue(t.bodyOf().contains("function_call_output"))
        assertTrue(t.bodyOf().contains("\"store\":false"))
    }

    @Test fun openAiResponsesKeepsPdfInToolRoundsAndReservesThePageBudget() {
        val pdf = sampleChatPdf(pages = 2)
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1", model = "gpt-5.5")
        val reserve = ApiChatOptions.estimatedAttachmentTokens(account, account.model, null, pdf)
        assertEquals(12000L, reserve)
        assertEquals(20746L, ApiChatOptions.estimatedAttachmentTokens(account, "gpt-5.2", null, pdf))
        val first = """{"status":"completed","output":[{"type":"function_call","call_id":"c1","name":"read_file","arguments":"{}"}]}"""
        val last = """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Готово"}]}]}"""
        var round = 0
        val t = FakeTransport { FakeReply(200, if (round++ == 0) first else last) }
        val provider = Providers.of(account, Secret(sampleKey("api")), t) as ToolChat
        val visual = request.copy(model = account.model, pdf = pdf, inputBudget = ContextInputBudget(2000, reserve + 2500))
        val reply = provider.chatWithTools(visual, tools, Cancel(), {}) { ToolResult("прочитан файл") }
        assertEquals("Готово", reply.valueOrNull()?.text)
        assertEquals(2, t.calls.size)
        val bodies = t.calls.map { JsonParser().parse(t.bodyOf(it)).valueOrNull().obj()!! }
        val user = bodies.first()["input"].arr().single()
        assertEquals(user, bodies.last()["input"].arr().first())
        val file = user.obj()?.get("content").arr().first().obj()!!
        assertEquals("input_file", file["type"].str())
        assertEquals("high", file["detail"].str())
        assertEquals("data:application/pdf;base64,${pdf.base64}", file["file_data"].str())
        assertTrue("\"store\":false" in t.bodyOf())
        val restricted = visual.copy(inputBudget = ContextInputBudget(2000, reserve))
        val failed = provider.chatWithTools(restricted, tools, Cancel(), {}) { error("Нет доступного контекста") }
        assertEquals(com.dpsmpx.dpai.core.diagnostics.DiagCode.CONTEXT_BUDGET_EXCEEDED, failed.errors.single().code)
        assertEquals(2, t.calls.size)
    }

    @Test fun grokKeepsTheImageAndAppliesObservedImageTokensBetweenToolRounds() {
        val image = sampleChatImage(bytes = 5000)
        val visual = request.copy(model = "grok-4.7", system = "Правила проекта", effort = "high", image = image,
            inputBudget = ContextInputBudget(1800, 2000))
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.XAI_BASE_URL)
        for (imageTokens in listOf(800L, 2200L)) {
            var round = 0
            val first = """{"status":"completed","output":[{"type":"reasoning","encrypted_content":"opaque"},{"type":"function_call","call_id":"c1","name":"read_file","arguments":"{}"}],"usage":{"input_tokens":${imageTokens + 30},"input_tokens_details":{"image_tokens":$imageTokens},"output_tokens":5,"output_tokens_details":{"reasoning_tokens":11}}}"""
            val last = """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":"Готово"}]}],"usage":{"input_tokens":900,"output_tokens":3,"total_tokens":910,"output_tokens_details":{"reasoning_tokens":7}}}"""
            val t = FakeTransport { FakeReply(200, if (round++ == 0) first else last) }
            val p = Providers.of(account, Secret(sampleKey("api")), t) as ToolChat
            val reply = p.chatWithTools(visual, tools, Cancel(), {}) {
                assertEquals("c1", it.id)
                assertEquals("read_file", it.name)
                ToolResult("прочитан файл")
            }
            if (imageTokens < visual.inputBudget!!.maxTokens) {
                val response = assertIs<Outcome.Success<ChatReply>>(reply).value
                assertEquals("Готово", response.text)
                assertEquals(Measure.observed(imageTokens + 930L), response.usage.input)
                assertEquals(Measure.observed(26L), response.usage.output)
                assertEquals(2, t.calls.size)
                val histories = t.calls.map { JsonParser().parse(t.bodyOf(it)).valueOrNull().obj()?.get("input").arr() }
                assertEquals(histories[0].single(), histories[1].first())
                assertEquals("opaque", histories[1][1].obj()?.get("encrypted_content").str())
                val output = histories[1].last().obj()
                assertEquals("function_call_output", output?.get("type").str())
                assertEquals("c1", output?.get("call_id").str())
                assertEquals("прочитан файл", output?.get("output").str())
                assertEquals("${ApiPresets.XAI_BASE_URL}/responses", t.last.url.toString())
                assertTrue("\"store\":false" in t.bodyOf())
                assertTrue("\"reasoning\":{\"effort\":\"high\"}" in t.bodyOf())
            } else {
                assertEquals(com.dpsmpx.dpai.core.diagnostics.DiagCode.CONTEXT_BUDGET_EXCEEDED, reply.errors.single().code)
                assertEquals(1, t.calls.size)
            }
        }
    }

    @Test fun openAiReadsThenWritesAndEchoesOpaqueAssistantFields() {
        val responses = ArrayDeque(listOf(
            openAi("""{"role":"assistant","reasoning_content":"trace","tool_calls":[${call("a", "read_file") }]}""", "tool_calls", """, "usage":{"prompt_tokens":4,"completion_tokens":2}"""),
            openAi("""{"role":"assistant","tool_calls":[${call("b", "write_file") }]}""", "tool_calls"),
            openAi("""{"role":"assistant","content":"Готово"}""", "stop", """, "usage":{"prompt_tokens":7,"completion_tokens":3}"""),
        ))
        val transport = FakeTransport { FakeReply(200, responses.removeFirst()) }
        val provider = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), Secret(sampleKey("api")), transport) as ToolChat
        val calls = arrayListOf<String>()
        val reply = provider.chatWithTools(request, tools, Cancel(), {}) { calls += it.name; ToolResult("результат") }.valueOrNull()!!
        assertEquals(listOf("read_file", "write_file"), calls)
        assertEquals("Готово", reply.text)
        assertIs<Measure.Unknown>(reply.usage.input, "неизвестный расход промежуточного запроса не превращается в частичную сумму")
        assertTrue(transport.bodyOf().contains("reasoning_content"))
        assertTrue(transport.bodyOf().contains("tool_call_id"))
        assertTrue(transport.calls.all { !transport.bodyOf(it).contains(sampleKey("api")) })
    }

    @Test fun duplicateIdsRefuseWholeBatchBeforeAnyWrite() {
        val t = FakeTransport { FakeReply(200, openAi("""{"role":"assistant","tool_calls":[${call("same", "write_file")},${call("same", "write_file")}]}""", "tool_calls")) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), null, t) as ToolChat
        var writes = 0
        assertIs<Outcome.Failure>(p.chatWithTools(request, tools, Cancel(), {}) { writes++; ToolResult("ok") })
        assertEquals(0, writes)
    }

    @Test fun compatibleProviderMayReuseACallIdInADifferentResponse() {
        var round = 0
        val t = FakeTransport { FakeReply(200, when (round++) {
            0 -> openAi("""{"role":"assistant","tool_calls":[${call("call-0", "read_file")}]}""", "tool_calls")
            1 -> openAi("""{"role":"assistant","tool_calls":[${call("call-0", "write_file")}]}""", "tool_calls")
            else -> openAi("""{"role":"assistant","content":"done"}""", "stop")
        }) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), null, t) as ToolChat
        val invoked = arrayListOf<String>()
        assertIs<Outcome.Success<*>>(p.chatWithTools(request, tools, Cancel(), {}) { invoked += it.name; ToolResult("ok") })
        assertEquals(listOf("read_file", "write_file"), invoked)
    }

    @Test fun compatibleProviderContinuesPastSixteenToolRounds() {
        var round = 0
        val t = FakeTransport { FakeReply(200, if (round++ < 24) {
            openAi("""{"role":"assistant","tool_calls":[${call("id-$round", "read_file") }]}""", "tool_calls")
        } else openAi("""{"role":"assistant","content":"Готово"}""", "stop")) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), null, t) as ToolChat
        var executed = 0
        val reply = p.chatWithTools(request, tools, Cancel(), {}) { executed++; ToolResult("ok") }.valueOrNull()!!
        assertEquals(24, executed)
        assertEquals(25, t.calls.size)
        assertEquals("Готово", reply.text)
        assertEquals(StopKind.END, reply.stop)
    }

    @Test fun truncatedReplyNeverExecutesToolsAndUnknownToolNeverReachesExecutor() {
        for (reason in listOf("length", "content_filter")) {
            val t = FakeTransport { FakeReply(200, openAi("""{"role":"assistant","tool_calls":[${call("a", "write_file")}]}""", reason)) }
            var writes = 0
            val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), null, t) as ToolChat
            p.chatWithTools(request, tools, Cancel(), {}) { writes++; ToolResult("ok") }
            assertEquals(0, writes)
        }
        var number = 0
        val t = FakeTransport { FakeReply(200, if (number++ == 0) openAi("""{"role":"assistant","tool_calls":[${call("a", "foreign_tool")}]}""", "tool_calls") else openAi("""{"role":"assistant","content":"Нет доступа"}""", "stop")) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), null, t) as ToolChat
        var foreignCalls = 0
        p.chatWithTools(request, tools, Cancel(), {}) { foreignCalls++; ToolResult("не должен исполняться") }
        assertEquals(0, foreignCalls)
        assertTrue(t.bodyOf().contains("ERROR"))
    }

    @Test fun geminiPreservesThoughtSignatureAndRealIdIncludingLocalLookingPrefix() {
        val first = """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"id":"gemini-native","name":"read_file","args":{}},"thoughtSignature":"opaque"}]},"finishReason":"STOP"}]}"""
        val last = """{"candidates":[{"content":{"role":"model","parts":[{"text":"Готово"}]},"finishReason":"STOP"}]}"""
        for ((model, setting) in mapOf("gemini-3-flash-preview" to "\"thinkingLevel\":\"LOW\"", "gemini-2.5-flash-lite" to "\"thinkingBudget\":1024")) {
            var n = 0
            val t = FakeTransport { FakeReply(200, if (n++ == 0) first else last) }
            val p = Providers.of(profile(ProviderKind.GEMINI), Secret(sampleKey("api")), t) as ToolChat
            val answer = p.chatWithTools(request.copy(model = model, effort = "low"), tools, Cancel(), {}) {
                ToolResult("текст")
            }.valueOrNull()!!
            assertEquals("Готово", answer.text)
            assertTrue(t.bodyOf().contains("thoughtSignature"))
            assertTrue(t.bodyOf().contains("functionResponse"))
            assertTrue(t.bodyOf().contains("gemini-native"))
            assertEquals("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent", t.last.url.toString())
            assertEquals(2, t.calls.size)
            for (call in t.calls) assertTrue("\"thinkingConfig\":{$setting}" in t.bodyOf(call))
        }
    }

    @Test fun grokKeepsTheSelectedEffortDuringToolCalls() {
        val first = """{"status":"completed","output":[{"type":"function_call","call_id":"read1","name":"read_file","arguments":"{}"}],"usage":{"input_tokens":17,"output_tokens":3,"total_tokens":27,"output_tokens_details":{"reasoning_tokens":7}}}"""
        val last = """{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"Готово"}]}],"usage":{"input_tokens":20,"output_tokens":5,"output_tokens_details":{"reasoning_tokens":10}}}"""
        var round = 0
        val t = FakeTransport { FakeReply(200, if (round++ == 0) first else last) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.XAI_BASE_URL), Secret(sampleKey("api")), t) as ToolChat
        val answer = p.chatWithTools(request.copy(model = "grok-4.7", effort = "xhigh"), tools, Cancel(), {}) {
            assertEquals("read_file", it.name)
            ToolResult("текст")
        }.valueOrNull()!!
        assertEquals("Готово", answer.text)
        assertEquals(Measure.observed(25L), answer.usage.output)
        assertEquals(2, t.calls.size)
        for (call in t.calls) assertTrue("\"reasoning\":{\"effort\":\"xhigh\"}" in t.bodyOf(call))
    }

    @Test fun cancellationAfterReadPreventsTheNextTool() {
        val t = FakeTransport { FakeReply(200, openAi("""{"role":"assistant","tool_calls":[${call("a", "read_file")},${call("b", "write_file")}]}""", "tool_calls")) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), null, t) as ToolChat
        val cancel = Cancel()
        val calls = arrayListOf<String>()
        assertIs<Outcome.Failure>(p.chatWithTools(request, tools, cancel, {}) { calls += it.name; cancel.cancel(); ToolResult("ok") })
        assertEquals(listOf("read_file"), calls)
    }

    @Test fun geminiAcceptsOmittedArgsAndDoesNotInventProviderIds() {
        for (args in listOf("", ",\"args\":null")) {
            var n = 0
            val first = """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"read_file"$args}}]},"finishReason":"STOP"}]}"""
            val last = """{"candidates":[{"content":{"role":"model","parts":[{"text":"Готово"}]},"finishReason":"STOP"}]}"""
            val t = FakeTransport { FakeReply(200, if (n++ == 0) first else last) }
            val p = Providers.of(profile(ProviderKind.GEMINI), Secret(sampleKey("api")), t) as ToolChat
            var invoked = 0
            assertIs<Outcome.Success<*>>(p.chatWithTools(request, tools, Cancel(), {}) { invoked++; assertEquals(JsonObject.of(), it.input); ToolResult("файл") })
            assertEquals(1, invoked)
            assertTrue(!t.bodyOf().contains("gemini-"))
        }
    }

    @Test fun geminiKeepsImageInTheOriginalMessageDuringToolRounds() {
        var round = 0
        val first = """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"read_file","args":{}},"thoughtSignature":"signed"}]},"finishReason":"STOP"}]}"""
        val last = """{"candidates":[{"content":{"role":"model","parts":[{"text":"Готово"}]},"finishReason":"STOP"}]}"""
        val t = FakeTransport { FakeReply(200, if (round++ == 0) first else last) }
        val provider = Providers.of(profile(ProviderKind.GEMINI), Secret(sampleKey("api")), t) as ToolChat
        val image = sampleChatImage(5000)
        val visual = request.copy(model = "gemini-4-carbon", image = image, inputBudget = ContextInputBudget(2000, 2000))
        val result = provider.chatWithTools(visual, tools, Cancel(), {}) { ToolResult("содержимое файла") }
        assertEquals("Готово", result.valueOrNull()?.text)
        assertEquals(2, t.calls.size)
        val histories = t.calls.map { JsonParser().parse(t.bodyOf(it)).valueOrNull().obj()?.get("contents").arr() }
        assertEquals(histories[0].single(), histories[1].first())
        assertTrue(image.base64 in t.bodyOf(t.calls[1]))
        assertTrue("thoughtSignature" in t.bodyOf(t.calls[1]))
        assertTrue("содержимое файла" in t.bodyOf(t.calls[1]))
    }

    @Test fun geminiKeepsThePdfAndUsesThePageBudgetInToolRounds() {
        val pdf = sampleChatPdf()
        val account = profile(ProviderKind.GEMINI)
        assertEquals(1680L, ApiChatOptions.estimatedAttachmentTokens(account, "gemini-4-carbon", null, pdf))
        assertEquals(774L, ApiChatOptions.estimatedAttachmentTokens(account, "models/gemini-2.5-flash-lite", null, pdf))
        val first = """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"read_file","args":{}},"thoughtSignature":"signed"}]},"finishReason":"STOP"}]}"""
        val last = """{"candidates":[{"content":{"role":"model","parts":[{"text":"Готово"}]},"finishReason":"STOP"}]}"""
        var round = 0
        val t = FakeTransport { FakeReply(200, if (round++ == 0) first else last) }
        val p = Providers.of(account, Secret(sampleKey("api")), t) as ToolChat
        val visual = request.copy(model = "gemini-4-carbon", pdf = pdf, inputBudget = ContextInputBudget(2000, 3000))
        assertEquals("Готово", p.chatWithTools(visual, tools, Cancel(), {}) { ToolResult("результат") }.valueOrNull()?.text)
        val histories = t.calls.map { JsonParser().parse(t.bodyOf(it)).valueOrNull().obj()?.get("contents").arr() }
        assertEquals(2, histories.size)
        assertEquals(histories.first().single(), histories.last().first())
        assertTrue(pdf.base64 in t.bodyOf(t.calls[1]))
        assertTrue("результат" in t.bodyOf(t.calls[1]))
        val restricted = visual.copy(inputBudget = ContextInputBudget(2000, 1680))
        val failure = p.chatWithTools(restricted, tools, Cancel(), {}) { error("Бюджет закончился") }
        assertEquals(com.dpsmpx.dpai.core.diagnostics.DiagCode.CONTEXT_BUDGET_EXCEEDED, failure.errors.single().code)
        assertEquals(2, t.calls.size)
    }
}

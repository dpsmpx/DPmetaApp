package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.contexts.ContextBinding
import com.dpsmpx.dpai.contexts.ContextPacket
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.ContextSource
import com.dpsmpx.dpai.contexts.SourceLevel
import com.dpsmpx.dpai.contexts.TokenEstimate
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.security.Sensitivity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ContextReuseTest {
    private val scope = "a".repeat(64)
    private val goal = "Цель проекта\n" + "Проверить «ёж» и 🗂.\n".repeat(300)
    private val query = "Новый запрос\n" + "Сохрани \"кавычки\".\n".repeat(200)
    private val conversation = Conversation(
        IdKinds.CORRELATION.parse("cor_01J9ZQ3K8M7N6P5R4S3T2V1W0X").valueOrNull()!!,
        IdKinds.ACCOUNT.parse("acc_01J9ZQ3K8M7N6P5R4S3T2V1W0X").valueOrNull()!!, "Чат",
        listOf(ChatEntry(ChatRole.USER, "чужая цель", contextScope = "b".repeat(64)),
            ChatEntry(ChatRole.USER, goal, contextScope = scope),
            ChatEntry(ChatRole.ASSISTANT, "промежуточный ответ", contextScope = scope),
            ChatEntry(ChatRole.USER, query)))
    private val args = JsonObject.of("path" to JsonString("file.kt"))
    private val content = "val i = 42\n".repeat(600)
    private val digest = Hashing.sha256(content).hex
    private val page = """{"complete":false,"content":${CanonicalJson.write(JsonString(content))},"nextOffset":${content.length},"offset":0,"sha256":"$digest"}"""
    private val tools = listOf(ToolSpec("read_file", "Прочитать файл", JsonObject.of()))

    @Test fun requiredMessagesAreVerbatimAndScopeBoundEvenWithOneHistorySlot() {
        val request = conversation.projectRequest(scope, false, 1, query)
        assertEquals(listOf(goal, query), request.required)
        val history = conversation.projectContext(scope, emptyMap(), false, 1, 20000, 20000).valueOrNull()!!
        assertEquals(request.required, history.messages.map { it.text })
        assertTrue(history.messages.all { it.role == ChatRole.USER })
        assertTrue(request.objective.length < 200)
        val changed = conversation.plus(ChatEntry(ChatRole.USER, query + "!"))
        assertNotEquals(request.objective, changed.projectRequest(scope, false, 1, query + "!").objective)
        assertEquals(DiagCode.CONTEXT_BUDGET_EXCEEDED,
            conversation.projectContext(scope, emptyMap(), false, 1, 6000, 20000).errors.single().code)
        assertEquals(listOf(query), conversation.projectRequest(scope, false, 0, query).required)
        assertEquals(listOf(query), conversation.projectRequest("other", false, 10, query).required)
    }

    @Test fun shortMessagesAndMissingOrRevocableHistoryDoNotAcquireReferences() {
        val first = ChatEntry(ChatRole.USER, goal, contextSources = mapOf("a" to digest), contextScope = scope)
        val chat = conversation.copy(entries = listOf(first, ChatEntry(ChatRole.USER, query)))
        assertTrue(goal in chat.projectRequest(scope, false, 1, query).objective)
        assertTrue(goal in conversation.projectRequest(scope, false, 1, "другой текст").objective)
        assertEquals("Да", conversation.plus(ChatEntry(ChatRole.USER, "Да")).projectRequest(scope, false, 0, "Да").objective)
        val legacy = chat.copy(entries = listOf(ChatEntry(ChatRole.USER, goal), ChatEntry(ChatRole.USER, query)))
        assertEquals(listOf(query), legacy.projectRequest(scope, false, 1, query).required)
        assertEquals(listOf(goal, query), legacy.projectRequest(scope, true, 1, query).required)
    }

    private fun packet(objective: String): String {
        val project = IdKinds.PROJECT.parse("prj_01J9ZQ3K8M7N6P5R4S3T2V1W0X").valueOrNull()!!
        val profile = ContextProfile()
        val binding = ContextBinding(project, "local", "chat:${conversation.id.value}", profile.revision)
        return ContextPacket.build(binding, profile, listOf(
            ContextSource("request:objective", SourceLevel.TASK, project, Sensitivity.INTERNAL, Origin.USER, objective),
            ContextSource("rule", SourceLevel.PROJECT, project, Sensitivity.INTERNAL, Origin.REPOSITORY, "Правило проекта")
        ), emptyList()).valueOrNull()!!.render()
    }

    /** Одинаковые вызовы и ответы. Считаем оценку сериализованных тел всех трёх раундов. */
    @Test fun repeatedReadsSaveInputWithoutSkippingExecutionOrLosingMetadata() {
        fun run(compact: Boolean): List<String> {
            var n = 0
            val transport = FakeTransport {
                val id = ++n
                val message = if (id == 3) """{"role":"assistant","content":"OK"}""" else
                    """{"role":"assistant","tool_calls":[{"id":"id-$id","type":"function","function":{"name":"read_file","arguments":"{\"path\":\"file.kt\"}"}}]}"""
                FakeReply(200, """{"choices":[{"message":$message,"finish_reason":"${if (id == 3) "stop" else "tool_calls"}"}]}""")
            }
            val account = profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", "model")
            val provider = Providers.of(account, null, transport) as ToolChat
            val objective = if (compact) conversation.projectRequest(scope, false, 1, query).objective
                else "Исходная цель человека:\n$goal\nТекущий запрос:\n$query"
            val history = conversation.projectContext(scope, emptyMap(), false, 1, 20000, 20000).valueOrNull()!!
            val request = ChatRequest(account.model, history.messages, packet(objective))
            val calls = mutableListOf<String>()
            val answer = provider.chatWithTools(request, tools, Cancel(), {}) {
                calls += it.id
                ToolResult(page, keep = !compact)
            }
            assertEquals("OK", answer.valueOrNull()?.text, answer.errors.toString())
            assertEquals(listOf("id-1", "id-2"), calls)
            return transport.calls.map(transport::bodyOf)
        }
        val baseline = run(false)
        val reduced = run(true)
        for (body in reduced) {
            assertTrue("Правило проекта" in body && "чужая цель" !in body)
            for (text in listOf(goal, query)) assertEquals(1, body.split(CanonicalJson.write(JsonString(text))).size - 1)
        }
        val last = reduced.last()
        assertTrue("id-1" in last && "id-2" in last && "reusedContent" in last)
        assertEquals(2, last.split(digest).size - 1)
        assertEquals(600, last.split("val i = 42").size - 1)
        val before = baseline.map(TokenEstimate::of)
        val after = reduced.map(TokenEstimate::of)
        assertTrue(after.sum() * 3 < before.sum() * 2, "$before → $after")
    }

    @Test fun evictionPromotesAPageAndNeverLinksToAnExcerpt() {
        val sent = SentResults { values -> JsonString(values.single().second.text) }
        val messages = mutableListOf<JsonValue>()
        val read = listOf(ToolCall("id", "read_file", args) to ToolResult(page))
        repeat(3) { sent.add(messages, read) }
        assertEquals(JsonString(page), messages.first())
        assertTrue(messages.drop(1).all { "reusedContent" in (it as JsonString).value })
        repeat(2) { i ->
            assertTrue(sent.shrink(messages))
            assertEquals(JsonString(page), messages[i + 1])
        }
        assertTrue(!sent.circles(read))
        assertTrue(sent.shrink(messages))
        assertTrue(messages.none { "reusedContent" in (it as JsonString).value || digest in it.value })
        sent.add(messages, read)
        assertEquals(JsonString(page), messages.last())
    }

    @Test fun changedDataArgumentsCommandsErrorsAndExcerptsAreNeverReused() {
        val call = ToolCall("id", "read_file", args)
        val result = ToolResult(page)
        for ((other, value) in listOf(
            call.copy(input = JsonObject.of("path" to JsonString("other"))) to result,
            call.copy(input = JsonObject.of("path" to JsonString("file.kt"), "offset" to JsonString("0"))) to result,
            call to ToolResult(page.replace(digest, "f".repeat(64))),
            call to ToolResult(page.replace("i = 42", "i = 43")),
            call.copy(name = "run_command") to result,
            call to result.copy(keep = true), call to result.copy(isError = true),
            call to result.excerpt(3000))) {
            val messages = mutableListOf<JsonValue>()
            val sent = SentResults { JsonString(it.single().second.text) }
            sent.add(messages, listOf(call to result))
            sent.add(messages, listOf(other to value))
            assertEquals(JsonString(value.text), messages.last())
        }
    }

    @Test fun repeatedPagesInABatchKeepCallOrderAndNeverCrossTurns() {
        val batch = listOf("a", "b").map { ToolCall(it, "read_file", args) to ToolResult(page) }
        repeat(2) {
            val messages = mutableListOf<JsonValue>()
            val sent = SentResults { values ->
                assertEquals(listOf("a", "b"), values.map { it.first.id })
                assertEquals(page, values.first().second.text)
                val repeat = values.last().second.text
                assertTrue("reusedContent" in repeat && "val i" !in repeat)
                assertTrue("\"complete\":false" in repeat && "\"nextOffset\":${content.length}" in repeat)
                JsonString(repeat)
            }
            sent.add(messages, batch)
            assertEquals(1, messages.size)
        }
    }

    @Test fun geminiKeepsIdsAndSignaturesWhenRefreshForcesEviction() {
        var requests = 0
        val transport = FakeTransport {
            val n = ++requests
            val part = if (n == 3) """{"text":"OK"}""" else
                """{"functionCall":{"id":"real-$n","name":"read_file","args":{"path":"file.kt"}},"thoughtSignature":"sig-$n"}"""
            FakeReply(200, """{"candidates":[{"content":{"role":"model","parts":[$part]},"finishReason":"STOP"}]}""")
        }
        val model = Providers.of(profile(ProviderKind.GEMINI), Secret(sampleKey("api")), transport) as ToolChat
        val messages = listOf(ChatMessage(ChatRole.USER, "Проверь"))
        val request = ChatRequest("gemini-3-flash-preview", messages,
            inputBudget = ContextInputBudget(18000, 18000), refreshContext = {
                Outcome.success(if (requests == 2) ChatContextUpdate(messages, "x".repeat(13000)) else null)
            })
        var executions = 0
        val answer = model.chatWithTools(request, tools, Cancel(), {}) { executions++; ToolResult(page) }
        assertEquals("OK", answer.valueOrNull()?.text, answer.errors.toString())
        assertEquals(2, executions)
        val body = transport.bodyOf()
        for (i in 1..2) {
            assertEquals(2, body.split("real-$i").size - 1)
            assertTrue("sig-$i" in body)
        }
        assertTrue("неполный вывод" in body && "reusedContent" !in body && digest !in body)
    }
}

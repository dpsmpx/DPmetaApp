package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Gemini по ключу (D-98): ключ — заголовком, не в адресе; рассуждения — не в тексте ответа. */
class GeminiProviderTest {
    private val keyText = sampleKey("AIza")
    private val key = Secret(keyText)
    private fun provider(t: Transport) = Providers.of(profile(ProviderKind.GEMINI), key, t)

    private val request = ChatRequest(
        "gemini-x-flash",
        listOf(ChatMessage(ChatRole.USER, "Привет"), ChatMessage(ChatRole.ASSISTANT, "Здравствуйте"), ChatMessage(ChatRole.USER, "Ещё")),
        system = "Коротко",
        maxOutputTokens = 256,
    )

    private val stream = sse(
        null to """{"candidates":[{"content":{"parts":[{"text":"думаю","thought":true}],"role":"model"}}]}""",
        null to """{"candidates":[{"content":{"parts":[{"text":"При"}],"role":"model"}}]}""",
        null to """{"candidates":[{"content":{"parts":[{"text":"вет"}],"role":"model"},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":9,"candidatesTokenCount":2,"totalTokenCount":11}}""",
    )

    @Test
    fun chat() {
        val t = FakeTransport { FakeReply(200, stream) }
        val reply = provider(t).chat(request, Cancel()) {}.valueOrNull()!!
        assertEquals("Привет", reply.text)
        assertEquals(StopKind.END, reply.stop)
        assertEquals(Measure.observed(9L), reply.usage.input)
        assertEquals(Measure.observed(2L), reply.usage.output)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-x-flash:streamGenerateContent?alt=sse", t.last.url.toString())
        assertEquals("x-goog-api-key", t.last.secret!!.name)
        assertFalse(keyText in t.last.url.toString() || keyText in t.bodyOf())
        assertEquals(
            """{"contents":[{"parts":[{"text":"Привет"}],"role":"user"},{"parts":[{"text":"Здравствуйте"}],"role":"model"},{"parts":[{"text":"Ещё"}],"role":"user"}],""" +
                """"generationConfig":{"maxOutputTokens":256},"systemInstruction":{"parts":[{"text":"Коротко"}]}}""",
            t.bodyOf(),
        )
    }

    @Test
    fun effortUsesGeminiThinkingLevelWithTheExistingOutputLimit() {
        val t = FakeTransport { FakeReply(200, stream) }
        val account = profile(ProviderKind.GEMINI, model = "gemini-3.1-pro-preview")
        val model = "models/gemini-3-flash-preview"
        val selected = ApiChatOptions.select(account, model, "minimal").valueOrNull()!!
        provider(t).chat(request.copy(model = selected.model, effort = selected.effort), Cancel()) {}.valueOrNull()!!
        assertTrue("\"generationConfig\":{\"maxOutputTokens\":256,\"thinkingConfig\":{\"thinkingLevel\":\"MINIMAL\"}}" in t.bodyOf())

        assertIs<Outcome.Failure>(ApiChatOptions.select(account, null, "minimal"))
        assertIs<Outcome.Failure>(provider(t).chat(request.copy(model = "gemini-2.5-flash", effort = "low"), Cancel()) {})
        assertEquals(1, t.calls.size)
    }

    @Test
    fun gemini25UsesThinkingBudgetAndKeepsSpaceForTheReply() {
        val t = FakeTransport { FakeReply(200, stream) }
        val pro = profile(ProviderKind.GEMINI, model = "gemini-2.5-pro", max = 4096)
        val flash = profile(ProviderKind.GEMINI, model = "gemini-2.5-flash-lite", max = 2048)
        assertEquals(listOf("low"), ApiChatOptions.efforts(pro, pro.model))
        assertEquals(listOf("none", "low"), ApiChatOptions.efforts(flash, flash.model))
        assertIs<Outcome.Failure>(ApiChatOptions.select(pro, null, "none"))
        assertIs<Outcome.Failure>(ApiChatOptions.select(pro, null, "medium"))

        provider(t).chat(request.copy(model = "models/gemini-2.5-pro", maxOutputTokens = 32_768, effort = "high"), Cancel()) {}.valueOrNull()!!
        assertTrue("\"generationConfig\":{\"maxOutputTokens\":32768,\"thinkingConfig\":{\"thinkingBudget\":16384}}" in t.bodyOf())
        provider(t).chat(request.copy(model = flash.model, effort = "none"), Cancel()) {}.valueOrNull()!!
        assertTrue("\"thinkingConfig\":{\"thinkingBudget\":0}" in t.bodyOf())
        assertFalse("thinkingLevel" in t.bodyOf())
        provider(t).chat(request.copy(model = flash.model), Cancel()) {}.valueOrNull()!!
        assertFalse("thinkingConfig" in t.bodyOf())
    }

    @Test
    fun safetyAndBlockedPrompt() {
        val safety = stream.replace("\"STOP\"", "\"SAFETY\"")
        assertEquals(StopKind.REFUSAL, provider(FakeTransport { FakeReply(200, safety) }).chat(request, Cancel()) {}.valueOrNull()!!.stop)
        val blocked = sse(null to """{"promptFeedback":{"blockReason":"PROHIBITED_CONTENT"},"usageMetadata":{"promptTokenCount":4}}""")
        val r = provider(FakeTransport { FakeReply(200, blocked) }).chat(request, Cancel()) {}.valueOrNull()!!
        assertEquals(StopKind.REFUSAL, r.stop)
        assertEquals("", r.text)
    }

    @Test
    fun badModelNameNeverSent() {
        val t = FakeTransport { FakeReply(200, stream) }
        for (m in listOf("a/b", "x:generateContent", "")) {
            val r = provider(t).chat(request.copy(model = m), Cancel()) {}
            assertEquals(DiagCode.PROVIDER_REQUEST_REJECTED, assertIs<Outcome.Failure>(r).errors.single().code)
        }
        assertTrue(t.calls.isEmpty())
        provider(t).chat(request.copy(model = "models/gemini-x-flash"), Cancel()) {}
        assertTrue(t.last.url.toString().contains("/models/gemini-x-flash:streamGenerateContent"))
    }

    @Test
    fun modelsOnlyForGeneration() {
        val t = FakeTransport { call ->
            if ("pageToken" in call.url.toString()) {
                FakeReply(200, """{"models":[{"name":"models/gemini-b","supportedGenerationMethods":["generateContent","countTokens"]}]}""")
            } else {
                FakeReply(
                    200,
                    """
                    {
                      "models": [
                        {"name": "models/gemini-a", "displayName": "Gemini A", "outputTokenLimit": 65536, "supportedGenerationMethods": ["generateContent"]},
                        {"name": "models/embedding-x", "supportedGenerationMethods": ["embedContent"]}
                      ],
                      "nextPageToken": "p2"
                    }
                    """.trimIndent(),
                )
            }
        }
        val models = provider(t).models().valueOrNull()!!
        assertEquals(listOf(ModelInfo("gemini-a", "Gemini A", 65536), ModelInfo("gemini-b")), models)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000", t.calls[0].url.toString())
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000&pageToken=p2", t.calls[1].url.toString())
    }

    @Test
    fun errorStatus() {
        val body = """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}"""
        val e = assertIs<Outcome.Failure>(provider(FakeTransport { FakeReply(400, body) }).models()).errors.single()
        assertEquals(DiagCode.PROVIDER_REQUEST_REJECTED, e.code)
        assertTrue("API key not valid" in e.message)
        val inStream = sse(null to """{"error":{"code":429,"message":"Quota exceeded","status":"RESOURCE_EXHAUSTED"}}""")
        assertEquals(DiagCode.PROVIDER_RATE_LIMITED, assertIs<Outcome.Failure>(provider(FakeTransport { FakeReply(200, inStream) }).chat(request, Cancel()) {}).errors.single().code)
    }
}

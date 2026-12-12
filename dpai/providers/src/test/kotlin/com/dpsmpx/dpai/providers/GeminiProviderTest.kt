package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.media.Heif
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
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
    fun imageInStreamingChatIsBoundToTheLastUserMessage() {
        val image = sampleChatImage(bytes = 5000)
        val t = FakeTransport { FakeReply(200, stream) }
        val p = provider(t)
        val visual = request.copy(model = "models/gemini-4-hydrogen", image = image,
            inputBudget = ContextInputBudget(2000, 2000))
        assertIs<Outcome.Success<ChatReply>>(p.chat(visual, Cancel()) {})
        val contents = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("contents").arr()
        assertEquals(3, contents.size)
        assertEquals(listOf("Привет", "Здравствуйте"), contents.take(2).map {
            it.obj()?.get("parts").arr().single().obj()?.get("text").str()
        })
        val parts = contents.last().obj()?.get("parts").arr()
        assertEquals("Ещё", parts[0].obj()?.get("text").str())
        val media = parts[1].obj()?.get("inlineData").obj()
        assertEquals(image.mediaType, media?.get("mimeType").str())
        assertEquals(image.base64, media?.get("data").str())
        assertTrue(image.name !in t.bodyOf())

        assertIs<Outcome.Success<ChatReply>>(p.chat(visual.copy(image = null), Cancel()) {})
        assertFalse("inlineData" in t.bodyOf())
    }

    @Test
    fun staticHeifUsesItsOwnMimeAndOnlyOfficialGeminiSupportsIt() {
        val images = Heif.mediaTypes.map { type ->
            ChatImage.fromBytes("photo.${type.substringAfter('/')}", type, 16, 16, sampleHeifBytes(type)).valueOrNull()!!
        }
        val model = "gemini-2.5-flash-lite"
        val account = profile(ProviderKind.GEMINI, model = model)
        val t = FakeTransport { FakeReply(200, stream) }
        val visual = request.copy(model = model, image = images.first(), additionalImages = images.drop(1))
        assertEquals(2 * 258L, ApiChatOptions.estimatedAttachmentTokens(account, visual))
        assertIs<Outcome.Success<ChatReply>>(provider(t).chat(visual, Cancel()) {})
        val contents = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("contents").arr()
        val parts = contents.last().obj()?.get("parts").arr().drop(1)
        val wire = parts.map { it.obj()?.get("inlineData").obj() }
        assertEquals(images.map { it.mediaType to it.base64 }, wire.map { it?.get("mimeType").str() to it?.get("data").str() })

        val otherProfiles = listOf(
            profile(ProviderKind.ANTHROPIC, model = "claude-sonnet-5-5"),
            profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1", "gpt-5.5"),
            profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.x.ai/v1", "grok-4.7"),
        )
        for (image in images) {
            assertNull(ApiChatOptions.imageFailure(account, model, image))
            for (other in otherProfiles) {
                assertTrue(ApiChatOptions.supportsImage(other, other.model))
                assertIs<Outcome.Failure>(ApiChatOptions.imageFailure(other, other.model, image))
            }
        }
    }

    @Test
    fun imageBudgetAndModelCompatibilityAreCheckedBeforeSending() {
        val image = sampleChatImage(width = 960, height = 540)
        val account = profile(ProviderKind.GEMINI)
        assertEquals(6 * 258L, ApiChatOptions.estimatedImageTokens(account, "models/gemini-2.5-flash-lite", image))
        assertEquals(258L, ApiChatOptions.estimatedImageTokens(account, "gemini-2.5-flash-lite", sampleChatImage()))
        assertEquals(1120L, ApiChatOptions.estimatedImageTokens(account, "gemini-4-neon", image))
        val t = FakeTransport { error("Запрос со вложением должен быть отклонён до транспорта") }
        val p = provider(t)
        val unsupported = p.chat(request.copy(model = "gemini-3.8-live", image = image), Cancel()) {}
        assertEquals(DiagCode.UNSUPPORTED, unsupported.errors.single().code)
        val overBudget = p.chat(request.copy(model = "gemini-4-neon", image = image,
            inputBudget = ContextInputBudget(2000, 1120)), Cancel()) {}
        assertEquals(DiagCode.CONTEXT_BUDGET_EXCEEDED, overBudget.errors.single().code)
        assertTrue(t.calls.isEmpty())
    }

    @Test
    fun multipleAttachmentsStayInLatestGeminiMessage() {
        val t = FakeTransport { FakeReply(200, stream) }
        val visual = request.copy(model = "gemini-3.8-flash", image = sampleChatImage(), pdf = sampleChatPdf(2),
            additionalImages = listOf(sampleChatImage(bytes = 10)), additionalPdfs = listOf(sampleChatPdf(3)))
        assertIs<Outcome.Success<*>>(provider(t).chat(visual, Cancel()) {})
        val messages = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("contents").arr()
        val parts = messages.last().obj()?.get("parts").arr()
        assertEquals(5, parts.size)
        assertEquals(listOf("application/pdf", "application/pdf", null, "image/png", "image/png"),
            parts.map { it.obj()?.get("inlineData").obj()?.get("mimeType").str() })
        assertEquals(1, messages.first().obj()?.get("parts").arr().size)
    }

    @Test
    fun pdfAndImageAreInTheLatestGeminiUserMessageOnly() {
        val imageSize = 5000
        val revision = "ab".repeat(32)
        val image = sampleChatImage(imageSize).fromProject(revision)
        val pdfSize = ApiChatOptions.MAX_BINARY_BYTES.toInt() - imageSize
        val bytes = "%PDF-1.7".toByteArray().copyOf(pdfSize)
        val pdf = ChatPdf.fromBytes("report.pdf", 1, bytes).valueOrNull()!!.fromProject(revision)
        val t = FakeTransport { FakeReply(200, stream) }
        val p = provider(t)
        val visual = request.copy(model = "models/gemini-4-hydrogen", pdf = pdf, image = image,
            inputBudget = ContextInputBudget(2000, 4000))
        assertIs<Outcome.Success<ChatReply>>(p.chat(visual, Cancel()) {})
        val contents = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("contents").arr()
        assertEquals(listOf("Привет", "Здравствуйте"), contents.dropLast(1).map {
            it.obj()?.get("parts").arr().single().obj()?.get("text").str()
        })
        val parts = contents.last().obj()?.get("parts").arr()
        val document = parts.first().obj()?.get("inlineData").obj()
        assertEquals(ChatPdf.MEDIA_TYPE, document?.get("mimeType").str())
        assertEquals(pdf.base64, document?.get("data").str())
        assertEquals("Ещё", parts[1].obj()?.get("text").str())
        assertEquals("image/png", parts[2].obj()?.get("inlineData").obj()?.get("mimeType").str())
        assertFalse(pdf.name in t.bodyOf())
        assertFalse(revision in t.bodyOf())
        assertEquals(image.base64, parts[2].obj()?.get("inlineData").obj()?.get("data").str())

        val excess = ChatPdf.fromBytes(pdf.name, pdf.pages, bytes.copyOf(pdfSize + 1)).valueOrNull()!!
        assertEquals(DiagCode.VALUE_INVALID, p.chat(visual.copy(pdf = excess), Cancel()) {}.errors.single().code)
        assertEquals(1, t.calls.size)

        assertIs<Outcome.Success<ChatReply>>(p.chat(visual.copy(image = null, pdf = null), Cancel()) {})
        assertFalse("inlineData" in t.bodyOf())
    }

    @Test
    fun invalidPdfAndUnsupportedDestinationsNeverReachTheNetwork() {
        val pdf = sampleChatPdf()
        assertIs<Outcome.Failure>(ChatPdf.fromBytes("large.pdf", ChatPdf.MAX_PAGES + 1, "%PDF-1.7".toByteArray()))
        assertIs<Outcome.Failure>(ChatPdf.fromBytes("wrong.pdf", 1, "Not a PDF".toByteArray()))
        assertIs<Outcome.Failure>(ChatPdf.fromBase64("wrong.pdf", 1, "broken base64"))
        val oversized = "%PDF-1.7".toByteArray().copyOf(ApiChatOptions.MAX_BINARY_BYTES.toInt() + 1)
        assertIs<Outcome.Failure>(ChatPdf.fromBytes("large.pdf", 1, oversized))
        assertIs<Outcome.Failure>(ChatPdf.fromBase64("large.pdf", 1, Base64.getEncoder().encodeToString(oversized)))
        val t = FakeTransport { error("PDF не должен попасть в сеть") }
        val visual = request.copy(model = "gemini-3.8-live", pdf = pdf)
        assertEquals(DiagCode.UNSUPPORTED, provider(t).chat(visual, Cancel()) {}.errors.single().code)
        val compatible = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.x.ai/v1"), key, t)
        assertEquals(DiagCode.UNSUPPORTED, compatible.chat(visual.copy(model = "grok-4.7"), Cancel()) {}.errors.single().code)
        assertTrue(t.calls.isEmpty())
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
    fun redirectedAliasesRequireExplicitSelectionBeforeAnyRequest() {
        val t = FakeTransport { FakeReply(200, stream) }
        val p = GeminiProvider(profile(ProviderKind.GEMINI), key, t)
        for ((alias, replacement) in mapOf("models/gemini-2.5-pro" to "gemini-3.8-flash", "gemini-2.5-flash" to "gemini-3.5-flash-lite")) {
            val saved = profile(ProviderKind.GEMINI, model = alias)
            assertEquals(replacement, ApiChatOptions.replacementModel(saved, alias))
            val old = request.copy(model = alias, effort = "low")
            val tool = ToolSpec("read_file", "Read", JsonObject.of())
            for (outcome in listOf(
                ApiChatOptions.select(saved, null, null),
                p.chat(old, Cancel()) {},
                p.chatWithTools(old, listOf(tool), Cancel(), {}) { error("alias cannot start tools") },
            )) {
                val error = assertIs<Outcome.Failure>(outcome).errors.single()
                assertEquals(DiagCode.PROVIDER_REQUEST_REJECTED, error.code)
                assertTrue(replacement in error.message)
            }
            assertEquals(alias, saved.model)
            assertEquals(listOf("low", "medium", "high"),
                ApiChatOptions.efforts(saved, replacement).filterNot { it == "minimal" })
        }
        assertTrue(t.calls.isEmpty())
        val saved = profile(ProviderKind.GEMINI, model = "gemini-2.5-pro")
        val selected = ApiChatOptions.select(saved, "gemini-3.8-flash", "high").valueOrNull()!!
        p.chat(request.copy(model = selected.model, effort = selected.effort), Cancel()) {}.valueOrNull()!!
        assertTrue(t.last.url.toString().contains("/models/gemini-3.8-flash:streamGenerateContent"))
        assertTrue("\"thinkingLevel\":\"HIGH\"" in t.bodyOf())
    }

    @Test
    fun gemini25FlashLiteUsesThinkingBudgetAndKeepsSpaceForTheReply() {
        val t = FakeTransport { FakeReply(200, stream) }
        val flash = profile(ProviderKind.GEMINI, model = "gemini-2.5-flash-lite", max = 2048)
        assertEquals(listOf("none", "low"), ApiChatOptions.efforts(flash, flash.model))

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

internal fun sampleChatPdf(pages: Int = 3): ChatPdf =
    ChatPdf.fromBytes("report.pdf", pages, "%PDF-1.7".toByteArray().copyOf(5000)).valueOrNull()!!

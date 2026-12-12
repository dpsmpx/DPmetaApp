package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** OpenAI-совместимый провайдер (D-98): `models` и `chat/completions` потоком; свой сервер — без ключа. */
class OpenAiCompatibleProviderTest {
    private val keyText = sampleKey("sk-proj")
    private val request = ChatRequest("gpt-x", listOf(ChatMessage(ChatRole.USER, "Привет")), system = "Коротко")

    private val stream = sse(
        null to """{"id":"c1","choices":[{"index":0,"delta":{"role":"assistant","content":""}}]}""",
        null to """{"id":"c1","choices":[{"index":0,"delta":{"content":"При"}}]}""",
        null to """{"id":"c1","choices":[{"index":0,"delta":{"content":"вет"},"finish_reason":null}]}""",
        null to """{"id":"c1","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""",
        null to """{"id":"c1","choices":[],"usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15}}""",
        null to "[DONE]",
    )

    private fun grokStream(usage: String) = sse(
        "response.output_text.delta" to """{"type":"response.output_text.delta","delta":"При"}""",
        "response.output_text.delta" to """{"type":"response.output_text.delta","delta":"вет"}""",
        "response.completed" to """{"type":"response.completed","response":{"status":"completed","usage":$usage}}""",
    )

    @Test
    fun chatOpenAi() {
        val t = FakeTransport { FakeReply(200, stream) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1/"), Secret(keyText), t)
        val pieces = mutableListOf<String>()
        val reply = p.chat(request.copy(maxOutputTokens = 1000), Cancel()) { pieces += it }.valueOrNull()!!
        assertEquals(listOf("При", "вет"), pieces)
        assertEquals("Привет", reply.text)
        assertEquals(StopKind.END, reply.stop)
        assertEquals(Measure.observed(12L), reply.usage.input)
        assertEquals(Measure.observed(3L), reply.usage.output)
        assertEquals("https://api.openai.com/v1/chat/completions", t.last.url.toString())
        assertEquals("Authorization", t.last.secret!!.name)
        assertEquals("Bearer ", t.last.secret!!.prefix)
        assertEquals(
            """{"max_completion_tokens":1000,"messages":[{"content":"Коротко","role":"system"},{"content":"Привет","role":"user"}],"model":"gpt-x","stream":true,"stream_options":{"include_usage":true}}""",
            t.bodyOf(),
        )
        assertFalse(keyText in t.bodyOf() || keyText in t.last.url.toString())
    }

    @Test
    fun openAiChatCompletionsBindsTheImageToTheLatestUserMessage() {
        val image = sampleChatImage(bytes = 5000)
        val t = FakeTransport { FakeReply(200, stream) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.OPENAI_BASE_URL), Secret(keyText), t)
        val messages = request.messages + listOf(ChatMessage(ChatRole.ASSISTANT, "Здравствуйте"), ChatMessage(ChatRole.USER, "Посмотри"))
        val visual = request.copy(model = "gpt-5.4-2026-03-05", messages = messages, image = image,
            inputBudget = ContextInputBudget(2000, 2000))
        assertIs<Outcome.Success<ChatReply>>(p.chat(visual, Cancel()) {})
        val content = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("messages").arr()
        assertEquals(listOf("Коротко", "Привет", "Здравствуйте"), content.dropLast(1).map { it.obj()?.get("content").str() })
        val parts = content.last().obj()?.get("content").arr()
        assertEquals("Посмотри", parts[0].obj()?.get("text").str())
        assertEquals("text", parts[0].obj()?.get("type").str())
        assertEquals("image_url", parts[1].obj()?.get("type").str())
        val media = parts[1].obj()?.get("image_url").obj()
        assertEquals("high", media?.get("detail").str())
        assertEquals("data:${image.mediaType};base64,${image.base64}", media?.get("url").str())
        assertFalse(image.name in t.bodyOf())

        assertIs<Outcome.Success<ChatReply>>(p.chat(visual.copy(image = null), Cancel()) {})
        assertFalse("image_url" in t.bodyOf())
    }

    @Test
    fun openAiChatCompletionsSendsPdfInAFilePartAlongsideAnImage() {
        val pdf = sampleChatPdf(pages = 1)
        val image = sampleChatImage()
        val t = FakeTransport { FakeReply(200, stream) }
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.OPENAI_BASE_URL, "gpt-5.4-2026-03-05")
        val p = Providers.of(account, Secret(keyText), t)
        val visual = request.copy(model = account.model, pdf = pdf, image = image,
            inputBudget = ContextInputBudget(2000, 8000))
        assertIs<Outcome.Success<ChatReply>>(p.chat(visual, Cancel()) {})
        assertEquals("${ApiPresets.OPENAI_BASE_URL}/chat/completions", t.last.url.toString())
        val found = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("messages").arr()
        assertEquals("Коротко", found.first().obj()?.get("content").str())
        val parts = found.last().obj()?.get("content").arr()
        assertEquals(listOf("file", "text", "image_url"), parts.map { it.obj()?.get("type").str() })
        val file = parts.first().obj()?.get("file").obj()!!
        assertEquals(setOf("file_data", "filename"), file.fields.keys)
        assertEquals("data:application/pdf;base64,${pdf.base64}", file["file_data"].str())
        assertEquals("document.pdf", file["filename"].str())
        assertFalse(pdf.name in t.bodyOf())
        assertIs<Outcome.Success<ChatReply>>(p.chat(visual.copy(pdf = null, image = null), Cancel()) {})
        assertFalse(pdf.base64 in t.bodyOf())
    }

    @Test
    fun openAiChatCompletionsSendsStaticGifUnchanged() {
        val image = sampleChatGif()
        val t = FakeTransport { FakeReply(200, stream) }
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.OPENAI_BASE_URL, "gpt-5.5")
        val provider = Providers.of(account, Secret(keyText), t)
        assertIs<Outcome.Success<ChatReply>>(provider.chat(request.copy(model = account.model, image = image), Cancel()) {})
        val messages = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("messages").arr()
        val part = messages.last().obj()?.get("content").arr().last().obj()?.get("image_url").obj()
        assertEquals("data:image/gif;base64,${image.base64}", part?.get("url").str())
    }

    @Test
    fun multipleAttachmentsAreBoundedAndCountedTogether() {
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.OPENAI_BASE_URL, "gpt-5.4")
        val t = FakeTransport { FakeReply(200, stream) }
        val p = Providers.of(account, Secret(keyText), t)
        val image = sampleChatImage()
        val pdf = sampleChatPdf(2)
        val visual = request.copy(model = account.model, image = image, pdf = pdf,
            additionalImages = listOf(sampleChatImage(bytes = 10)), additionalPdfs = listOf(sampleChatPdf(3)))
        val expected = visual.images.sumOf { ApiChatOptions.estimatedImageTokens(account, account.model, it) } +
            visual.pdfs.sumOf { ApiChatOptions.estimatedAttachmentTokens(account, account.model, null, it) }
        assertEquals(expected, ApiChatOptions.estimatedAttachmentTokens(account, visual))
        assertIs<Outcome.Success<*>>(p.chat(visual, Cancel()) {})
        val parts = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("messages").arr().last().obj()?.get("content").arr()
        assertEquals(listOf("file", "file", "text", "image_url", "image_url"), parts.map { it.obj()?.get("type").str() })
        assertEquals(DiagCode.CONTEXT_BUDGET_EXCEEDED, p.chat(visual.copy(inputBudget = ContextInputBudget(2000, expected)), Cancel()) {}.errors.single().code)
        val large = sampleChatImage(bytes = ChatImage.MAX_BYTES)
        for (invalid in listOf(
            visual.copy(additionalImages = listOf(image, image)),
            visual.copy(pdf = sampleChatPdf(16)),
            visual.copy(image = large, additionalImages = listOf(large)),
            visual.copy(messages = request.messages + ChatMessage(ChatRole.ASSISTANT, "ответ")),
        )) assertEquals(DiagCode.VALUE_INVALID, p.chat(invalid, Cancel()) {}.errors.single().code)
        assertEquals(1, t.calls.size)
    }

    @Test
    fun customAttachmentsUseExplicitFormatsAndCombinedBudget() {
        val base = profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", model = request.model)
        val configured = base.copy(customAttachments = com.dpsmpx.dpai.accounts.CustomAttachments(
            com.dpsmpx.dpai.accounts.ModelCapabilities.binding(base), 800, 1500))
        val image = sampleChatImage()
        val pdf = sampleChatPdf(pages = 2)
        val visual = request.copy(image = image, pdf = pdf)
        val t = FakeTransport { FakeReply(200, stream) }
        assertEquals(3800L, ApiChatOptions.estimatedAttachmentTokens(configured, request.model, image, pdf))
        assertEquals(ChatImage.basicTypes, ApiChatOptions.imageTypes(configured, request.model))
        val provider = Providers.of(configured, Secret(keyText), t)
        assertIs<Outcome.Success<*>>(provider.chat(visual.copy(inputBudget = ContextInputBudget(2000, 8000)), Cancel()) {})
        val parts = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("messages").arr().last().obj()?.get("content").arr()
        assertEquals(listOf("file", "text", "image_url"), parts.map { it.obj()?.get("type").str() })
        assertEquals("data:application/pdf;base64,${pdf.base64}", parts.first().obj()?.get("file").obj()?.get("file_data").str())
        assertFalse(pdf.name in t.bodyOf())
        assertEquals(DiagCode.CONTEXT_BUDGET_EXCEEDED, provider.chat(visual.copy(inputBudget = ContextInputBudget(2000, 3800)), Cancel()) {}.errors.single().code)
        assertEquals(DiagCode.UNSUPPORTED, provider.chat(visual.copy(model = "other"), Cancel()) {}.errors.single().code)
        for (profile in listOf(base, configured.copy(baseUrl = "https://api.mistral.ai/v1"))) {
            assertEquals(DiagCode.UNSUPPORTED, Providers.of(profile, Secret(keyText), t).chat(visual, Cancel()) {}.errors.single().code)
        }
        assertEquals(1, t.calls.size)
    }

    @Test
    fun customFormatsRequireSeparateConsentBeforeTransport() {
        val base = profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", model = request.model)
        val binding = com.dpsmpx.dpai.accounts.ModelCapabilities.binding(base)
        val webp = ChatImage.fromBase64("still.webp", ChatImage.WEBP, 16, 16,
            "UklGRjgAAABXRUJQVlA4ICwAAADQAQCdASoQABAAAUAmJaACdLoB+AADsAD+645f/NgVzXPv9/+B+XThn0AAAA==").valueOrNull()!!
        val gif = sampleChatGif()
        for ((allowed, denied) in listOf(webp to gif, gif to webp)) {
            val configured = base.copy(customAttachments = com.dpsmpx.dpai.accounts.CustomAttachments(
                binding, 800, null, webp = allowed === webp, gif = allowed === gif))
            val t = FakeTransport { FakeReply(200, stream) }
            val provider = Providers.of(configured, Secret(keyText), t)
            assertEquals(DiagCode.UNSUPPORTED, provider.chat(request.copy(image = denied), Cancel()) {}.errors.single().code)
            assertIs<Outcome.Success<*>>(provider.chat(request.copy(image = allowed), Cancel()) {})
            assertTrue("data:${allowed.mediaType};base64,${allowed.base64}" in t.bodyOf())
            assertEquals(1, t.calls.size)
        }
    }

    @Test
    fun customImageAndPdfCanBeEnabledIndependently() {
        val base = profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", model = request.model)
        val binding = com.dpsmpx.dpai.accounts.ModelCapabilities.binding(base)
        val imageOnly = base.copy(customAttachments = com.dpsmpx.dpai.accounts.CustomAttachments(binding, 800, null))
        val pdfOnly = base.copy(customAttachments = com.dpsmpx.dpai.accounts.CustomAttachments(binding, null, 1500))
        assertTrue(ApiChatOptions.supportsImage(imageOnly, request.model))
        assertFalse(ApiChatOptions.supportsPdf(imageOnly, request.model))
        assertFalse(ApiChatOptions.supportsImage(pdfOnly, request.model))
        assertTrue(ApiChatOptions.supportsPdf(pdfOnly, request.model))
        assertTrue(ApiChatOptions.imageTypes(pdfOnly, request.model).isEmpty())
    }

    @Test
    fun openAiImageBudgetAndEndpointAreCheckedBeforeTheNetwork() {
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.OPENAI_BASE_URL)
        val image = sampleChatImage(width = 1024, height = 1024)
        assertEquals(1229L, ApiChatOptions.estimatedImageTokens(account, "gpt-6-astra", image))
        val large = sampleChatImage(width = 2048, height = 2048)
        assertEquals(3000L, ApiChatOptions.estimatedImageTokens(account, "gpt-5.5", large))
        assertEquals(4916L, ApiChatOptions.estimatedImageTokens(account, "gpt-5.2", large))
        val t = FakeTransport { error("Запрос должен быть отклонён до транспорта") }
        val p = Providers.of(account, Secret(keyText), t)
        val visual = request.copy(model = "gpt-5.5", image = image)
        val overBudget = p.chat(visual.copy(inputBudget = ContextInputBudget(2000, 1229)), Cancel()) {}
        assertEquals(DiagCode.CONTEXT_BUDGET_EXCEEDED, overBudget.errors.single().code)
        val unsupported = p.chat(visual.copy(model = "gpt-5.5-pro"), Cancel()) {}
        assertEquals(DiagCode.UNSUPPORTED, unsupported.errors.single().code)
        val compatible = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.x.ai/v1"), Secret(keyText), t)
        assertEquals(DiagCode.UNSUPPORTED, compatible.chat(visual, Cancel()) {}.errors.single().code)
        assertTrue(t.calls.isEmpty())
    }

    @Test
    fun effortAppliesToKnownOpenAiModelsOnly() {
        val t = FakeTransport { FakeReply(200, stream) }
        val model = "gpt-5.4-2026-03-05"
        val official = profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1", model = model)
        val p = Providers.of(official, Secret(keyText), t)
        assertEquals(listOf("none", "low", "medium", "high", "xhigh"), ApiChatOptions.efforts(official, model))
        p.chat(request.copy(model = model, effort = "xhigh"), Cancel()) {}.valueOrNull()!!
        assertTrue("\"reasoning_effort\":\"xhigh\"" in t.bodyOf())

        val router = profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", model = model)
        assertIs<Outcome.Failure>(ApiChatOptions.select(router, null, "xhigh"))
        assertIs<Outcome.Failure>(ApiChatOptions.select(official, "gpt-5.4-chat-latest", "xhigh"))
        assertIs<Outcome.Failure>(ApiChatOptions.select(official, "gpt-6.2-sol", "none"))
        assertIs<Outcome.Failure>(Providers.of(router, Secret(keyText), t).chat(request.copy(model = model, effort = "xhigh"), Cancel()) {})
        assertEquals(1, t.calls.size)
    }

    @Test
    fun customReasoningIsOptInForExactModelAndEndpoint() {
        val base = profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", model = request.model)
        val configured = base.copy(customEfforts = com.dpsmpx.dpai.accounts.CustomEfforts(
            com.dpsmpx.dpai.accounts.ModelCapabilities.binding(base), listOf("low", "high")))
        val t = FakeTransport { FakeReply(200, stream) }
        val p = Providers.of(configured, Secret(keyText), t)
        assertEquals(listOf("low", "high"), ApiChatOptions.efforts(configured, request.model))
        assertIs<Outcome.Success<*>>(p.chat(request.copy(effort = "high"), Cancel()) {})
        assertEquals("high", JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("reasoning_effort").str())
        assertIs<Outcome.Success<*>>(p.chat(request, Cancel()) {})
        assertFalse("reasoning_effort" in t.bodyOf())
        assertIs<Outcome.Failure>(p.chat(request.copy(effort = "medium"), Cancel()) {})
        assertIs<Outcome.Failure>(p.chat(request.copy(model = "other", effort = "high"), Cancel()) {})
        val changed = configured.copy(baseUrl = "https://api.mistral.ai/v1")
        assertIs<Outcome.Failure>(Providers.of(changed, Secret(keyText), t).chat(request.copy(effort = "high"), Cancel()) {})
        assertEquals(2, t.calls.size)
    }

    @Test
    fun grokUsesItsOwnEffortLevelsAndReportsStreamUsage() {
        val preset = com.dpsmpx.dpai.accounts.ApiPresets.OPENAI_COMPATIBLE.single { it.name == "xAI (Grok)" }
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, preset.baseUrl, model = "grok-4.7-latest")
        val withThinking = grokStream("""{"input_tokens":32,"output_tokens":9,"total_tokens":135,"output_tokens_details":{"reasoning_tokens":94}}""")
        val t = FakeTransport { FakeReply(200, withThinking) }
        val provider = Providers.of(account, Secret(keyText), t)
        val options = ApiChatOptions.select(account, null, "xhigh").valueOrNull()!!
        assertEquals(listOf("low", "medium", "high", "xhigh"), ApiChatOptions.efforts(account, options.model))
        assertEquals(listOf("none", "low", "medium"), ApiChatOptions.efforts(account, "grok-4.3"))
        assertIs<Outcome.Failure>(ApiChatOptions.select(account, "grok-4.5", "xhigh"))
        assertIs<Outcome.Failure>(ApiChatOptions.select(account, "grok-4.20-multi-agent", "high"))
        assertIs<Outcome.Failure>(provider.chat(request.copy(model = options.model, effort = "none"), Cancel()) {})
        val pieces = mutableListOf<String>()
        val reply = provider.chat(request.copy(model = options.model, effort = options.effort, maxOutputTokens = 500), Cancel()) { pieces += it }.valueOrNull()!!
        assertEquals(listOf("При", "вет"), pieces)
        assertEquals("Привет", reply.text)
        assertEquals(Measure.observed(32L), reply.usage.input)
        assertEquals(Measure.observed(103L), reply.usage.output)
        assertEquals("https://api.x.ai/v1/responses", t.last.url.toString())
        assertTrue("\"stream\":true" in t.bodyOf())
        assertTrue("\"store\":false" in t.bodyOf())
        assertTrue("\"max_output_tokens\":500" in t.bodyOf())
        assertTrue("\"reasoning\":{\"effort\":\"xhigh\"}" in t.bodyOf())
        assertTrue("\"instructions\":\"Коротко\"" in t.bodyOf())
        assertFalse("previous_response_id" in t.bodyOf())
        assertFalse("reasoning_effort" in t.bodyOf())
        assertEquals(1, t.calls.size)
    }

    @Test
    fun grokDoesNotTreatAnUnfinishedStreamAsAReply() {
        val t = FakeTransport { FakeReply(200, grokStream("{}").substringBefore("event: response.completed")) }
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.XAI_BASE_URL, "grok-4.7")
        val provider = Providers.of(account, Secret(keyText), t)
        val pieces = mutableListOf<String>()
        val result = provider.chat(request.copy(model = account.model), Cancel()) { pieces += it }
        assertEquals(listOf("При", "вет"), pieces)
        assertEquals(DiagCode.PROVIDER_REPLY_INVALID, result.errors.single().code)
        assertEquals(1, t.calls.size)
    }

    @Test
    fun grokSendsAnImageWithTheUserMessageAndCountsInputOnce() {
        val image = sampleChatImage(bytes = 5000)
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.XAI_BASE_URL, "grok-4.7-latest")
        val withImageUsage = grokStream("""{"input_tokens":312,"input_tokens_details":{"image_tokens":300},"output_tokens":3,"total_tokens":315}""")
        val t = FakeTransport { FakeReply(200, withImageUsage) }
        val provider = Providers.of(account, Secret(keyText), t)
        val visual = request.copy(model = account.model, effort = "xhigh", image = image, messages = request.messages +
            listOf(ChatMessage(ChatRole.ASSISTANT, "Раньше"), ChatMessage(ChatRole.USER, "Посмотри")),
            inputBudget = ContextInputBudget(1800, 2000))
        val reply = provider.chat(visual, Cancel()) {}.valueOrNull()!!
        assertEquals(Measure.observed(312L), reply.usage.input)
        assertEquals(Measure.observed(3L), reply.usage.output)
        assertEquals("${ApiPresets.XAI_BASE_URL}/responses", t.last.url.toString())
        val input = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("input").arr()
        assertEquals(listOf("Привет", "Раньше"), input.dropLast(1).map { it.obj()?.get("content").str() })
        val parts = input.last().obj()?.get("content").arr()
        assertEquals(listOf("input_text", "input_image"), parts.map { it.obj()?.get("type").str() })
        val media = parts.last().obj()
        assertEquals("data:${image.mediaType};base64,${image.base64}", media?.get("image_url").str())
        assertEquals("high", media?.get("detail").str())
    }

    @Test
    fun grokValidatesTheMinimumSizeAndTheOfficialEndpoint() {
        val model = "grok-4.7"
        val account = profile(ProviderKind.OPENAI_COMPATIBLE, ApiPresets.XAI_BASE_URL, model)
        val t = FakeTransport { error("Некорректный запрос не должен попасть в транспорт") }
        val provider = Providers.of(account, Secret(keyText), t)
        for (image in listOf(sampleChatImage(width = 7, height = 100), sampleChatImage(width = 8, height = 8))) {
            val failed = provider.chat(request.copy(model = model, image = image), Cancel()) {}
            assertEquals(DiagCode.VALUE_INVALID, failed.errors.single().code)
        }
        val image = sampleChatImage(width = 16, height = 32)
        assertNull(ApiChatOptions.imageFailure(account, model, image))
        assertNull(ApiChatOptions.imageFailure(account, "grok-build-latest", image))
        val proxy = profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", model)
        val refused = Providers.of(proxy, Secret(keyText), t).chat(request.copy(model = model, image = image), Cancel()) {}
        assertEquals(DiagCode.UNSUPPORTED, refused.errors.single().code)
        assertTrue(t.calls.isEmpty())
    }

    @Test
    fun otherProvidersGetMaxTokens() {
        val t = FakeTransport { FakeReply(200, stream) }
        Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1"), Secret(keyText), t).chat(request.copy(maxOutputTokens = 500), Cancel()) {}
        assertTrue("\"max_tokens\":500" in t.bodyOf())
        assertEquals("https://openrouter.ai/api/v1/chat/completions", t.last.url.toString())
        // Без предела в профиле — поле не уходит: сервер решает сам.
        Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1"), Secret(keyText), t).chat(request, Cancel()) {}
        assertFalse("max_tokens" in t.bodyOf())
    }

    @Test
    fun ownServerWithoutKey() {
        val t = FakeTransport { FakeReply(200, stream.replace("data: [DONE]\n\n", "")) }
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "http://192.168.1.5:11434/v1", custom = true), null, t)
        val reply = p.chat(request, Cancel()) {}.valueOrNull()!!
        assertEquals("Привет", reply.text)
        assertNull(t.last.secret)
    }

    @Test
    fun streamWithoutEndIsInvalid() {
        val cut = sse(null to """{"choices":[{"index":0,"delta":{"content":"При"}}]}""")
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.deepseek.com/v1"), Secret(keyText), FakeTransport { FakeReply(200, cut) })
        assertEquals(DiagCode.PROVIDER_REPLY_INVALID, assertIs<Outcome.Failure>(p.chat(request, Cancel()) {}).errors.single().code)
    }

    @Test
    fun errorInStreamAndFilter() {
        val err = sse(null to """{"error":{"message":"Rate limit reached","type":"rate_limit_exceeded","code":"rate_limit_exceeded"}}""")
        val p = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.mistral.ai/v1"), Secret(keyText), FakeTransport { FakeReply(200, err) })
        assertEquals(DiagCode.PROVIDER_RATE_LIMITED, assertIs<Outcome.Failure>(p.chat(request, Cancel()) {}).errors.single().code)
        val filtered = stream.replace("\"finish_reason\":\"stop\"", "\"finish_reason\":\"content_filter\"")
        val q = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.mistral.ai/v1"), Secret(keyText), FakeTransport { FakeReply(200, filtered) })
        assertEquals(StopKind.REFUSAL, q.chat(request, Cancel()) {}.valueOrNull()!!.stop)
    }

    @Test
    fun models() {
        val t = FakeTransport { FakeReply(200, """{"object":"list","data":[{"id":"b-model","object":"model","owned_by":"x"},{"id":"a-model","name":"A"},{"object":"model"}]}""") }
        val models = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1"), Secret(keyText), t).models().valueOrNull()!!
        assertEquals(listOf(ModelInfo("a-model", "A"), ModelInfo("b-model")), models)
        assertEquals("https://api.openai.com/v1/models", t.last.url.toString())
        assertEquals("GET", t.last.method)
    }

    @Test
    fun wrongKey() {
        val t = FakeTransport { FakeReply(401, """{"error":{"message":"Incorrect API key provided","type":"invalid_request_error"}}""") }
        val e = assertIs<Outcome.Failure>(Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1"), Secret(keyText), t).models()).errors.single()
        assertEquals(DiagCode.PROVIDER_AUTH_FAILED, e.code)
        assertTrue("Incorrect API key provided" in e.message)
    }
}

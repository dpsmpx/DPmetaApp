package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonParser
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Anthropic Messages API потоком (D-98): запрос, разбор событий, отказы — на синтетических образцах формата. */
class AnthropicProviderTest {
    private val keyText = sampleKey("sk-ant-api03")
    private val key = Secret(keyText)

    private fun provider(t: Transport, max: Int? = null) = Providers.of(profile(ProviderKind.ANTHROPIC, model = "claude-opus-5-5", max = max), key, t)

    private val request = ChatRequest("claude-opus-5-5", listOf(ChatMessage(ChatRole.USER, "Привет"), ChatMessage(ChatRole.ASSISTANT, "Здравствуйте"), ChatMessage(ChatRole.USER, "Как дела?")), system = "Отвечай коротко")

    private val okStream = sse(
        "message_start" to """{"type":"message_start","message":{"id":"msg_1","usage":{"input_tokens":10,"cache_read_input_tokens":5,"output_tokens":1}}}""",
        "content_block_start" to """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
        "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"скрыто"}}""",
        "content_block_start" to """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
        "ping" to """{"type":"ping"}""",
        "content_block_delta" to """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Хорошо"}}""",
        "content_block_delta" to """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":", спасибо"}}""",
        "content_block_stop" to """{"type":"content_block_stop","index":1}""",
        "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":7}}""",
        "message_stop" to """{"type":"message_stop"}""",
    )

    @Test
    fun chatRequestAndStream() {
        val t = FakeTransport { FakeReply(200, okStream) }
        val pieces = mutableListOf<String>()
        val reply = provider(t).chat(request, Cancel()) { pieces += it }.valueOrNull()!!
        assertEquals(listOf("Хорошо", ", спасибо"), pieces)
        assertEquals("Хорошо, спасибо", reply.text)
        assertEquals(StopKind.END, reply.stop)
        assertEquals(Measure.observed(15L), reply.usage.input)
        assertEquals(Measure.observed(7L), reply.usage.output)

        val call = t.last
        assertEquals("POST", call.method)
        assertEquals("https://api.anthropic.com/v1/messages", call.url.toString())
        assertEquals(AnthropicProvider.VERSION, call.headers["anthropic-version"])
        assertEquals("x-api-key", call.secret!!.name)
        assertEquals(key, call.secret.secret)
        val body = t.bodyOf()
        assertEquals(
            """{"max_tokens":16000,"messages":[{"content":"Привет","role":"user"},{"content":"Здравствуйте","role":"assistant"},{"content":"Как дела?","role":"user"}],"model":"claude-opus-5-5","stream":true,"system":"Отвечай коротко"}""",
            body,
        )
        // Ключ — только в заголовке с секретом: ни в адресе, ни в теле, ни в обычных заголовках.
        assertFalse(keyText in call.url.toString() || keyText in body || call.headers.values.any { keyText in it })
        // Версия 2026-10-21 отвергает выборочные параметры.
        assertFalse("temperature" in body || "top_p" in body || "top_k" in body)
    }

    @Test
    fun maxTokensFromProfile() {
        val t = FakeTransport { FakeReply(200, okStream) }
        provider(t).chat(request.copy(maxOutputTokens = 64000), Cancel()) {}
        assertTrue("\"max_tokens\":64000" in t.bodyOf())
    }

    @Test
    fun onlyTheCurrentUserMessageGetsAnImage() {
        val image = sampleChatImage()
        val t = FakeTransport { FakeReply(200, okStream) }
        assertIs<Outcome.Success<ChatReply>>(provider(t).chat(request.copy(image = image), Cancel()) {})
        val body = t.bodyOf()
        assertTrue(""""content":"Привет","role":"user"""" in body)
        assertTrue(""""source":{"data":"${image.base64}","media_type":"image/png","type":"base64"},"type":"image"""" in body)
        assertTrue(""""text":"Как дела?","type":"text"""" in body)
        assertFalse(image.name in body)
        assertIs<Outcome.Success<ChatReply>>(provider(t).chat(request, Cancel()) {})
        assertFalse(image.base64 in t.bodyOf())
    }

    @Test
    fun staticWebpIsSentUnchangedAndUnsupportedFormatsAreRefused() {
        val still = "UklGRjgAAABXRUJQVlA4ICwAAADQAQCdASoQABAAAUAmJaACdLoB+AADsAD+645f/NgVzXPv9/+B+XThn0AAAA=="
        val animated = "UklGRr4AAABXRUJQVlA4WAoAAAACAAAADwAADwAAQU5JTQYAAAAAAAAAAABBTk1GRAAAAAAAAAAAAA8AAA8AAGQAAAJWUDggLAAAADABAJ0BKhAAEAABQCYloAADcAD+645f//mwP/bz/wR6Af//ggv4gv4gr+AAQU5NRkYAAAAAAAAAAAAPAAAPAABkAAAAVlA4IC4AAAA0AQCdASoQABAAAAAmJaAAA3AA/vvBK///Ehf/8Ka//wpr/iQv/xF094BggAAA"
        val bytes = java.util.Base64.getDecoder().decode(still)
        val image = ChatImage.fromBase64("sample.webp", ChatImage.WEBP, 16, 16, still).valueOrNull()!!
        assertIs<Outcome.Failure>(ChatImage.fromBase64("animated.webp", ChatImage.WEBP, 16, 16, animated))
        assertIs<Outcome.Failure>(ChatImage.fromBytes("broken.webp", ChatImage.WEBP, 16, 16, bytes.dropLast(1).toByteArray()))
        assertIs<Outcome.Failure>(ChatImage.fromBytes("wrong.webp", ChatImage.WEBP, 16, 16, byteArrayOf(1, 2, 3)))
        val t = FakeTransport { FakeReply(200, okStream) }
        assertIs<Outcome.Success<ChatReply>>(provider(t).chat(request.copy(image = image), Cancel()) {})
        assertTrue("image/webp" in t.bodyOf())
        assertTrue(still in t.bodyOf())
        val xai = profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.x.ai/v1", "grok-4.7")
        assertFalse(ChatImage.WEBP in ApiChatOptions.imageTypes(xai, xai.model))
        assertIs<Outcome.Failure>(ApiChatOptions.imageFailure(xai, xai.model, image))
        val gemini = profile(ProviderKind.GEMINI, model = "gemini-3.8-flash")
        assertTrue(ChatImage.WEBP in ApiChatOptions.imageTypes(gemini, gemini.model))
        val openai = profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.openai.com/v1", "gpt-5.5")
        assertTrue(ChatImage.WEBP in ApiChatOptions.imageTypes(openai, openai.model))
    }

    @Test
    fun staticGifIsSentOnlyToSupportedEndpoints() {
        val image = sampleChatGif()
        val t = FakeTransport { FakeReply(200, okStream) }
        assertIs<Outcome.Success<ChatReply>>(provider(t).chat(request.copy(image = image), Cancel()) {})
        assertTrue(""""data":"${image.base64}","media_type":"image/gif"""" in t.bodyOf())

        val xai = profile(ProviderKind.OPENAI_COMPATIBLE, "https://api.x.ai/v1", "grok-4.7")
        val gemini = profile(ProviderKind.GEMINI, model = "gemini-3.8-flash")
        val custom = profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", "my-model")
        val configured = custom.copy(customAttachments = com.dpsmpx.dpai.accounts.CustomAttachments(
            com.dpsmpx.dpai.accounts.ModelCapabilities.binding(custom), 800, null))
        for (profile in listOf(xai, gemini, configured)) {
            assertTrue(ApiChatOptions.supportsImage(profile, profile.model))
            assertFalse(ChatImage.GIF in ApiChatOptions.imageTypes(profile, profile.model))
            assertIs<Outcome.Failure>(ApiChatOptions.imageFailure(profile, profile.model, image))
        }
    }

    @Test
    fun multipleAttachmentsStayInLatestClaudeMessage() {
        val t = FakeTransport { FakeReply(200, okStream) }
        val visual = request.copy(image = sampleChatImage(), pdf = sampleChatPdf(2),
            additionalImages = listOf(sampleChatImage(bytes = 10)), additionalPdfs = listOf(sampleChatPdf(3)))
        assertIs<Outcome.Success<*>>(provider(t).chat(visual, Cancel()) {})
        val messages = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("messages").arr()
        val parts = messages.last().obj()?.get("content").arr()
        assertEquals(listOf("document", "document", "image", "image", "text"), parts.map { it.obj()?.get("type").str() })
        assertEquals("Привет", messages.first().obj()?.get("content").str())
    }

    @Test
    fun pdfAndImageAreSentAsSeparateBlocksInTheLatestUserMessage() {
        val pdf = sampleChatPdf()
        val image = sampleChatImage()
        val t = FakeTransport { FakeReply(200, okStream) }
        val p = provider(t)
        val attached = request.copy(pdf = pdf, image = image)
        assertIs<Outcome.Success<ChatReply>>(p.chat(attached, Cancel()) {})
        val messages = JsonParser().parse(t.bodyOf()).valueOrNull().obj()?.get("messages").arr()
        assertEquals(listOf("Привет", "Здравствуйте"), messages.dropLast(1).map { it.obj()?.get("content").str() })
        val blocks = messages.last().obj()?.get("content").arr()
        assertEquals(listOf("document", "image", "text"), blocks.map { it.obj()?.get("type").str() })
        val source = blocks.first().obj()?.get("source").obj()
        assertEquals("base64", source?.get("type").str())
        assertEquals(ChatPdf.MEDIA_TYPE, source?.get("media_type").str())
        assertEquals(pdf.base64, source?.get("data").str())
        assertFalse(pdf.name in t.bodyOf())
        assertIs<Outcome.Success<ChatReply>>(p.chat(request, Cancel()) {})
        assertFalse(pdf.base64 in t.bodyOf())
    }

    @Test
    fun unknownClaudeModelAndAssistantMessageRejectPdfBeforeSending() {
        val pdf = sampleChatPdf()
        val t = FakeTransport { error("Запрос должен быть отклонён до обращения к API") }
        val p = provider(t)
        val unknown = p.chat(request.copy(model = "claude-unknown", pdf = pdf), Cancel()) {}
        assertEquals(DiagCode.UNSUPPORTED, unknown.errors.single().code)
        val noUser = p.chat(request.copy(messages = request.messages.dropLast(1), pdf = pdf), Cancel()) {}
        assertEquals(DiagCode.VALUE_INVALID, noUser.errors.single().code)
        assertTrue(t.calls.isEmpty())
    }

    @Test
    fun unknownModelsAndOtherProvidersRefuseImagesBeforeTheNetwork() {
        val image = sampleChatImage()
        val t = FakeTransport { error("Изображение не должно попасть в транспорт") }
        val unsupported = provider(t).chat(request.copy(model = "claude-sonnet-test", image = image), Cancel()) {}
        assertEquals(DiagCode.UNSUPPORTED, assertIs<Outcome.Failure>(unsupported).errors.single().code)
        val compatible = Providers.of(profile(ProviderKind.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", "gpt-5.5"), key, t)
        assertIs<Outcome.Failure>(compatible.chat(request.copy(model = "gpt-5.5", image = image), Cancel()) {})
        val next = request.copy(messages = request.messages.dropLast(1), image = image)
        assertIs<Outcome.Failure>(provider(t).chat(next, Cancel()) {})
        assertTrue(t.calls.isEmpty())
    }

    @Test
    fun chosenChatModelAndEffortReachTheWire() {
        val account = profile(ProviderKind.ANTHROPIC, model = request.model)
        val choice = ApiChatOptions.select(account, "claude-sonnet-test", "high").valueOrNull()!!
        val t = FakeTransport { FakeReply(200, okStream) }
        Providers.of(account, key, t).chat(request.copy(model = choice.model, effort = choice.effort), Cancel()) {}
        assertTrue("\"model\":\"claude-sonnet-test\"" in t.bodyOf())
        assertTrue("\"output_config\":{\"effort\":\"high\"}" in t.bodyOf())
        assertEquals(request.model, account.model)
    }

    @Test
    fun incompatibleOrMalformedChatOptionsAreRefused() {
        val anthropic = profile(ProviderKind.ANTHROPIC, model = request.model)
        val gemini = profile(ProviderKind.GEMINI, model = "gemini-test")
        assertIs<Outcome.Failure>(ApiChatOptions.select(gemini, null, "high"))
        assertIs<Outcome.Failure>(ApiChatOptions.select(anthropic, "invalid model", null))
        assertIs<Outcome.Failure>(ApiChatOptions.select(anthropic, null, "unknown"))
        assertEquals(gemini.model, ApiChatOptions.select(gemini, null, null).valueOrNull()?.model)
    }

    @Test
    fun refusalAndLength() {
        for ((reason, kind) in listOf("refusal" to StopKind.REFUSAL, "max_tokens" to StopKind.LENGTH, "pause_turn" to StopKind.OTHER)) {
            val s = okStream.replace("\"end_turn\"", "\"$reason\"")
            val reply = provider(FakeTransport { FakeReply(200, s) }).chat(request, Cancel()) {}.valueOrNull()!!
            assertEquals(kind, reply.stop)
            assertEquals(reason, reply.stopReason)
        }
    }

    @Test
    fun usageUnknownIsNotZero() {
        val s = sse(
            "message_start" to """{"type":"message_start","message":{"id":"m"}}""",
            "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"x"}}""",
            "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
            "message_stop" to """{"type":"message_stop"}""",
        )
        val reply = provider(FakeTransport { FakeReply(200, s) }).chat(request, Cancel()) {}.valueOrNull()!!
        assertIs<Measure.Unknown>(reply.usage.input)
        assertIs<Measure.Unknown>(reply.usage.output)
    }

    @Test
    fun httpFailuresByStatus() {
        val leaked = sampleKey("sk-ant-api03")
        val cases = listOf(
            401 to DiagCode.PROVIDER_AUTH_FAILED,
            403 to DiagCode.PROVIDER_AUTH_FAILED,
            429 to DiagCode.PROVIDER_RATE_LIMITED,
            529 to DiagCode.PROVIDER_UNAVAILABLE,
            500 to DiagCode.PROVIDER_UNAVAILABLE,
            400 to DiagCode.PROVIDER_REQUEST_REJECTED,
            404 to DiagCode.PROVIDER_REQUEST_REJECTED,
            302 to DiagCode.PROVIDER_REQUEST_REJECTED,
        )
        for ((status, code) in cases) {
            val body = """{"type":"error","error":{"type":"x","message":"плохой ключ $leaked"}}"""
            val r = provider(FakeTransport { FakeReply(status, body) }).chat(request, Cancel()) {}
            val e = assertIs<Outcome.Failure>(r).errors.single()
            assertEquals(code, e.code, "код $status")
            assertFalse(leaked in e.message, "ключ из ответа провайдера не попадает в диагностику")
        }
    }

    @Test
    fun errorEventInStream() {
        val s = sse(
            "message_start" to """{"type":"message_start","message":{"id":"m"}}""",
            "error" to """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""",
        )
        val e = assertIs<Outcome.Failure>(provider(FakeTransport { FakeReply(200, s) }).chat(request, Cancel()) {}).errors.single()
        assertEquals(DiagCode.PROVIDER_UNAVAILABLE, e.code)
        assertTrue("Overloaded" in e.message)
    }

    @Test
    fun brokenStreamIsNotSuccess() {
        val cut = okStream.substringBefore("event: message_delta")
        val r = provider(FakeTransport { FakeReply(200, cut) }).chat(request, Cancel()) {}
        assertEquals(DiagCode.PROVIDER_REPLY_INVALID, assertIs<Outcome.Failure>(r).errors.single().code)
        val notJson = "event: content_block_delta\ndata: {не json\n\n"
        assertEquals(DiagCode.PROVIDER_REPLY_INVALID, assertIs<Outcome.Failure>(provider(FakeTransport { FakeReply(200, notJson) }).chat(request, Cancel()) {}).errors.single().code)
        val dropped = FakeTransport { FakeReply(200, okStream) { i, _ -> if (i == 4) throw IOException("обрыв") } }
        assertEquals(DiagCode.NETWORK_UNREACHABLE, assertIs<Outcome.Failure>(provider(dropped).chat(request, Cancel()) {}).errors.single().code)
    }

    @Test
    fun cancelStopsReading() {
        val pieces = mutableListOf<String>()
        val t = FakeTransport { FakeReply(200, okStream) { _, c -> if (pieces.isNotEmpty()) c.cancel() } }
        val r = provider(t).chat(request, Cancel()) { pieces += it }
        assertEquals(DiagCode.CANCELLED_BY_USER, assertIs<Outcome.Failure>(r).errors.single().code)
        assertEquals(listOf("Хорошо"), pieces)
    }

    @Test
    fun keyMissing() {
        val t = FakeTransport { FakeReply(200, okStream) }
        val p = Providers.of(profile(ProviderKind.ANTHROPIC), null, t)
        assertEquals(DiagCode.PROVIDER_KEY_MISSING, assertIs<Outcome.Failure>(p.models()).errors.single().code)
        assertEquals(DiagCode.PROVIDER_KEY_MISSING, assertIs<Outcome.Failure>(p.chat(request, Cancel()) {}).errors.single().code)
        assertTrue(t.calls.isEmpty())
    }

    @Test
    fun modelsWithPages() {
        val t = FakeTransport { call ->
            if ("after_id" in call.url.toString()) {
                FakeReply(200, """{"data":[{"type":"model","id":"claude-haiku-5-5","display_name":"Claude Haiku 5.5"}],"has_more":false,"last_id":"claude-haiku-5-5"}""")
            } else {
                FakeReply(200, """{"data":[{"type":"model","id":"claude-opus-5-5","display_name":"Claude Opus 5.5","max_tokens":128000,"created_at":"2026-01-01T00:00:00Z"}],"has_more":true,"first_id":"a","last_id":"claude-opus-5-5"}""")
            }
        }
        val models = provider(t).models().valueOrNull()!!
        assertEquals(listOf(ModelInfo("claude-opus-5-5", "Claude Opus 5.5", 128000), ModelInfo("claude-haiku-5-5", "Claude Haiku 5.5", null)), models)
        assertEquals("https://api.anthropic.com/v1/models?limit=1000", t.calls[0].url.toString())
        assertEquals("https://api.anthropic.com/v1/models?limit=1000&after_id=claude-opus-5-5", t.calls[1].url.toString())
        assertNull(t.calls[0].body)
    }

    @Test
    fun modelsReplyWithoutData() {
        val r = provider(FakeTransport { FakeReply(200, """{"models":[]}""") }).models()
        assertEquals(DiagCode.PROVIDER_REPLY_INVALID, assertIs<Outcome.Failure>(r).errors.single().code)
    }
}

internal fun sampleChatImage(bytes: Int = 9, width: Int = 140, height: Int = 112): ChatImage {
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a).copyOf(bytes)
    return ChatImage.fromBytes("screen.png", "image/png", width, height, png).valueOrNull()!!
}

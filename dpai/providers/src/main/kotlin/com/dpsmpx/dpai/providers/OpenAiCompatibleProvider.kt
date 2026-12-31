package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.contexts.TokenEstimate
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.core.serialization.JsonParser

/**
 * OpenAI-совместимый провайдер (D-98; `DPmetaApp:D-52`): OpenAI,
 * xAI, OpenRouter, DeepSeek, Mistral, свой сервер. Адрес API — с версией пути
 * (`…/v1`); запросы — `models`, `responses` или `chat/completions`. Ключ —
 * `Authorization: Bearer`; у своего сервера ключа может не быть.
 *
 * Предел ответа уходит, только если задан в профиле: у OpenAI —
 * `max_completion_tokens` (`max_tokens` новые модели отвергают), у
 * остальных — `max_tokens`.
 */
class OpenAiCompatibleProvider(profile: ApiProfile, key: Secret?, transport: Transport) : HttpProvider(profile, key, transport), ToolChat {
    private val headers = mapOf("content-type" to "application/json")
    private val xaiResponses = profile.baseUrl == ApiPresets.XAI_BASE_URL

    private enum class MessageFormat(val field: String, val textBlock: String, val inputTokens: String, val outputTokens: String, val outputDetails: String) {
        CHAT("messages", "text", "prompt_tokens", "completion_tokens", "completion_tokens_details"),
        RESPONSES("input", "input_text", "input_tokens", "output_tokens", "output_tokens_details"),
    }

    private fun secret() = key?.takeIf { !it.isEmpty }?.let { SecretHeader("Authorization", "Bearer ", it) }

    override fun models(cancel: Cancel): Outcome<List<ModelInfo>> {
        val page = when (val r = json(HttpCall("GET", url("/models"), headers + ("accept" to "application/json"), null, secret()), cancel)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        val data = page["data"] as? JsonArray ?: return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "в списке моделей нет data", subject)
        return Outcome.success(
            data.items.mapNotNull { m ->
                val o = m.obj() ?: return@mapNotNull null
                val id = o["id"].str() ?: return@mapNotNull null
                val supported = o["supported_parameters"] as? JsonArray
                val explicit = (o["capabilities"].obj()?.get("function_calling") as? JsonBool)?.value
                ModelInfo(id, o["name"].str(), supportsTools = supported?.let { it.items.any { p -> p.str() == "tools" } } ?: explicit)
            }.sortedBy { it.id },
        )
    }

    override fun chat(request: ChatRequest, cancel: Cancel, onText: (String) -> Unit): Outcome<ChatReply> {
        ApiChatOptions.effortFailure(profile, request.model, request.effort)?.let { return it }
        ApiChatOptions.attachmentFailure(profile, request)?.let { return it }
        if (xaiResponses) return streamResponses(request, cancel, onText)
        val messages = messages(request, MessageFormat.CHAT)
        val body = linkedMapOf<String, JsonValue>("model" to jstr(request.model), "stream" to JsonBool(true), "messages" to JsonArray(messages))
        if (profile.host == OPENAI_HOST || profile.host == ApiPresets.XAI_HOST || DeepSeekChat.supports(profile, request.model)) {
            body["stream_options"] = JsonObject.of("include_usage" to JsonBool(true))
        }
        request.maxOutputTokens?.let { body[if (profile.host == OPENAI_HOST) "max_completion_tokens" else "max_tokens"] = JsonNumber.of(it) }
        chatThinkingParameters(request, body)
        (checkContext(request, body, messages, MessageFormat.CHAT) as? Outcome.Failure)?.let { return it }
        val call = HttpCall(
            "POST", url("/chat/completions"), headers + ("accept" to "text/event-stream"),
            CanonicalJson.write(JsonObject(body)).toByteArray(Charsets.UTF_8), secret(),
        )
        val text = StringBuilder()
        var stop: String? = null
        var input: Long? = null
        var output: Long? = null
        var cacheRead: Long? = null
        var done = false
        val r = stream(call, cancel) { _, o, raw ->
            if (raw.trim() == "[DONE]") {
                done = true
                return@stream false
            }
            if (o == null) return@stream true
            if (o["error"] != null) streamError(o)
            val choice = o["choices"].arr().firstOrNull().obj()
            choice?.get("delta").obj()?.get("content").str()?.takeIf { it.isNotEmpty() }?.let {
                text.append(it)
                onText(it)
            }
            choice?.get("finish_reason").str()?.let { stop = it }
            o["usage"].obj()?.let { u ->
                u["prompt_tokens"].long()?.let { input = it }
                outputTokens(u, MessageFormat.CHAT)?.let { output = it }
                cachedPromptTokens(u, request.model)?.let { cacheRead = it }
            }
            true
        }
        if (r is Outcome.Failure) return r
        // Не все совместимые серверы шлют [DONE]: конец ответа — и причина остановки.
        if (!done && stop == null) return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "поток оборвался без причины остановки", subject)
        return Outcome.success(ChatReply(text.toString(), stopKind(stop), stop, ChatUsage.of(input, output, cacheRead)))
    }

    /** Проектные инструменты используют тот же транспорт/список адресов, ключ не уходит в процессы (D-214). */
    override fun chatWithTools(request: ChatRequest, tools: List<ToolSpec>, cancel: Cancel, onText: (String) -> Unit, run: (ToolCall) -> ToolResult): Outcome<ChatReply> {
        if (tools.isEmpty()) return chat(request, cancel, onText)
        ApiChatOptions.effortFailure(profile, request.model, request.effort)?.let { return it }
        ApiChatOptions.attachmentFailure(profile, request)?.let { return it }
        if (profile.host == OPENAI_HOST || xaiResponses) return responses(request, tools, cancel, onText, run)
        val deepSeek = DeepSeekChat.supports(profile, request.model)
        val deepSeekThinking = deepSeek && request.effort != "none"
        val binding = if (deepSeekThinking) DeepSeekChat.binding(profile, request) else null
        val toolDefinitions = JsonArray(tools.map { JsonObject.of("type" to jstr("function"), "function" to ToolLoop.schema(it)) })
        fun bodyOf(history: List<JsonValue>): Map<String, JsonValue> = linkedMapOf<String, JsonValue>(
            "model" to jstr(request.model), "stream" to JsonBool(false), "messages" to JsonArray(history), "tools" to toolDefinitions,
        ).apply {
            request.maxOutputTokens?.let { put("max_tokens", JsonNumber.of(it)) }
            chatThinkingParameters(request, this)
        }
        val history = if (deepSeekThinking) {
            val system = listOfNotNull(systemMessage(request, MessageFormat.CHAT))
            val restored = DeepSeekChat.history(request.messages, binding, reuse = true)
                ?: return Outcome.failure(DiagCode.VALUE_INVALID, "для проектного запроса DeepSeek нужен текущий вопрос человека")
            val initial = system + restored
            val fits = request.inputBudget?.let { budget ->
                val wire = CanonicalJson.write(JsonObject(bodyOf(initial)))
                budget.fits(wire.length, TokenEstimate.of(wire))
            } ?: true
            if (fits) initial else system + checkNotNull(DeepSeekChat.history(request.messages, null, reuse = false))
        } else messages(request, MessageFormat.CHAT)
        val context = ToolRoundContext(request, history) { current ->
            if (deepSeekThinking) listOfNotNull(systemMessage(current, MessageFormat.CHAT)) +
                checkNotNull(DeepSeekChat.history(current.messages, null, reuse = false))
            else messages(current, MessageFormat.CHAT)
        }
        val messages = mutableListOf<JsonValue>()
        var terminal: JsonObject? = null
        var visualTokens = ApiChatOptions.estimatedAttachmentTokens(profile, request)
        // OpenAI требует отдельное сообщение tool на каждый вызов, поэтому они разворачиваются перед HTTP.
        return ToolLoop.run(messages, tools, cancel, onText, turn = context.turn { current, roundHistory ->
            val flattened = roundHistory.flatMap { if (it is JsonArray) it.items else listOf(it) }
            val body = bodyOf(flattened)
            (checkContext(current, body, flattened, MessageFormat.CHAT, visualTokens) as? Outcome.Failure)?.let { return@turn it }
            val reply = when (val r = json(HttpCall("POST", url("/chat/completions"), headers, CanonicalJson.write(JsonObject(body)).toByteArray(Charsets.UTF_8), secret()), cancel)) {
                is Outcome.Failure -> return@turn r
                is Outcome.Success -> r.value
            }
            val choice = reply["choices"].arr().singleOrNull().obj()
            val message = choice?.get("message").obj()
            val reason = choice?.get("finish_reason").str()
            if (message == null || reason == null) return@turn Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "нет завершённого ответа API")
            if (deepSeekThinking && reason == "tool_calls" && message["reasoning_content"].str() == null) {
                return@turn Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "DeepSeek не вернул данные для продолжения раунда инструментов", subject)
            }
            val calls = arrayListOf<ToolCall>()
            for (value in message["tool_calls"].arr()) {
                val o = value.obj()
                val f = o?.get("function").obj()
                val id = o?.get("id").str()
                val name = f?.get("name").str()
                val raw = f?.get("arguments").str()
                val args = raw?.takeIf { it.length <= 128 * 1024 }?.let { JsonParser().parse(it).valueOrNull() as? JsonObject }
                if (o?.get("type").str() != "function" || id == null || name == null || args == null) return@turn Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "неверный вызов инструмента API")
                calls += ToolCall(id, name, args)
            }
            val usage = reply["usage"].obj()
            if (request.images.isNotEmpty()) {
                usage?.get("prompt_tokens_details").obj()?.get("image_tokens").long()?.let {
                    val pdfReserve = ApiChatOptions.estimatedPdfTokens(profile, request)
                    if (it in 0..(Long.MAX_VALUE - pdfReserve)) visualTokens = maxOf(visualTokens, it + pdfReserve)
                }
            }
            val echo = if (deepSeek) {
                val fields = message.fields.filterKeys { it in DEEPSEEK_ASSISTANT_FIELDS && (deepSeekThinking || it != "reasoning_content") }
                JsonObject(fields + ("role" to jstr("assistant")))
            } else message
            if (binding != null && reason == "stop") terminal = echo
            Outcome.success(ToolLoop.Round(message["content"].str().orEmpty(), stopKind(reason), reason, usage?.get("prompt_tokens").long(),
                usage?.let { outputTokens(it, MessageFormat.CHAT) }, echo, calls, reason == "tool_calls",
                usage?.let { cachedPromptTokens(it, request.model) }))
        }, results = { values -> JsonArray(values.map { (call, result) -> JsonObject.of("role" to jstr("tool"), "tool_call_id" to jstr(call.id), "content" to jstr(if (result.isError) "ERROR: ${result.text}" else result.text)) }) },
            execute = run, onUsage = request.onToolRoundUsage, onRequestUsage = request.onRequestUsage, failedRoundLimit = request.failedToolRoundLimit, inputBudget = request.inputBudget).map { reply ->
                val final = terminal?.takeUnless { context.refreshed } ?: return@map reply
                val completed = messages.flatMap { if (it is JsonArray) it.items else listOf(it) } + final
                reply.copy(deepSeekTurn = DeepSeekChat.remember(binding, request, reply, completed))
            }
    }

    private fun chatThinkingParameters(request: ChatRequest, body: MutableMap<String, JsonValue>) {
        if (DeepSeekChat.supports(profile, request.model)) DeepSeekChat.parameters(body, request.effort)
        else request.effort?.let { body["reasoning_effort"] = jstr(it) }
    }

    private fun cachedPromptTokens(usage: JsonObject, model: String): Long? =
        usage["prompt_tokens_details"].obj()?.get("cached_tokens").long()
            ?: usage["prompt_cache_hit_tokens"].long().takeIf { DeepSeekChat.supports(profile, model) }

    private fun messages(request: ChatRequest, format: MessageFormat): List<JsonValue> = buildList {
        systemMessage(request, format)?.let(::add)
        request.messages.forEachIndexed { index, entry ->
            if (index == request.messages.lastIndex) add(message(entry, format, request.images, request.pdfs))
            else add(message(entry, format, emptyList(), emptyList()))
        }
    }

    private fun systemMessage(request: ChatRequest, format: MessageFormat): JsonObject? =
        request.system?.takeIf { format == MessageFormat.CHAT && it.isNotBlank() }
            ?.let { JsonObject.of("role" to jstr("system"), "content" to jstr(it)) }

    private fun message(message: ChatMessage, format: MessageFormat, images: List<ChatImage>, pdfs: List<ChatPdf>,
                        includeBytes: Boolean = true): JsonObject {
        val content = if (images.isEmpty() && pdfs.isEmpty()) jstr(message.text) else JsonArray(buildList {
            pdfs.forEach { add(pdfBlock(format, dataUrl(ChatPdf.MEDIA_TYPE, if (includeBytes) it.base64 else ""))) }
            if (message.text.isNotBlank()) add(JsonObject.of("type" to jstr(format.textBlock), "text" to jstr(message.text)))
            images.forEach { add(imageBlock(format, dataUrl(it.mediaType, if (includeBytes) it.base64 else ""))) }
        })
        return JsonObject.of("role" to jstr(if (message.role == ChatRole.USER) "user" else "assistant"), "content" to content)
    }

    private fun dataUrl(mediaType: String, data: String) = jstr("data:$mediaType;base64,$data")

    private fun imageBlock(format: MessageFormat, url: JsonValue): JsonObject = when (format) {
        MessageFormat.CHAT -> JsonObject.of("type" to jstr("image_url"),
            "image_url" to JsonObject.of("url" to url, "detail" to jstr("high")))
        MessageFormat.RESPONSES -> JsonObject.of("type" to jstr("input_image"), "image_url" to url, "detail" to jstr("high"))
    }

    private fun pdfBlock(format: MessageFormat, url: JsonValue): JsonObject {
        val file = mapOf("filename" to jstr("document.pdf"), "file_data" to url)
        return when (format) {
            MessageFormat.CHAT -> JsonObject.of("type" to jstr("file"), "file" to JsonObject(file))
            MessageFormat.RESPONSES -> JsonObject(file + ("type" to jstr("input_file")) + ("detail" to jstr("high")))
        }
    }

    private fun checkContext(request: ChatRequest, body: Map<String, JsonValue>, messages: List<JsonValue>, format: MessageFormat,
                             attachmentTokens: Long = ApiChatOptions.estimatedAttachmentTokens(profile, request)): Outcome<Unit> {
        if (request.inputBudget == null || !request.hasAttachments) return request.checkContext(JsonObject(body))
        val normalized = messages.toMutableList()
        val offset = if (systemMessage(request, format) == null) 0 else 1
        normalized[request.messages.lastIndex + offset] = message(request.messages.last(), format, request.images, request.pdfs, includeBytes = false)
        return request.checkContext(JsonObject(body + (format.field to JsonArray(normalized))), attachmentTokens)
    }

    private fun outputTokens(usage: JsonObject, format: MessageFormat): Long? {
        val completion = usage[format.outputTokens].long()
        if (profile.host != ApiPresets.XAI_HOST) return completion
        // xAI может указывать токены рассуждения отдельно от completion_tokens.
        val total = usage["total_tokens"].long()
        val input = usage[format.inputTokens].long()
        if (total != null && input != null && input in 0L..total) return total - input
        val thinking = usage[format.outputDetails].obj()?.get("reasoning_tokens").long() ?: 0L
        return completion?.takeIf { it >= 0 && thinking in 0L..(Long.MAX_VALUE - it) }?.plus(thinking)
    }

    private fun responseCall(request: ChatRequest, input: List<JsonValue>, tools: List<ToolSpec>, streaming: Boolean,
                             attachmentTokens: Long): Outcome<HttpCall> {
        val body = linkedMapOf<String, JsonValue>("model" to jstr(request.model), "store" to JsonBool(false), "stream" to JsonBool(streaming),
            "include" to JsonArray(listOf(jstr("reasoning.encrypted_content"))),
            "input" to JsonArray(input))
        if (tools.isNotEmpty()) {
            // Существующие схемы содержат необязательные поля.
            body["tools"] = JsonArray(tools.map { t -> JsonObject(ToolLoop.schema(t).fields +
                mapOf("type" to jstr("function"), "strict" to JsonBool(false))) })
        }
        request.system?.let { body["instructions"] = jstr(it) }
        request.maxOutputTokens?.let { body["max_output_tokens"] = JsonNumber.of(it) }
        request.effort?.let { body["reasoning"] = JsonObject.of("effort" to jstr(it)) }
        (checkContext(request, body, input, MessageFormat.RESPONSES, attachmentTokens) as? Outcome.Failure)?.let { return it }
        val accept = if (streaming) headers + ("accept" to "text/event-stream") else headers
        return Outcome.success(HttpCall("POST", url("/responses"), accept, CanonicalJson.write(JsonObject(body)).toByteArray(Charsets.UTF_8), secret()))
    }

    private fun streamResponses(request: ChatRequest, cancel: Cancel, onText: (String) -> Unit): Outcome<ChatReply> {
        val tokens = ApiChatOptions.estimatedAttachmentTokens(profile, request)
        val call = when (val built = responseCall(request, messages(request, MessageFormat.RESPONSES), emptyList(), true, tokens)) {
            is Outcome.Failure -> return built
            is Outcome.Success -> built.value
        }
        val text = StringBuilder()
        var refusal = false
        var terminal: JsonObject? = null
        val result = stream(call, cancel) { event, data, _ ->
            when (val type = data?.get("type").str() ?: event) {
                "response.output_text.delta", "response.refusal.delta" -> {
                    if (type == "response.refusal.delta") refusal = true
                    data?.get("delta").str()?.takeIf(String::isNotEmpty)?.let { text.append(it); onText(it) }
                }
                "response.completed", "response.incomplete", "response.failed" -> {
                    terminal = data?.get("response").obj()
                    terminal?.takeIf { it["error"].obj() != null }?.let(::streamError)
                    return@stream false
                }
                "error" -> data?.let { streamError(if (it["error"].obj() != null) it else JsonObject.of("error" to it)) }
            }
            true
        }
        if (result is Outcome.Failure) return result
        val response = terminal ?: return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "поток Responses оборвался без итогового ответа", subject)
        return when (val round = responseRound(response, text.toString(), refusal)) {
            is Outcome.Failure -> round
            is Outcome.Success -> {
                val final = round.value
                if (text.isEmpty() && final.text.isNotEmpty()) onText(final.text)
                Outcome.success(ChatReply(final.text, final.stop, final.reason, ChatUsage.of(final.input, final.output, final.cacheRead)))
            }
        }
    }

    /** Stateless Responses для проектных раундов OpenAI и Grok. */
    private fun responses(request: ChatRequest, tools: List<ToolSpec>, cancel: Cancel, onText: (String) -> Unit, run: (ToolCall) -> ToolResult): Outcome<ChatReply> {
        val context = ToolRoundContext(request, messages(request, MessageFormat.RESPONSES)) { messages(it, MessageFormat.RESPONSES) }
        var attachmentTokens = ApiChatOptions.estimatedAttachmentTokens(profile, request)
        return ToolLoop.run(mutableListOf(), tools, cancel, onText, turn = context.turn { current, history ->
            val input = history.flatMap { if (it is JsonArray) it.items else listOf(it) }
            val call = when (val built = responseCall(current, input, tools, false, attachmentTokens)) {
                is Outcome.Failure -> return@turn built
                is Outcome.Success -> built.value
            }
            val reply = when (val r = json(call, cancel)) {
                is Outcome.Failure -> return@turn r
                is Outcome.Success -> r.value
            }
            if (xaiResponses && request.images.isNotEmpty()) {
                reply["usage"].obj()?.get("input_tokens_details").obj()?.get("image_tokens").long()?.let {
                    attachmentTokens = maxOf(attachmentTokens, it)
                }
            }
            responseRound(reply)
        }, results = { values -> JsonArray(values.map { (call, result) -> JsonObject.of("type" to jstr("function_call_output"), "call_id" to jstr(call.id), "output" to jstr(if (result.isError) "ERROR: ${result.text}" else result.text)) }) },
            execute = run, onUsage = request.onToolRoundUsage, onRequestUsage = request.onRequestUsage, failedRoundLimit = request.failedToolRoundLimit, inputBudget = request.inputBudget)
    }

    private fun responseRound(reply: JsonObject, streamedText: String = "", streamedRefusal: Boolean = false): Outcome<ToolLoop.Round> {
        val status = reply["status"].str()
        if (status !in setOf("completed", "incomplete")) {
            return Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "провайдер не завершил ответ: ${errorMessage(reply) ?: status.orEmpty()}")
        }
        val items = when (val reported = reply["output"]) {
            is JsonArray -> reported
            // xAI может принести текст в delta, а в итоговом событии оставить только usage.
            null -> if (streamedText.isNotEmpty()) JsonArray(emptyList())
                else return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "в ответе Responses нет output")
            else -> return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "неверный массив output Responses")
        }
        val parts = items.items.filter { it.obj()?.get("type").str() == "message" }.flatMap { it.obj()?.get("content").arr() }
        val refused = streamedRefusal || parts.any { it.obj()?.get("type").str() == "refusal" } ||
            reply["incomplete_details"].obj()?.get("reason").str() == "content_filter"
        val text = parts.mapNotNull { p -> p.obj()?.let { it["text"].str() ?: it["refusal"].str() } }.joinToString("").ifEmpty { streamedText }
        val calls = arrayListOf<ToolCall>()
        val useTools = status == "completed" && !refused
        if (useTools) for (value in items.items) {
            val o = value.obj() ?: return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "неверный элемент output")
            if (o["type"].str() != "function_call") continue
            val raw = o["arguments"].str()
            val args = raw?.takeIf { it.length <= 128 * 1024 }?.let { JsonParser().parse(it).valueOrNull() as? JsonObject }
            val id = o["call_id"].str(); val name = o["name"].str()
            if (id == null || name == null || args == null) return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "неверный function_call Responses")
            calls += ToolCall(id, name, args)
        }
        val usage = reply["usage"].obj()
        val stop = if (refused) StopKind.REFUSAL else if (status == "incomplete") StopKind.LENGTH else StopKind.END
        return Outcome.success(ToolLoop.Round(text, stop, status, usage?.get("input_tokens").long(),
            usage?.let { outputTokens(it, MessageFormat.RESPONSES) }, items, calls, useTools,
            usage?.get("input_tokens_details").obj()?.get("cached_tokens").long()))
    }

    companion object {
        private val DEEPSEEK_ASSISTANT_FIELDS = setOf("content", "reasoning_content", "tool_calls")
        const val OPENAI_HOST = "api.openai.com"

        fun stopKind(s: String?): StopKind = when (s) {
            "stop", null -> StopKind.END
            "length" -> StopKind.LENGTH
            "content_filter" -> StopKind.REFUSAL
            else -> StopKind.OTHER
        }
    }
}

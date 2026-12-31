package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonValue
import java.net.URLEncoder

/**
 * Google Gemini по ключу (D-98; `DPmetaApp:D-52`): `models` и
 * `streamGenerateContent?alt=sse`. Ключ — заголовком `x-goog-api-key`, не
 * параметром адреса: адрес попадает в журналы прокси и серверов.
 * Рассуждения модели (`thought`) в текст ответа не попадают.
 */
class GeminiProvider(profile: ApiProfile, key: Secret?, transport: Transport) : HttpProvider(profile, key, transport), ToolChat {
    private val headers = mapOf("content-type" to "application/json")

    private fun secret() = key?.let { SecretHeader("x-goog-api-key", "", it) }

    override fun models(cancel: Cancel): Outcome<List<ModelInfo>> {
        keyMissing()?.let { return it }
        val out = mutableListOf<ModelInfo>()
        var token: String? = null
        repeat(MAX_PAGES) {
            val q = "/models?pageSize=1000" + (token?.let { "&pageToken=" + URLEncoder.encode(it, "UTF-8") }.orEmpty())
            val page = when (val r = json(HttpCall("GET", url(q), headers + ("accept" to "application/json"), null, secret()), cancel)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> r.value
            }
            val models = page["models"] as? JsonArray ?: return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "в списке моделей нет models", subject)
            for (m in models.items) {
                val o = m.obj() ?: continue
                val name = o["name"].str() ?: continue
                if (o["supportedGenerationMethods"].arr().none { it.str() == "generateContent" }) continue
                out += ModelInfo(name.removePrefix("models/"), o["displayName"].str(), o["outputTokenLimit"].long()?.toInt())
            }
            token = page["nextPageToken"].str()?.takeIf { it.isNotEmpty() } ?: return Outcome.success(out)
        }
        return Outcome.success(out)
    }

    override fun chat(request: ChatRequest, cancel: Cancel, onText: (String) -> Unit): Outcome<ChatReply> {
        keyMissing()?.let { return it }
        val model = request.model.removePrefix("models/")
        if (!MODEL.matches(model)) {
            return Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "имя модели Gemini — латиница, цифры и ._-", subject)
        }
        ApiChatOptions.replacementFailure(profile, model)?.let { return it }
        ApiChatOptions.effortFailure(profile, model, request.effort, request.maxOutputTokens)?.let { return it }
        ApiChatOptions.attachmentFailure(profile, request)?.let { return it }
        val messages = contents(request)
        val body = linkedMapOf<String, JsonValue>("contents" to JsonArray(messages))
        request.system?.takeIf { it.isNotBlank() }?.let {
            body["systemInstruction"] = JsonObject.of("parts" to JsonArray(listOf(JsonObject.of("text" to jstr(it)))))
        }
        generationConfig(model, request)?.let { body["generationConfig"] = it }
        (checkContext(request, body, messages) as? Outcome.Failure)?.let { return it }
        val call = HttpCall(
            "POST", url("/models/$model:streamGenerateContent?alt=sse"), headers + ("accept" to "text/event-stream"),
            CanonicalJson.write(JsonObject(body)).toByteArray(Charsets.UTF_8), secret(),
        )
        val text = StringBuilder()
        var stop: String? = null
        var input: Long? = null
        var output: Long? = null
        var cacheRead: Long? = null
        val r = stream(call, cancel) { _, o, _ ->
            if (o == null) return@stream true
            if (o["error"] != null) streamError(o)
            o["promptFeedback"].obj()?.get("blockReason").str()?.let { stop = it }
            val cand = o["candidates"].arr().firstOrNull().obj()
            for (p in cand?.get("content").obj()?.get("parts").arr().orEmpty()) {
                val part = p.obj() ?: continue
                if (part["thought"] == JsonBool(true)) continue
                part["text"].str()?.takeIf { it.isNotEmpty() }?.let {
                    text.append(it)
                    onText(it)
                }
            }
            cand?.get("finishReason").str()?.let { stop = it }
            o["usageMetadata"].obj()?.let { u ->
                inputTokens(u)?.let { input = it }
                outputTokens(u)?.let { output = it }
                u["cachedContentTokenCount"].long()?.let { cacheRead = it }
            }
            true
        }
        if (r is Outcome.Failure) return r
        if (stop == null) return Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "поток оборвался без причины остановки", subject)
        return Outcome.success(ChatReply(text.toString(), stopKind(stop), stop, ChatUsage.of(input, output, cacheRead)))
    }

    /** Function calling Gemini сохраняет исходные parts, включая подписи рассуждений (D-214). */
    override fun chatWithTools(request: ChatRequest, tools: List<ToolSpec>, cancel: Cancel, onText: (String) -> Unit, run: (ToolCall) -> ToolResult): Outcome<ChatReply> {
        if (tools.isEmpty()) return chat(request, cancel, onText)
        keyMissing()?.let { return it }
        val model = request.model.removePrefix("models/")
        if (!MODEL.matches(model)) return Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "недопустимое имя модели Gemini")
        ApiChatOptions.replacementFailure(profile, model)?.let { return it }
        ApiChatOptions.effortFailure(profile, model, request.effort, request.maxOutputTokens)?.let { return it }
        ApiChatOptions.attachmentFailure(profile, request)?.let { return it }
        val generation = generationConfig(model, request)
        val context = ToolRoundContext(request, contents(request), ::contents)
        var serial = 0
        // При сжатии заново кодируются и старые ответы. Их серверные id нужны до конца хода.
        val providerIds = hashMapOf<String, String>()
        return ToolLoop.run(mutableListOf(), tools, cancel, onText, turn = context.turn { current, history ->
            val body = linkedMapOf<String, JsonValue>("contents" to JsonArray(history), "tools" to JsonArray(listOf(JsonObject.of("functionDeclarations" to JsonArray(tools.map(ToolLoop::schema))))))
            current.system?.let { body["systemInstruction"] = JsonObject.of("parts" to JsonArray(listOf(JsonObject.of("text" to jstr(it))))) }
            generation?.let { body["generationConfig"] = it }
            (checkContext(current, body, history) as? Outcome.Failure)?.let { return@turn it }
            val reply = when (val r = json(HttpCall("POST", url("/models/$model:generateContent"), headers, CanonicalJson.write(JsonObject(body)).toByteArray(Charsets.UTF_8), secret()), cancel)) {
                is Outcome.Failure -> return@turn r
                is Outcome.Success -> r.value
            }
            val candidate = reply["candidates"].arr().singleOrNull().obj()
            val content = candidate?.get("content").obj()
            val reason = candidate?.get("finishReason").str()
            if (content == null || reason == null) return@turn Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "нет завершённого ответа Gemini")
            val parts = content["parts"].arr()
            val calls = arrayListOf<ToolCall>()
            val seenIds = hashSetOf<String>()
            for (part in parts) {
                val call = part.obj()?.get("functionCall").obj() ?: continue
                val name = call["name"].str()
                // Gemini может не прислать args у функции без обязательных аргументов.
                val args = if (call["args"] == null || call["args"] == JsonNull) JsonObject.of() else call["args"].obj()
                if (name == null || args == null) return@turn Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "неверный вызов функции Gemini")
                val suppliedId = call["id"].str()
                if (suppliedId != null && (suppliedId.isEmpty() || !seenIds.add(suppliedId))) return@turn Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "повторный id функции Gemini")
                val localId = "gemini-${serial++}"
                if (suppliedId != null) providerIds[localId] = suppliedId
                calls += ToolCall(localId, name, args)
            }
            val text = parts.mapNotNull { p -> p.obj()?.takeIf { it["thought"] != JsonBool(true) }?.get("text").str() }.joinToString("")
            val usage = reply["usageMetadata"].obj()
            Outcome.success(ToolLoop.Round(text, stopKind(reason), reason, usage?.let(::inputTokens), usage?.let(::outputTokens), content, calls,
                reason == "STOP", usage?.get("cachedContentTokenCount").long()))
        }, results = { values -> JsonObject.of("role" to jstr("user"), "parts" to JsonArray(values.map { (call, result) ->
            // id возвращается лишь если он действительно был в functionCall; локальный счётчик не выдаётся за id сервера.
            val fields = linkedMapOf<String, JsonValue>("name" to jstr(call.name), "response" to JsonObject.of("output" to jstr(result.text), "isError" to JsonBool(result.isError)))
            providerIds[call.id]?.let { fields["id"] = jstr(it) }
            JsonObject.of("functionResponse" to JsonObject(fields))
        })) }, execute = run, onUsage = request.onToolRoundUsage, onRequestUsage = request.onRequestUsage,
            failedRoundLimit = request.failedToolRoundLimit, inputBudget = request.inputBudget)
    }

    private fun contents(request: ChatRequest): List<JsonValue> = request.messages.mapIndexed { index, message ->
        if (index == request.messages.lastIndex) content(message, request.images, request.pdfs)
        else content(message, emptyList(), emptyList())
    }

    private fun content(message: ChatMessage, images: List<ChatImage>, pdfs: List<ChatPdf>, includeBytes: Boolean = true): JsonObject = JsonObject.of(
        "role" to jstr(if (message.role == ChatRole.USER) "user" else "model"),
        "parts" to JsonArray(buildList {
            pdfs.forEach { add(inlineData(ChatPdf.MEDIA_TYPE, if (includeBytes) it.base64 else "")) }
            if (images.isEmpty() && pdfs.isEmpty() || message.text.isNotBlank()) add(JsonObject.of("text" to jstr(message.text)))
            images.forEach {
                add(inlineData(it.mediaType, if (includeBytes) it.base64 else ""))
            }
        }),
    )

    private fun inlineData(mimeType: String, bytes: String) =
        JsonObject.of("inlineData" to JsonObject.of("mimeType" to jstr(mimeType), "data" to jstr(bytes)))

    private fun checkContext(request: ChatRequest, body: Map<String, JsonValue>, messages: List<JsonValue>): Outcome<Unit> {
        if (request.inputBudget == null || !request.hasAttachments) return request.checkContext(JsonObject(body))
        val normalized = messages.toMutableList()
        normalized[request.messages.lastIndex] = content(request.messages.last(), request.images, request.pdfs, includeBytes = false)
        val visualTokens = ApiChatOptions.estimatedAttachmentTokens(profile, request)
        return request.checkContext(JsonObject(body + ("contents" to JsonArray(normalized))), visualTokens)
    }

    private fun generationConfig(model: String, request: ChatRequest): JsonObject? {
        val fields = buildMap<String, JsonValue> {
            request.maxOutputTokens?.let { put("maxOutputTokens", JsonNumber.of(it)) }
            request.effort?.let { effort ->
                val budget = ApiChatOptions.geminiThinkingBudget(model, effort)
                val thinking = if (budget != null) JsonObject.of("thinkingBudget" to JsonNumber.of(budget))
                    else JsonObject.of("thinkingLevel" to jstr(effort.uppercase()))
                put("thinkingConfig", thinking)
            }
        }
        return fields.takeIf { it.isNotEmpty() }?.let(::JsonObject)
    }

    private fun inputTokens(usage: JsonObject): Long? =
        usage["promptTokenCount"].long()?.let { it + (usage["toolUsePromptTokenCount"].long() ?: 0) }

    private fun outputTokens(usage: JsonObject): Long? =
        usage["candidatesTokenCount"].long()?.let { it + (usage["thoughtsTokenCount"].long() ?: 0) }

    companion object {
        private const val MAX_PAGES = 10
        private val MODEL = Regex("[A-Za-z0-9._-]{1,128}")

        fun stopKind(s: String?): StopKind = when (s) {
            "STOP" -> StopKind.END
            "MAX_TOKENS" -> StopKind.LENGTH
            "SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII", "IMAGE_SAFETY", "OTHER_BLOCK" -> StopKind.REFUSAL
            else -> StopKind.OTHER
        }
    }
}

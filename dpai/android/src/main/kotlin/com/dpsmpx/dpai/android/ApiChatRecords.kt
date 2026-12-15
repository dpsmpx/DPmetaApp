package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.ApiProfileBook
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.ids.CorrelationId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.providers.ChatBook
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatPdf
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.ui.DraftCipher
import java.util.Base64

/** В API-чате проекта приложение наблюдает все свои вызовы, в том числе ход без инструментов. */
internal fun ChatTools.Recorder.projectSummary(): ChatTools = snapshot() ?: ChatTools(0, 0, emptyList())

/** Импорт ещё не запускал модель. Прерывание отмечаем только для реально начатого хода. */
internal fun Conversation.needsRecovery(queued: Boolean): Boolean {
    val last = entries.lastOrNull() ?: return false
    return (project != null || queued) && !last.imported && last.role == com.dpsmpx.dpai.providers.ChatRole.USER
}

internal fun Conversation.textTransfer(): Conversation {
    val scope = ApiChatAccess.TEXT.scope(requireNotNull(project).value)
    return copy(entries = entries.map { it.copy(contextScope = scope) })
}

/** История и очередь фиксируются одной заменой документа. Недоступный шифротекст можно сохранить целиком. */
internal class ApiChatRecords(private val documents: DocumentStore, private val cipher: DraftCipher) {
    data class Stored(val chats: List<Conversation>, val queued: Map<CorrelationId, String> = emptyMap())

    fun read(): Outcome<Stored> = documents.read(KEY).then { saved ->
        if (saved == null) Outcome.success(Stored(emptyList())) else decode(saved.content)
    }

    fun write(chats: List<Conversation>, queued: Map<CorrelationId, String>, required: CorrelationId? = null): Outcome<Unit> {
        val retained = chats.filter { it.id in queued }
        if (retained.size != queued.size || retained.size > ChatBook.MAX_CONVERSATIONS) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "отложенные сообщения не помещаются в историю разговоров")
        }
        // Не строим копии многомегабайтного JSON, если уже одни шифротексты превышают предел.
        if (queued.values.sumOf { it.length.toLong() } > JsonParser.Limits().maxChars) {
            return Outcome.failure(DiagCode.JSON_TOO_LARGE, "освободите место в очереди или уменьшите вложения")
        }
        val others = chats.filter { it.id !in queued && (it.entries.isNotEmpty() || it.project != null) }
            .takeLast(ChatBook.MAX_CONVERSATIONS - retained.size).mapTo(hashSetOf(), Conversation::id)
        if (required != null && required !in queued && required !in others) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "освободите место в очереди, чтобы сохранить этот разговор")
        }
        val history = ChatBook.toJson(chats.filter { it.id in queued || it.id in others })
        val document = if (queued.isEmpty()) history else JsonObject(
            linkedMapOf(*FormatHeader.write(FORMAT, 1), "history" to history,
                "queued" to JsonObject(queued.mapKeys { it.key.value }.mapValues { JsonString(it.value) })),
        )
        return documents.write(KEY, document).map { }
    }

    private fun decode(json: JsonObject): Outcome<Stored> {
        if (json["format"] == JsonString(ChatBook.FORMAT)) return ChatBook.fromJson(json).map { Stored(it) }
        val diagnostics = DiagnosticCollector()
        val fields = JsonFields(json, "$", diagnostics)
        FormatHeader.read(fields, FORMAT, 1..1, diagnostics) ?: return Outcome.Failure(diagnostics.all)
        val history = fields.raw("history") ?: return Outcome.Failure(diagnostics.all)
        val entries = fields.raw("queued") as? JsonObject ?: return invalid()
        fields.finish()
        if (diagnostics.hasErrors) return Outcome.Failure(diagnostics.all)
        return ChatBook.fromJson(history).then { chats ->
            val known = chats.mapTo(hashSetOf(), Conversation::id)
            val queued = linkedMapOf<CorrelationId, String>()
            for ((key, value) in entries.fields) {
                val id = IdKinds.CORRELATION.parse(key).valueOrNull() ?: return invalid()
                if (id !in known || value !is JsonString) return invalid()
                queued[id] = value.value
            }
            Outcome.success(Stored(chats, queued))
        }
    }

    fun seal(id: CorrelationId, submission: ModelsStore.Submission): Outcome<String> {
        com.dpsmpx.dpai.providers.ApiChatOptions.binaryAttachmentFailure(submission.images, submission.pdfs)?.let { return it }
        if (submission.mediaRevisions.any { submission.project == null || !HASH.matches(it) }) return invalid()
        val data = linkedMapOf<String, JsonValue>(
            "question" to JsonString(submission.question),
            "profile" to ApiProfileBook.toJson(listOf(submission.profile)),
            "files" to JsonArray(submission.attachments.map { file ->
                JsonObject(linkedMapOf<String, JsonValue>("name" to JsonString(file.name), "text" to JsonString(file.text)).apply {
                    file.projectRevision?.let { put("projectRevision", JsonString(it)) }
                })
            }),
        )
        submission.project?.let { data["project"] = JsonString(it.value) }
        submission.model?.let { data["model"] = JsonString(it) }
        submission.effort?.let { data["effort"] = JsonString(it) }
        submission.handoverRevision?.let { data["handoverRevision"] = JsonString(it) }
        fun JsonObject.bound(revision: String?) = if (revision == null) this
            else JsonObject(fields + ("projectRevision" to JsonString(revision)))
        fun imageJson(it: ChatImage) = JsonObject.of("name" to JsonString(it.name), "mediaType" to JsonString(it.mediaType),
            "width" to JsonNumber.of(it.width), "height" to JsonNumber.of(it.height), "data" to JsonString(it.base64)).bound(it.projectRevision)
        fun pdfJson(it: ChatPdf) = JsonObject.of("name" to JsonString(it.name),
            "pages" to JsonNumber.of(it.pages), "data" to JsonString(it.base64)).bound(it.projectRevision)
        submission.image?.let { data["image"] = imageJson(it) }
        submission.pdf?.let { data["pdf"] = pdfJson(it) }
        if (submission.additionalImages.isNotEmpty()) data["additionalImages"] = JsonArray(submission.additionalImages.map(::imageJson))
        if (submission.additionalPdfs.isNotEmpty()) data["additionalPdfs"] = JsonArray(submission.additionalPdfs.map(::pdfJson))
        return cipher.seal(record(id), CanonicalJson.write(JsonObject(data)).toByteArray(Charsets.UTF_8))
            .map { Base64.getEncoder().encodeToString(it) }
    }

    fun open(id: CorrelationId, stored: String): Outcome<ModelsStore.Submission> {
        val bytes = try { Base64.getDecoder().decode(stored) } catch (_: IllegalArgumentException) { return invalid() }
        return cipher.open(record(id), bytes).then { JsonParser().parse(it.toString(Charsets.UTF_8)) }.then(::submission)
    }

    private fun submission(json: JsonValue): Outcome<ModelsStore.Submission> {
        val diagnostics = DiagnosticCollector()
        val fields = JsonFields.root(json, diagnostics) ?: return Outcome.Failure(diagnostics.all)
        val question = fields.string("question") ?: return Outcome.Failure(diagnostics.all)
        val profile = fields.raw("profile")?.let { ApiProfileBook.fromJson(it).valueOrNull()?.singleOrNull() } ?: return invalid()
        val project = fields.optString("project")?.let { IdKinds.PROJECT.parse(it).valueOrNull() ?: return invalid() }
        val model = fields.optString("model")
        val effort = fields.optString("effort")
        val handover = fields.optString("handoverRevision")
        fun readImage(item: JsonFields): ChatImage? {
            val name = item.string("name") ?: return null
            val media = item.string("mediaType") ?: return null
            val width = item.int("width") ?: return null
            val height = item.int("height") ?: return null
            val bytes = item.string("data") ?: return null
            val revision = item.optString("projectRevision")
            if (revision != null && (project == null || !HASH.matches(revision))) return null
            item.finish()
            val image = ChatImage.fromBase64(name, media, width, height, bytes).valueOrNull() ?: return null
            return if (revision == null) image else image.fromProject(revision)
        }
        fun readPdf(item: JsonFields): ChatPdf? {
            val name = item.string("name") ?: return null
            val pages = item.int("pages") ?: return null
            val bytes = item.string("data") ?: return null
            val revision = item.optString("projectRevision")
            if (revision != null && (project == null || !HASH.matches(revision))) return null
            item.finish()
            val pdf = ChatPdf.fromBase64(name, pages, bytes).valueOrNull() ?: return null
            return if (revision == null) pdf else pdf.fromProject(revision)
        }
        val image = fields.optObj("image")?.let { readImage(it) ?: return invalid() }
        val pdf = fields.optObj("pdf")?.let { readPdf(it) ?: return invalid() }
        fun extras(key: String): List<JsonValue>? {
            val raw = fields.raw(key, required = false) ?: return emptyList()
            return (raw as? JsonArray)?.items?.takeIf { it.size <= com.dpsmpx.dpai.providers.ApiChatOptions.MAX_BINARY_ATTACHMENTS }
        }
        val rawImages = extras("additionalImages") ?: return invalid()
        val rawPdfs = extras("additionalPdfs") ?: return invalid()
        if (rawImages.size + rawPdfs.size + (if (image == null) 0 else 1) + (if (pdf == null) 0 else 1) >
            com.dpsmpx.dpai.providers.ApiChatOptions.MAX_BINARY_ATTACHMENTS) return invalid()
        val additionalImages = rawImages.mapIndexed { i, raw ->
            readImage(JsonFields(raw as? JsonObject ?: return invalid(), "$.additionalImages[$i]", diagnostics)) ?: return invalid()
        }
        val additionalPdfs = rawPdfs.mapIndexed { i, raw ->
            readPdf(JsonFields(raw as? JsonObject ?: return invalid(), "$.additionalPdfs[$i]", diagnostics)) ?: return invalid()
        }
        val images = listOfNotNull(image) + additionalImages
        val pdfs = listOfNotNull(pdf) + additionalPdfs
        if (com.dpsmpx.dpai.providers.ApiChatOptions.binaryAttachmentFailure(images, pdfs) != null) return invalid()
        val items = fields.array("files")?.items ?: return Outcome.Failure(diagnostics.all)
        if (items.size > ChatAttachments.MAX_FILES) return invalid()
        val attachments = items.mapIndexed { index, item ->
            val file = JsonFields(item as? JsonObject ?: return invalid(), "$.files[$index]", diagnostics)
            val name = file.string("name") ?: return Outcome.Failure(diagnostics.all)
            val text = file.string("text") ?: return Outcome.Failure(diagnostics.all)
            val revision = file.optString("projectRevision")
            if (revision != null && (project == null || !HASH.matches(revision))) return invalid()
            file.finish()
            ChatFileAttachments.Entry(name, text, revision)
        }
        fields.finish()
        if (diagnostics.hasErrors) return Outcome.Failure(diagnostics.all)
        return ChatAttachments.checkedMessage(chatQuestion(question, images, pdfs), attachments.map(ChatFileAttachments.Entry::part), ChatBook.MAX_TEXT)
            .map { ModelsStore.Submission(question, it, attachments, profile, project, model, effort, handover, image, pdf, additionalImages, additionalPdfs) }
    }

    private fun record(id: CorrelationId) = "$FORMAT:1:${id.value}"

    private fun invalid(message: String = "отложенные сообщения не прочитаны") =
        Outcome.failure(DiagCode.STORAGE_CORRUPTED, message)

    companion object {
        private const val KEY = "api-chats"
        private const val FORMAT = "dpai.api-chat-records"
        private val HASH = Regex("[0-9a-f]{64}")
    }
}

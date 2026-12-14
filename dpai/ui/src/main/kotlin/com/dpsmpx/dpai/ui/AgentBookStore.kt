package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpai.storage.document.DocumentStore
import java.util.Base64

class AgentBookStore(
    private val docs: DocumentStore, private val cipher: DraftCipher,
    private val revision: String, private val profile: ContextProfile,
) {
    data class Saved(val book: AgentBook, val hash: String?)
    private val record = "dpai.agent-book:1:$revision"

    fun load(): Outcome<Saved> = synchronized(lock) {
        val read = docs.read(revision)
        if (read is Outcome.Failure) return@synchronized read
        val doc = read.valueOrNull() ?: return@synchronized Outcome.success(Saved(AgentBook(), null))
        val data = doc.content
        if (doc.fromLastKnownGood || read.diagnostics.isNotEmpty() || data["version"] != json(1) ||
            data["format"] != json("dpai.agent-book")) return@synchronized corrupt()
        val sealed = (data["sealed"] as? JsonString)?.value ?: return@synchronized corrupt()
        if (sealed.length > 2_000_000) return@synchronized corrupt()
        val bytes = try { Base64.getDecoder().decode(sealed) } catch (_: IllegalArgumentException) { return@synchronized corrupt() }
        cipher.open(record, bytes).then { raw ->
            val obj = JsonParser().parse(raw.toString(Charsets.UTF_8)).valueOrNull() as? JsonObject ?: return@then corrupt()
            val book = decode(obj) ?: return@then corrupt()
            book.checked(profile).map { Saved(book, doc.hash.hex) }
        }
    }

    fun save(book: AgentBook, expected: String?, verified: Map<String, AgentAcceptance> = emptyMap(),
             read: ((String, Long) -> Outcome<ByteArray>)? = null,
             stillCurrent: () -> Outcome<Unit> = { Outcome.success(Unit) }): Outcome<Unit> {
        val checked = book.checked(profile)
        if (checked is Outcome.Failure) return checked
        // Чтение по SFTP не должно удерживать общий замок всех проектов.
        if (verified.isNotEmpty()) {
            if (read == null) return Outcome.failure(DiagCode.STATE_CONFLICT, "Нет доступа к проверенным файлам")
            val confirmed = AgentAcceptance.confirm(book, requireNotNull(checked.valueOrNull()), revision, profile, verified) { path, limit ->
                stillCurrent().then { read(path, limit) }
            }
            if (confirmed is Outcome.Failure) return confirmed
        }
        return stillCurrent().then { commit(book, expected, verified.keys) }
    }

    private fun commit(book: AgentBook, expected: String?, verified: Set<String>): Outcome<Unit> = synchronized(lock) {
        val old = load()
        if (old is Outcome.Failure) return@synchronized old
        val previous = requireNotNull(old.valueOrNull())
        if (previous.hash != expected)
            return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "Записи изменились в другом чате. Откройте их заново")
        for ((id, result) in book.results) {
            if (id in book.checks && id !in verified && (previous.book.results[id] != result ||
                previous.book.checks[id] != book.checks[id] || previous.book.plan != book.plan))
                return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "Повторите проверку файлов шага $id")
        }
        if (book == AgentBook()) return@synchronized docs.delete(revision)
        cipher.seal(record, CanonicalJson.write(encode(book)).toByteArray(Charsets.UTF_8)).then { bytes ->
            val sealed = Base64.getEncoder().encodeToString(bytes)
            if (sealed.length > 2_000_000) return@then Outcome.failure(DiagCode.VALUE_INVALID, "Уменьшите объём записей")
            docs.write(revision, JsonObject.of("format" to json("dpai.agent-book"), "version" to json(1),
                "sealed" to json(sealed))).map { }
        }
    }

    private fun encode(book: AgentBook) = JsonObject(buildMap {
        put("goal", json(book.goal))
        put("plan", json(book.plan))
        put("results", JsonObject(book.results.mapValues { json(it.value) }))
        put("notes", JsonObject(book.notes.mapValues { json(it.value) }))
        put("skills", JsonObject(book.skills.mapValues { (_, skill) ->
            JsonObject.of("description" to json(skill.description), "body" to json(skill.body))
        }))
        if (book.checks.isNotEmpty()) put("checks", JsonObject(book.checks.mapValues { json(it.value) }))
        if (book.checkpoints.isNotEmpty()) put("checkpoints", JsonObject(book.checkpoints.mapValues { (_, point) ->
            JsonObject.of("progress" to json(point.progress), "next" to json(point.next))
        }))
    })

    private fun decode(obj: JsonObject): AgentBook? = runCatching {
        fun texts(key: String) = (obj[key] as JsonObject).fields.mapValues { (it.value as JsonString).value }
        val skills = (obj["skills"] as JsonObject).fields.mapValues { (name, value) ->
            val s = value as JsonObject
            AgentSkill(name, (s["description"] as JsonString).value, (s["body"] as JsonString).value)
        }
        val points = (obj["checkpoints"] as? JsonObject)?.fields.orEmpty().mapValues { (_, value) ->
            val p = value as JsonObject
            AgentCheckpoint((p["progress"] as JsonString).value, (p["next"] as JsonString).value)
        }
        AgentBook((obj["goal"] as JsonString).value, (obj["plan"] as JsonString).value, texts("results"), texts("notes"), skills, points,
            if (obj["checks"] == null) emptyMap() else texts("checks"))
            .also { require(encode(it) == obj) }
    }.getOrNull()

    private fun corrupt() = Outcome.failure(DiagCode.STORAGE_CORRUPTED, "Не удалось прочитать записи агента. Исходная копия сохранена")
    private companion object { val lock = Any() }
}

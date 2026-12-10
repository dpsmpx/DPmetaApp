package com.dpsmpx.dpai.storage.document

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.diagnostics.Severity
import com.dpsmpx.dpai.core.hashing.ContentHash
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.storage.migration.Migrator
import com.dpsmpx.dpai.storage.vfs.Vfs
import java.io.IOException
import java.nio.charset.CharacterCodingException

/** Прочитанный документ; [fromLastKnownGood] — основная версия была испорчена или недописана. */
data class StoredDocument(val content: JsonObject, val hash: ContentHash, val fromLastKnownGood: Boolean)

/**
 * Документы «ключ → JSON» с атомарной заменой и last known good (D-24;
 * ТЗ, §5.1, §71).
 *
 * Запись: временный файл → fsync → прежняя целая версия становится `.prev`
 * → временный файл становится основным → fsync каталога. Прерванная в
 * любой точке запись оставляет прежнюю или новую версию, но не смесь
 * (`DocumentStoreTest`). Каждая версия хранится в конверте `dpai.stored`
 * с хешем содержимого: испорченный файл не читается как верный.
 *
 * Чтение: основная версия, если цела; иначе — дописанная, но не
 * переименованная новая (`.tmp`, если цела); иначе — прежняя (`.prev`) с
 * предупреждением `STORAGE_RECOVERED_LKG`. Ничего целого, хотя что-то
 * было, — `STORAGE_CORRUPTED`.
 */
class DocumentStore(private val vfs: Vfs, private val dir: String) {
    // Несколько экземпляров над одним Vfs/каталогом разделяют атомарную операцию (C-09).
    private val lock = synchronized(LOCKS) { LOCKS.getOrPut(vfs) { mutableMapOf() }.getOrPut(dir) { Any() } }

    fun keys(): List<String> = synchronized(lock) { keysLocked() }

    private fun keysLocked(): List<String> = try {
        // После сбоя основного имени может ещё не быть (C-09): read восстанавливает tmp/prev.
        vfs.list(dir).map { it.removeSuffix(TMP).removeSuffix(PREV) }.filter { KEY.matches(it) }.distinct().sorted()
    } catch (_: IOException) {
        emptyList()
    }

    fun write(key: String, content: JsonObject): Outcome<ContentHash> = synchronized(lock) { writeLocked(key, content) }

    private fun writeLocked(key: String, content: JsonObject): Outcome<ContentHash> {
        checkKey(key)?.let { return it }
        if (!withinDepth(content, JsonParser.Limits().maxDepth - 1)) {
            return Outcome.failure(DiagCode.JSON_TOO_DEEP, "документ глубже предела чтения; прежняя версия сохранена", key)
        }
        val (bytes, hash) = try {
            encode(content)
        } catch (_: CharacterCodingException) {
            return Outcome.failure(DiagCode.JSON_SYNTAX, "некорректная строка Unicode; прежняя версия сохранена", key)
        }
        // Не заменяем читаемую версию документом, который reader затем отвергнет (C-21).
        if (bytes.toString(Charsets.UTF_8).length > JsonParser.Limits().maxChars) {
            return Outcome.failure(DiagCode.JSON_TOO_LARGE, "документ больше предела чтения; прежняя версия сохранена", key)
        }
        val main = Vfs.join(dir, key)
        val tmp = "$main$TMP"
        return try {
            vfs.mkdirs(dir)
            // Не усекать единственный целый tmp, оставшийся после предыдущего отказа.
            val intact = promoteReadable(main)
            vfs.write(tmp, bytes)
            vfs.fsync(tmp)
            // Испорченную основную версию не делаем «прежней».
            if (intact) vfs.rename(main, "$main$PREV")
            vfs.rename(tmp, main)
            vfs.fsyncDir(dir)
            Outcome.success(hash)
        } catch (e: IOException) {
            Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "запись документа не завершена", e, key))
        }
    }

    /**
     * Сначала закрепить последнюю читаемую версию под основным именем.
     * Порядок совпадает с readLocked. Нормальная запись не добавляет fsync.
     * При отказе до fsyncDir старое имя всё ещё может пережить сбой, поэтому
     * следующий временный файл создаётся только после фиксации каталога.
     */
    private fun promoteReadable(main: String): Boolean {
        if (decode(vfs.read(main)) != null) return true
        for (candidate in listOf("$main$TMP", "$main$PREV")) {
            if (decode(vfs.read(candidate)) == null) continue
            vfs.fsync(candidate)
            vfs.rename(candidate, main)
            vfs.fsyncDir(dir)
            return true
        }
        return false
    }

    fun read(key: String): Outcome<StoredDocument?> = synchronized(lock) { readLocked(key) }

    private fun readLocked(key: String): Outcome<StoredDocument?> {
        checkKey(key)?.let { return it }
        val main = Vfs.join(dir, key)
        return try {
            val candidates = listOf(main, "$main$TMP", "$main$PREV")
            var sawAny = false
            for ((i, c) in candidates.withIndex()) {
                val bytes = vfs.read(c) ?: continue
                sawAny = true
                val doc = decode(bytes) ?: continue
                if (i == 0) return Outcome.success(StoredDocument(doc.first, doc.second, fromLastKnownGood = false))
                val warn = Diagnostic.warning(
                    DiagCode.STORAGE_RECOVERED_LKG,
                    if (c.endsWith(PREV)) "основная версия испорчена или недописана — прочитана прежняя" else "прочитана дописанная, но не переименованная версия",
                    key,
                )
                return Outcome.success(StoredDocument(doc.first, doc.second, fromLastKnownGood = c.endsWith(PREV)), listOf(warn))
            }
            if (sawAny) Outcome.failure(DiagCode.STORAGE_CORRUPTED, "ни одна версия документа не цела", key) else Outcome.success(null)
        } catch (e: IOException) {
            Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "чтение документа не удалось", e, key))
        }
    }

    /**
     * Удалить документ со всеми версиями. Сначала прежняя и недописанная,
     * основная — последней: прерванное удаление оставляет документ
     * читаемым, а не воскрешает прежнюю версию (D-24).
     */
    fun delete(key: String): Outcome<Unit> = synchronized(lock) { deleteLocked(key) }

    private fun deleteLocked(key: String): Outcome<Unit> {
        checkKey(key)?.let { return it }
        val main = Vfs.join(dir, key)
        return try {
            // Иначе удаление tmp/prev могло бы оставить только испорченный main.
            promoteReadable(main)
            var removedFallback = false
            for (p in listOf("$main$PREV", "$main$TMP")) {
                if (vfs.exists(p)) {
                    vfs.delete(p)
                    removedFallback = true
                }
            }
            // Не допускать возвращения прежней версии при частичном сохранении удаления.
            if (removedFallback) vfs.fsyncDir(dir)
            if (vfs.exists(main)) vfs.delete(main)
            vfs.fsyncDir(dir)
            Outcome.success(Unit)
        } catch (e: IOException) {
            Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "удаление документа не завершено", e, key))
        }
    }

    /**
     * Чтение с миграцией до текущей версии формата (ТЗ, §62): старый документ
     * переводится по цепочке, проверяется и атомарно заменяется; прежняя
     * версия остаётся `.prev` — точкой отката.
     */
    fun readMigrated(key: String, migrator: Migrator): Outcome<StoredDocument?> = synchronized(lock) { readMigratedLocked(key, migrator) }

    private fun readMigratedLocked(key: String, migrator: Migrator): Outcome<StoredDocument?> {
        val read = read(key)
        val doc = (read as? Outcome.Success)?.value ?: return read
        return when (val m = migrator.migrate(doc.content)) {
            is Outcome.Failure -> Outcome.Failure(read.diagnostics + m.diagnostics)
            is Outcome.Success ->
                if (m.value.applied.isEmpty()) {
                    read
                } else {
                    when (val w = write(key, m.value.document)) {
                        is Outcome.Failure -> Outcome.Failure(read.diagnostics + m.diagnostics + w.diagnostics)
                        is Outcome.Success -> Outcome.success(
                            StoredDocument(m.value.document, w.value, doc.fromLastKnownGood),
                            read.diagnostics + m.diagnostics,
                        )
                    }
                }
        }
    }

    private fun checkKey(key: String): Outcome.Failure? =
        if (KEY.matches(key)) null else Outcome.failure(DiagCode.VALUE_INVALID, "неверный ключ документа", key)

    companion object {
        private val LOCKS = java.util.WeakHashMap<Vfs, MutableMap<String, Any>>()

        const val FORMAT = "dpai.stored"
        const val VERSION = 1
        private const val TMP = ".tmp"
        private const val PREV = ".prev"
        private val KEY = Regex("[a-z0-9][a-z0-9_-]{0,63}")

        /** С учётом внешнего конверта; остановка до рекурсии канонического writer. */
        private fun withinDepth(value: JsonValue, remaining: Int): Boolean = when (value) {
            is JsonObject -> remaining > 0 && value.fields.values.all { withinDepth(it, remaining - 1) }
            is JsonArray -> remaining > 0 && value.items.all { withinDepth(it, remaining - 1) }
            else -> true
        }

        internal fun encode(content: JsonObject): Pair<ByteArray, ContentHash> {
            val hash = Hashing.sha256(content)
            val envelope = JsonObject(
                linkedMapOf(*FormatHeader.write(FORMAT, VERSION), "sha256" to JsonString(hash.toString()), "content" to content),
            )
            return (CanonicalJson.write(envelope) + "\n").encodeToByteArray(throwOnInvalidSequence = true) to hash
        }

        /** Конверт цел: формат, версия, хеш содержимого сходятся. Иначе — `null`. */
        internal fun decode(bytes: ByteArray?): Pair<JsonObject, ContentHash>? {
            if (bytes == null) return null
            val text = try {
                bytes.decodeToString(throwOnInvalidSequence = true)
            } catch (_: CharacterCodingException) {
                return null
            }
            val value = JsonParser().parse(text).valueOrNull() ?: return null
            val diags = DiagnosticCollector()
            val f = JsonFields.root(value, diags) ?: return null
            FormatHeader.read(f, FORMAT, VERSION..VERSION, diags) ?: return null
            val declared = f.string("sha256")?.let { ContentHash.parse(it).valueOrNull() }
            val content = f.raw("content") as? JsonObject
            f.finish()
            if (diags.all.any { it.severity == Severity.ERROR } || declared == null || content == null) return null
            return if (Hashing.sha256(content) == declared) content to declared else null
        }
    }
}

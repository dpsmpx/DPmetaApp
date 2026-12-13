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
import com.dpsmpx.dpai.storage.migration.Migrator
import com.dpsmpx.dpai.storage.vfs.Vfs
import java.io.IOException
import java.nio.charset.CharacterCodingException

/** Прочитанный документ; [fromLastKnownGood] — основная версия была испорчена или недописана. */
data class StoredDocument(val content: JsonObject, val hash: ContentHash, val fromLastKnownGood: Boolean)

/** Ревизия включает исходные байты всех трёх версий, не только читаемый JSON. */
data class RecoveryReview(val revision: String, val content: JsonObject?, val rawSizes: List<Int?> = emptyList())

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
            val intact = promoteReadable(main, bytes)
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
    private fun promoteReadable(main: String, replacement: ByteArray? = null): Boolean {
        val existing = vfs.read(main)
        // Точное совпадение с только что проверенным конвертом исключает повторный разбор.
        // Сама замена, сохранение .prev и обе синхронизации обязательны даже в этом случае.
        if ((replacement != null && existing.contentEquals(replacement)) || decode(existing) != null) return true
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

    /** Только имена архивов заданного документа; содержимое читается по явному выбору. */
    fun recoveryArchives(key: String): Outcome<List<String>> = synchronized(lock) {
        checkKey(key)?.let { return@synchronized it }
        val prefix = "$key.recovery-"
        try {
            val revisions = vfs.listDirectories(dir).filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix) }.filter { REVISION.matches(it) }.distinct().sorted()
            Outcome.success(revisions)
        } catch (e: IOException) {
            Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "список архивов недоступен", e, key))
        }
    }

    /** Проверяем все исходные версии по ревизии до выдачи ZIP. Неполные архивы не выгружаются. */
    fun exportRecoveryArchive(key: String, revision: String): Outcome<ByteArray> = synchronized(lock) {
        checkKey(key)?.let { return@synchronized it }
        if (!REVISION.matches(revision))
            return@synchronized Outcome.failure(DiagCode.VALUE_INVALID, "неверная ревизия архива", key)
        val archive = Vfs.join(dir, "$key.recovery-$revision")
        val names = listOf("main", "tmp", "prev")
        try {
            if (vfs.isSymlink(archive))
                return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "архив является ссылкой", key)
            val versions = names.map { name ->
                val path = Vfs.join(archive, name)
                if (vfs.isSymlink(path))
                    return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "версия архива является ссылкой", key)
                if ((vfs.size(path) ?: 0L) > MAX_RECOVERY_BYTES.toLong())
                    return@synchronized Outcome.failure(DiagCode.JSON_TOO_LARGE, "версия архива превышает предел", key)
                val bytes = vfs.readRange(path, 0, MAX_RECOVERY_BYTES + 1)
                if (bytes != null && bytes.size > MAX_RECOVERY_BYTES)
                    return@synchronized Outcome.failure(DiagCode.JSON_TOO_LARGE, "версия архива превышает предел", key)
                bytes
            }
            if (versions.all { it == null } || recoveryRevision(key, versions) != revision)
                return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "архив неполон или изменён", key)
            val out = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(out).use { zip ->
                fun entry(name: String, bytes: ByteArray) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                val manifest = buildString {
                    appendLine("dpai.queue-recovery-export v1")
                    appendLine("key=$key")
                    appendLine("revision=$revision")
                    for ((i, name) in names.withIndex()) {
                        val bytes = versions[i]
                        appendLine("$name " + (bytes?.let { "${it.size} ${Hashing.sha256(it).hex}" } ?: "absent"))
                    }
                }
                entry("manifest.txt", manifest.encodeToByteArray())
                for ((i, name) in names.withIndex()) versions[i]?.let { entry(name, it) }
            }
            Outcome.success(out.toByteArray())
        } catch (e: IOException) {
            Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "выгрузка архива не завершена", e, key))
        }
    }

    private fun recoveryRevision(key: String, versions: List<ByteArray?>): String =
        Hashing.sha256(key + "\n" + versions.joinToString("\n") {
            it?.let { bytes -> Hashing.sha256(bytes).hex } ?: "-"
        }).hex

    private data class RecoverySource(val review: RecoveryReview, val versions: List<ByteArray?>)

    /** Только чтение: возвращаем старую версию для сверки человеком, не продвигаем её. */
    fun reviewLastKnownGood(key: String, acceptCurrent: (JsonObject) -> Boolean = { false },
                            allowUnreadable: Boolean = false): Outcome<RecoveryReview> = synchronized(lock) {
        when (val source = recoverySource(key, acceptCurrent, allowUnreadable)) {
            is Outcome.Failure -> source
            is Outcome.Success -> Outcome.success(source.value.review)
        }
    }

    private fun recoverySource(key: String, acceptCurrent: (JsonObject) -> Boolean, allowUnreadable: Boolean): Outcome<RecoverySource> {
        checkKey(key)?.let { return it }
        val main = Vfs.join(dir, key)
        return try {
            val versions = listOf(main, "$main$TMP", "$main$PREV").map { path ->
                if (vfs.isSymlink(path) || vfs.isDirectory(path))
                    return Outcome.failure(DiagCode.STORAGE_CORRUPTED, "версия не является обычным файлом", key)
                if ((vfs.size(path) ?: 0L) > MAX_RECOVERY_BYTES.toLong())
                    return Outcome.failure(DiagCode.JSON_TOO_LARGE, "версия слишком велика для ручной сверки", key)
                val bytes = vfs.readRange(path, 0, MAX_RECOVERY_BYTES + 1)
                if (bytes != null && bytes.size > MAX_RECOVERY_BYTES)
                    return Outcome.failure(DiagCode.JSON_TOO_LARGE, "версия слишком велика для ручной сверки", key)
                bytes
            }
            val current = decode(versions[0]) ?: decode(versions[1])
            val previous = decode(versions[2])
            val candidate = if (current == null) previous else current.takeIf { acceptCurrent(it.first) }
            // Только полностью нечитаемые конверты, не отсутствующий или читаемый документ.
            val rawOnly = allowUnreadable && current == null && previous == null && versions.any { it != null }
            if (candidate == null && !rawOnly) {
                Outcome.failure(DiagCode.STATE_CONFLICT, "нет версии, допустимой для ручной сверки", key)
            } else {
                val revision = recoveryRevision(key, versions)
                Outcome.success(RecoverySource(RecoveryReview(revision, candidate?.first, versions.map { it?.size }), versions))
            }
        } catch (e: IOException) {
            Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "сверка версий не удалась", e, key))
        }
    }

    /**
     * Явное завершение сверки: сначала неизменяемая копия всех исходных байтов,
     * затем новая версия. Не вызываем promoteReadable: прежняя версия ни в
     * одной промежуточной точке не должна стать текущей.
     * Ревизия защищает от смены даже нечитаемой основной версии после просмотра.
     */
    fun replaceLastKnownGood(key: String, revision: String, replacement: JsonObject,
                             acceptCurrent: (JsonObject) -> Boolean = { false }, allowUnreadable: Boolean = false): Outcome<ContentHash> = synchronized(lock) {
        val source = when (val read = recoverySource(key, acceptCurrent, allowUnreadable)) {
            is Outcome.Failure -> return@synchronized read
            is Outcome.Success -> read.value
        }
        if (revision != source.review.revision)
            return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "версии изменились; повторите сверку", key)
        if (!withinDepth(replacement, JsonParser.Limits().maxDepth - 1))
            return@synchronized Outcome.failure(DiagCode.JSON_TOO_DEEP, "документ глубже предела чтения", key)
        val (bytes, hash) = try {
            encode(replacement)
        } catch (_: CharacterCodingException) {
            return@synchronized Outcome.failure(DiagCode.JSON_SYNTAX, "некорректная строка Unicode", key)
        }
        if (bytes.size > MAX_RECOVERY_BYTES)
            return@synchronized Outcome.failure(DiagCode.JSON_TOO_LARGE, "замена слишком велика для ручной сверки", key)
        val main = Vfs.join(dir, key)
        val archive = "$main.recovery-$revision"
        try {
            if (vfs.isSymlink(archive) || vfs.exists(archive))
                return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "архив сверки не является каталогом", key)
            vfs.mkdirs(archive)
            vfs.fsyncDir(dir)
            val names = listOf("main", "tmp", "prev")
            for ((index, name) in names.withIndex()) {
                val original = source.versions[index]
                val path = Vfs.join(archive, name)
                val part = "$path.part"
                if (vfs.isSymlink(path) || vfs.isDirectory(path) || vfs.isSymlink(part) || vfs.isDirectory(part))
                    return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "архив содержит ссылку или каталог вместо файла", key)
                if ((vfs.size(path) ?: 0L) > MAX_RECOVERY_BYTES.toLong())
                    return@synchronized Outcome.failure(DiagCode.JSON_TOO_LARGE, "версия архива превышает предел", key)
                val saved = vfs.readRange(path, 0, MAX_RECOVERY_BYTES + 1)
                if (saved != null && (original == null || !saved.contentEquals(original)))
                    return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "архив сверки не совпадает; исходник не изменён", key)
                if (original == null) continue
                if (saved == null) {
                    vfs.write(part, original)
                    vfs.fsync(part)
                    val written = vfs.readRange(part, 0, MAX_RECOVERY_BYTES + 1)
                    if (written == null || !written.contentEquals(original))
                        return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "временная копия архива не совпадает; исходник не изменён", key)
                    vfs.rename(part, path)
                }
                vfs.fsync(path)
            }
            vfs.fsyncDir(archive)
            // Даже успешный write/fsync не заменяет проверку точных байтов.
            // Проверяем также отсутствие версий, которых не было в источнике.
            if (vfs.isSymlink(archive))
                return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "архив сверки стал ссылкой", key)
            for ((index, name) in names.withIndex()) {
                val path = Vfs.join(archive, name)
                if (vfs.isSymlink(path) || vfs.isDirectory(path))
                    return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "версия архива не является обычным файлом", key)
                if ((vfs.size(path) ?: 0L) > MAX_RECOVERY_BYTES.toLong())
                    return@synchronized Outcome.failure(DiagCode.JSON_TOO_LARGE, "версия архива превышает предел", key)
                val actual = vfs.readRange(path, 0, MAX_RECOVERY_BYTES + 1)
                val original = source.versions[index]
                if (if (original == null) actual != null else actual == null || !actual.contentEquals(original))
                    return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "повторная проверка архива не прошла; исходник не заменён", key)
            }
            // Повторная сверка непосредственно перед заменой; не трогаем .prev.
            val current = when (val read = recoverySource(key, acceptCurrent, allowUnreadable)) {
                is Outcome.Failure -> return@synchronized read
                is Outcome.Success -> read.value
            }
            if (current.review.revision != revision)
                return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "версии изменились; исходник не заменён", key)
            vfs.write("$main$TMP", bytes)
            vfs.fsync("$main$TMP")
            vfs.rename("$main$TMP", main)
            vfs.fsyncDir(dir)
            Outcome.success(hash)
        } catch (e: IOException) {
            Outcome.failure(Diagnostic.fromThrowable(DiagCode.STORAGE_IO_FAILED, "сверка не завершена", e, key))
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
        private const val MAX_RECOVERY_BYTES = 2 * 1024 * 1024
        private val KEY = Regex("[a-z0-9][a-z0-9_-]{0,63}")
        private val REVISION = Regex("[0-9a-f]{64}")

        /** С учётом внешнего конверта; остановка до рекурсии канонического writer. */
        private fun withinDepth(value: JsonValue, remaining: Int): Boolean = when (value) {
            is JsonObject -> remaining > 0 && value.fields.values.all { withinDepth(it, remaining - 1) }
            is JsonArray -> remaining > 0 && value.items.all { withinDepth(it, remaining - 1) }
            else -> true
        }

        internal fun encode(content: JsonObject): Pair<ByteArray, ContentHash> {
            val payload = CanonicalJson.write(content)
            val hash = Hashing.sha256(payload)
            // Канонический порядок полей dpai.stored v1. Содержимое сериализуем один раз.
            val envelope = """{"content":$payload,"format":"$FORMAT","sha256":"$hash","version":$VERSION}"""
            return (envelope + "\n").encodeToByteArray(throwOnInvalidSequence = true) to hash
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

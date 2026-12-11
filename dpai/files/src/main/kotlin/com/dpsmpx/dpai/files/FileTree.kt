package com.dpsmpx.dpai.files

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Размер и время изменения файла (мс): по ним синхронизация видит, что файл менялся (D-99). */
data class FileMeta(val size: Long, val modified: Long)

/** Элемент каталога: имя, каталог ли, размер и время изменения. */
data class FileEntry(val name: String, val dir: Boolean, val size: Long, val modified: Long) {
    val meta: FileMeta get() = FileMeta(size, modified)
}

/**
 * Дерево файлов (D-99): папка системного окна Android (SAF), копия в
 * Linux, общее хранилище. Пути — относительные, через `/`, каждое имя —
 * [FileNames.segmentValid]; символьных ссылок дерево не показывает и не
 * проходит. Ожидаемые отказы — `Outcome` (D-05).
 */
interface FileTree {
    /** Каталог [dir] (`""` — корень): файлы и каталоги. */
    fun list(dir: String): Outcome<List<FileEntry>>

    /** Файл целиком, не больше [maxBytes]. */
    fun read(path: String, maxBytes: Long): Outcome<ByteArray>

    /** Записать файл, создав недостающие каталоги; итог — сведения о записанном. */
    fun write(path: String, bytes: ByteArray): Outcome<FileMeta>

    /** Записать поток во временный файл перед заменой. Поток закрывает вызывающий. */
    fun writeFrom(path: String, input: InputStream): Outcome<FileMeta> =
        Outcome.failure(DiagCode.UNSUPPORTED, "потоковая запись недоступна", path)

    /** Прочитать файл кусками, с пределом на фактическое число байт. */
    fun copy(path: String, maxBytes: Long, cancelled: () -> Boolean = { false },
             sink: (ByteArray, Int) -> Unit): Outcome<Long> =
        Outcome.failure(DiagCode.UNSUPPORTED, "потоковое чтение недоступно", path)

    fun delete(path: String): Outcome<Unit>
}

object FileTrees {
    /** Снимок потока целиком. Более длинный файл не возвращается частично. */
    fun readLimited(input: InputStream, max: Long): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return out.toByteArray()
            if (out.size().toLong() + count > max) return null
            out.write(buffer, 0, count)
        }
    }

    /** Чтение и запись одного куска завершаются до повторного использования буфера. */
    fun copyStream(input: InputStream, maxBytes: Long, cancelled: () -> Boolean, subject: String,
                   sink: (ByteArray, Int) -> Unit): Outcome<Long> {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            if (cancelled()) return Outcome.failure(DiagCode.CANCELLED_BY_USER, "копирование отменено", subject)
            val n = input.read(buffer)
            if (n < 0) return Outcome.success(total)
            if (n > maxBytes - total) return Outcome.failure(DiagCode.VALUE_INVALID, "файл больше ${maxBytes / 1024} КиБ", subject)
            sink(buffer, n)
            total += n
        }
    }

    /**
     * Все файлы дерева: путь → сведения. Больше [maxFiles] — отказ: копия
     * без части файлов выглядела бы целой. Негодные имена (`FileNames`)
     * пропускаются — их список в [Scan.skipped].
     */
    fun scan(tree: FileTree, maxFiles: Int = FolderSync.MAX_FILES): Outcome<Scan> {
        val files = LinkedHashMap<String, FileMeta>()
        val skipped = mutableListOf<String>()
        val queue = ArrayDeque(listOf(""))
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            val entries = when (val r = tree.list(dir)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> r.value
            }
            val seen = HashSet<String>()
            for (e in entries) {
                val path = FileNames.join(dir, e.name)
                if (!FileNames.segmentValid(e.name) || !seen.add(e.name)) {
                    skipped += path
                    continue
                }
                if (e.dir) {
                    queue.addLast(path)
                } else {
                    files[path] = e.meta
                    if (files.size > maxFiles) return Outcome.failure(DiagCode.VALUE_INVALID, "файлов больше $maxFiles — папка слишком велика для копии", dir.ifEmpty { "/" })
                }
            }
        }
        return Outcome.success(Scan(files, skipped))
    }

    data class Scan(val files: Map<String, FileMeta>, val skipped: List<String>)
}

/** Имена и пути деревьев файлов. */
object FileNames {
    /** Остаток прерванной записи — не файл автора: не показывается и не переносится. */
    const val TMP_PREFIX = ".dpai-tmp-"

    /**
     * Годное имя: не пустое, не `.` и `..`, без `/`, `\`, `:` и управляющих
     * знаков, до 255 байт UTF-8. `:` и `\` запрещает и хранилище (`Vfs`).
     */
    fun segmentValid(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() } &&
            name.toByteArray(Charsets.UTF_8).size <= 255 && !name.startsWith(TMP_PREFIX)

    fun pathValid(path: String): Boolean = path.isNotEmpty() && path.split('/').all(::segmentValid)

    fun join(dir: String, name: String): String = if (dir.isEmpty()) name else "$dir/$name"

    fun parent(path: String): String = path.substringBeforeLast('/', "")

    fun name(path: String): String = path.substringAfterLast('/')

    /**
     * Имя каталога копии в Linux для папки [display]: знаки, которые
     * оболочке и хранилищу мешают, — `_`; занятое — с номером.
     */
    fun localDir(display: String, taken: Set<String>): String {
        val clean = display.map { c -> if (c.isLetterOrDigit() || c in "._- ") c else '_' }.joinToString("").trim().trim('.').take(64)
        val base = clean.ifEmpty { "folder" }
        if (base !in taken) return base
        var n = 2
        while ("$base-$n" in taken) n++
        return "$base-$n"
    }
}

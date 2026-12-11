package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.hashing.ContentHash
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.files.FileTrees
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpai.ui.ApiProjectFiles
import com.dpsmpx.dpai.ui.ContextTree
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

internal const val CLI_DEVICE_IMPORT_BYTES = 64L * 1024 * 1024

internal data class CliImportFile(val name: String, val size: Long, val hash: ContentHash, val open: () -> InputStream)

/** Однократное чтение SAF в приватный временный снимок до блокировки рабочего дерева. */
internal fun <T> stageCliDeviceFile(cache: File, name: String, input: InputStream, cancelled: () -> Boolean,
                                    use: (CliImportFile) -> Outcome<T>): Outcome<T> {
    val snapshot = try {
        File.createTempFile("cli-chat-import-", ".part", cache)
    } catch (e: IOException) {
        return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "временный снимок недоступен: ${e.javaClass.simpleName}", name)
    }
    try {
        val digest = Hashing.Sha256()
        val copied = try {
            snapshot.outputStream().use { output ->
                FileTrees.copyStream(input, CLI_DEVICE_IMPORT_BYTES, cancelled, name) { bytes, n ->
                    output.write(bytes, 0, n)
                    digest.update(bytes, n)
                }
            }
        } catch (e: IOException) {
            return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "снимок файла не записан: ${e.javaClass.simpleName}", name)
        }
        return copied.then { size -> use(CliImportFile(name, size, digest.finish(), snapshot::inputStream)) }
    } finally {
        snapshot.delete()
    }
}

/** Уникальное имя из общего источника случайности; совпадение проверяет copyCliDeviceFile. */
internal fun cliDeviceImportFolder(random: RandomSource = RandomSource.secure()): String =
    "dpai-chat-import-" + Hashing.sha256(random.nextBytes(16)).hex

/** Вызывать под блокировкой рабочего дерева; каждый импорт получает новый каталог. */
internal fun copyCliDeviceFile(place: ChatProjectFiles, raw: FileTree, file: CliImportFile, folder: String,
                               existing: List<ChatFileAttachments.Entry>, cancelled: () -> Boolean = { false }): Outcome<ChatFileAttachments.Entry> {
    if (cancelled()) return Outcome.failure(DiagCode.CANCELLED_BY_USER, "копирование отменено")
    if (file.size !in 0..CLI_DEVICE_IMPORT_BYTES || !FileNames.segmentValid(file.name) ||
        ApiProjectFiles.hidden(file.name) || !FileNames.segmentValid(folder) || !folder.startsWith("dpai-chat-import-")) {
        return Outcome.failure(DiagCode.VALUE_INVALID, "неподдерживаемое имя или размер файла импорта")
    }
    val path = FileNames.join(folder, file.name)
    if (place.profile.restricted || !place.profile.allowed(path) || !place.profile.canRead(path))
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "каталог импорта вне профиля контекста")
    if (existing.any { it.projectRevision != null && it.projectRevision != place.revision })
        return Outcome.failure(DiagCode.STATE_CONFLICT, "вложения относятся к другому рабочему дереву")
    val reference = cliFileReference(place, path, file.size)
    val checked = ChatAttachments.checkedMessage("", (existing + reference).map(ChatFileAttachments.Entry::part), UserRequest.MAX_TEXT)
    if (checked is Outcome.Failure) return checked
    val tree = ContextTree(raw, place.profile)
    return raw.list("").then { roots ->
        if (roots.any { it.name.equals(folder, ignoreCase = true) })
            return@then Outcome.failure(DiagCode.STATE_CONFLICT, "каталог импорта уже существует")
        val written = try {
            file.open().use { input ->
                val guarded = object : FilterInputStream(input) {
                    override fun read(): Int {
                        if (cancelled()) throw IOException("копирование отменено")
                        return super.read()
                    }
                    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                        if (cancelled()) throw IOException("копирование отменено")
                        return super.read(bytes, offset, length)
                    }
                }
                tree.writeFrom(path, guarded)
            }
        } catch (e: IOException) {
            Outcome.failure(DiagCode.STORAGE_IO_FAILED, "временный снимок не прочитан: ${e.javaClass.simpleName}", path)
        }
        if (cancelled()) return@then Outcome.failure(DiagCode.CANCELLED_BY_USER, "копирование отменено", path)
        written.then { meta ->
            if (meta.size != file.size)
                Outcome.failure(DiagCode.STORAGE_IO_FAILED, "размер записанной копии не совпадает; проверьте дерево", path)
            else {
                val digest = Hashing.Sha256()
                tree.copy(path, file.size, cancelled, digest::update).then { size ->
                    if (size != file.size || digest.finish() != file.hash)
                        Outcome.failure(DiagCode.STORAGE_IO_FAILED, "содержимое записанной копии не совпадает; проверьте дерево", path)
                    else Outcome.success(reference)
                }
            }
        }
    }
}

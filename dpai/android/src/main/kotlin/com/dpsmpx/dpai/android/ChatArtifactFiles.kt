package com.dpsmpx.dpai.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import androidx.compose.ui.graphics.ImageBitmap
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.CorrelationId
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.TreeArtifacts
import com.dpsmpx.dpai.jsch.SftpTree
import com.dpsmpx.dpai.ui.AppDisk
import com.dpsmpx.dpai.ui.WorkspacePaths
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Доступ к файлу начинается с привязки ответа, а не с пути, который написала модель. */
internal sealed class ChatArtifactFiles {
    data class Api(val project: ProjectId, val conversation: CorrelationId, val scope: String) : ChatArtifactFiles() {
        fun matches(place: ChatProjectFiles): Boolean {
            val binding = place.binding(EnvironmentApprovalBroker.chat(conversation.value))
            return scope == binding.evidenceRevision(false) || scope == binding.evidenceRevision(true)
        }

        override fun resolve(context: Context): Outcome<ChatProjectFiles> =
            ChatProjectFiles.api(context, project).then { place ->
                if (matches(place)) Outcome.success(place)
                else Outcome.failure(DiagCode.STATE_CONFLICT, "Проект или профиль контекста изменился. Попросите актуальную ссылку")
            }
    }

    data class Cli(val model: DemoModel, val session: SessionId, val task: TaskId) : ChatArtifactFiles() {
        override fun resolve(context: Context): Outcome<ChatProjectFiles> = model.cliArtifactFiles(context, session, task)
    }

    protected abstract fun resolve(context: Context): Outcome<ChatProjectFiles>

    /** Дерево может быть удалено и создано заново, пока SFTP читает прежний путь. */
    private fun <T> confirm(context: Context, place: ChatProjectFiles, value: T): Outcome<T> {
        if (this !is Cli) return Outcome.success(value)
        return resolve(context).then { current ->
            if (current.revision == place.revision) Outcome.success(value)
            else Outcome.failure(DiagCode.STATE_CONFLICT, "Рабочее дерево изменилось во время чтения")
        }
    }

    fun image(context: Context, path: String, maxSide: Int, cancelled: () -> Boolean): Outcome<ImageBitmap> = resolve(context).then { place ->
        place.artifact(context, path) { tree, artifact ->
            val data = ByteArrayOutputStream()
            val copy = if (tree is SftpTree) tree.copy(path, MAX_IMAGE, cancelled) { buffer, count -> data.write(buffer, 0, count) }
            else copyLocal(context, place, artifact, MAX_IMAGE, data, cancelled)
            copy.then { confirm(context, place, Unit) }.then {
                val picture = decodeImage(data.toByteArray(), maxSide)
                if (picture == null) Outcome.failure(DiagCode.VALUE_INVALID, "Изображение не открылось", path) else Outcome.success(picture)
            }
        }
    }

    /** Папка исходника только при уже открытом человеком диске. Иначе интерфейс предложит экспорт. */
    fun localFolder(context: Context, path: String): Outcome<Uri?> = resolve(context).then { place ->
        if (!place.target.inApp || !AppDisk.isOpen(context)) return@then Outcome.success(null)
        place.artifact(context, path) { _, _ ->
            val relative = localPath(place, path)
                ?: return@artifact Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "Папка вне домашнего дерева Linux", path)
            confirm(context, place, AppDiskProvider.documentUri(context, FileNames.parent(relative)))
        }
    }

    fun save(context: Context, path: String, folder: Uri, cancelled: () -> Boolean): Outcome<Uri> = resolve(context).then { place ->
        place.artifact(context, path) { tree, artifact ->
            if (artifact.size !in 0..PcArtifacts.MAX_BYTES) return@artifact tooLarge(path, PcArtifacts.MAX_BYTES)
            val remote = if (tree is SftpTree) {
                when (val r = PcArtifacts.download(context, tree, path, place.target.id.value, place.root, cancelled)) {
                    is Outcome.Failure -> return@artifact r
                    is Outcome.Success -> r.value
                }
            } else null
            writeFolder(context, folder, FileNames.name(path)) { out ->
                val copied = if (remote != null) remote.inputStream().use { copy(it, out, artifact, PcArtifacts.MAX_BYTES, cancelled) }
                else copyLocal(context, place, artifact, PcArtifacts.MAX_BYTES, out, cancelled)
                copied.then { confirm(context, place, it) }
            }
        }
    }

    private fun copyLocal(context: Context, place: ChatProjectFiles, artifact: TreeArtifacts.Artifact, limit: Long,
                          output: OutputStream, cancelled: () -> Boolean): Outcome<Long> {
        if (artifact.size !in 0..limit) return tooLarge(artifact.path, limit)
        val relative = localPath(place, artifact.path)
            ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "Путь вне домашнего дерева Linux", artifact.path)
        return try {
            val fd = AppDiskProvider.openLocalFile(context, relative)
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { copy(it, output, artifact, limit, cancelled) }
        } catch (e: java.io.IOException) {
            Outcome.failure(DiagCode.STORAGE_IO_FAILED, "Не удалось прочитать файл (${e.javaClass.simpleName})", artifact.path)
        } catch (_: android.system.ErrnoException) {
            Outcome.failure(DiagCode.STORAGE_IO_FAILED, "Не удалось открыть файл в дереве", artifact.path)
        }
    }

    private fun copy(input: InputStream, output: OutputStream, artifact: TreeArtifacts.Artifact, limit: Long,
                     cancelled: () -> Boolean): Outcome<Long> {
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (!cancelled()) {
            val n = input.read(buffer)
            if (n < 0) {
                return if (total == artifact.size) Outcome.success(total)
                else Outcome.failure(DiagCode.STATE_CONFLICT, "Размер файла изменился при чтении", artifact.path)
            }
            total += n
            if (total > limit) return tooLarge(artifact.path, limit)
            output.write(buffer, 0, n)
        }
        return Outcome.failure(DiagCode.CANCELLED_BY_USER, "Копирование отменено", artifact.path)
    }

    private fun localPath(place: ChatProjectFiles, path: String): String? =
        WorkspacePaths.homeRelative(place.target, place.root)?.let { FileNames.join(AppDisk.LINUX_HOME, FileNames.join(it, path)) }

    companion object {
        private const val MAX_IMAGE = 8L shl 20

        private fun tooLarge(path: String, limit: Long) =
            Outcome.failure(DiagCode.VALUE_INVALID, "Файл больше ${limit shr 20} МиБ", path)

        private fun writeFolder(context: Context, folder: Uri, name: String, write: (OutputStream) -> Outcome<Long>): Outcome<Uri> {
            if (folder.scheme != "content" || !DocumentsContract.isTreeUri(folder)) {
                return Outcome.failure(DiagCode.VALUE_INVALID, "Выберите папку через системное окно Android")
            }
            val resolver = context.contentResolver
            val directory = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
            var created: Uri? = null
            var saved = false
            return try {
                val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                    ?: "application/octet-stream"
                val file = DocumentsContract.createDocument(resolver, directory, mime, name)
                    ?: return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "Файл в выбранной папке не создан")
                created = file
                val result = resolver.openOutputStream(file, "w")?.use(write)
                    ?: return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "Файл в выбранной папке не открыт")
                result.then { saved = true; Outcome.success(directory) }
            } catch (e: Exception) {
                Outcome.failure(DiagCode.STORAGE_IO_FAILED, "Файл в выбранной папке не сохранён (${e.javaClass.simpleName})", name)
            } finally {
                if (!saved) created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            }
        }

        fun openFolder(context: Context, directory: Uri): Boolean {
            val browse = Intent(Intent.ACTION_VIEW).setDataAndType(directory, DocumentsContract.Document.MIME_TYPE_DIR)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (runCatching { context.startActivity(browse) }.isSuccess) return true
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, directory)
            return runCatching { context.startActivity(picker) }.isSuccess
        }
    }
}

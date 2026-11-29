package com.dpsmpx.dpai.chatui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.webkit.MimeTypeMap
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.FileNames
import java.io.OutputStream

/** Экспорт только в папку, которую вернул системный выбор Android. */
object ChatArtifactDestination {
    fun write(context: Context, folder: Uri, name: String, write: (OutputStream) -> Outcome<Long>): Outcome<Uri> {
        if (!FileNames.segmentValid(name)) return Outcome.failure(DiagCode.VALUE_INVALID, "Недопустимое имя файла")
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

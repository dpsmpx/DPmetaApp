package com.dpsmpx.dpai.chatui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.WorkerThread
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.FileTrees
import com.dpsmpx.dpai.files.TextFile
import java.io.IOException

data class ChatTextDocument(val name: String, val text: String)
data class ChatDocument(val name: String, val bytes: ByteArray)

/** Снимок выбранного файла через временный доступ Android. */
@WorkerThread
fun readChatTextDocument(context: Context, uri: Uri): Outcome<ChatTextDocument> =
    readChatDocument(context, uri, ChatAttachments.MAX_BYTES).then { file ->
        TextFile.decode(file.bytes, ChatAttachments.MAX_BYTES).map { ChatTextDocument(file.name, it) }
    }

@WorkerThread
fun readChatDocument(context: Context, uri: Uri, max: Long): Outcome<ChatDocument> {
    val name = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: SecurityException) { null }
    catch (_: IllegalArgumentException) { null }
    val label = name.orEmpty().filterNot(Char::isISOControl).take(255).ifBlank { "файл" }
    val bytes = try {
        context.contentResolver.openInputStream(uri)?.use { FileTrees.readLimited(it, max) }
    } catch (e: IOException) {
        return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "не прочитан: ${e.javaClass.simpleName}", label)
    } catch (e: SecurityException) {
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет доступа: ${e.javaClass.simpleName}", label)
    } catch (_: IllegalArgumentException) {
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "адрес файла недоступен", label)
    } ?: return Outcome.failure(DiagCode.VALUE_INVALID, "файл недоступен или больше ${max / 1024} КиБ", label)
    return Outcome.success(ChatDocument(label, bytes))
}

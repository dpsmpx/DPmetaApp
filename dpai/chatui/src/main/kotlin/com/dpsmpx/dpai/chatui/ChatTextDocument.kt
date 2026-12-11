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
import java.io.IOException
import java.io.InputStream

data class ChatTextDocument(val name: String, val text: String)
data class ChatDocument(val name: String, val bytes: ByteArray)

/** Снимок выбранного файла через временный доступ Android. */
@WorkerThread
fun readChatTextDocument(context: Context, uri: Uri): Outcome<ChatTextDocument> =
    readChatDocument(context, uri, ChatAttachments.MAX_BYTES).then { file ->
        ChatAttachments.decode(file.bytes).map { ChatTextDocument(file.name, it) }
    }

@WorkerThread
fun readChatDocument(context: Context, uri: Uri, max: Long): Outcome<ChatDocument> = withChatDocument(context, uri) { name, input ->
    val bytes = FileTrees.readLimited(input, max)
        ?: return@withChatDocument Outcome.failure(DiagCode.VALUE_INVALID, "файл больше ${max / 1024} КиБ", name)
    Outcome.success(ChatDocument(name, bytes))
}

/** Доступ SAF и время жизни потока одинаковы для снимка и копирования файла. */
@WorkerThread
fun <T> withChatDocument(context: Context, uri: Uri, use: (String, InputStream) -> Outcome<T>): Outcome<T> {
    val name = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: SecurityException) { null }
    catch (_: IllegalArgumentException) { null }
    val label = name.orEmpty().filterNot(Char::isISOControl).take(255).ifBlank { "файл" }
    return try {
        val input = context.contentResolver.openInputStream(uri)
            ?: return Outcome.failure(DiagCode.VALUE_INVALID, "файл недоступен", label)
        input.use { use(label, it) }
    } catch (e: IOException) {
        Outcome.failure(DiagCode.STORAGE_IO_FAILED, "не прочитан: ${e.javaClass.simpleName}", label)
    } catch (e: SecurityException) {
        Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет доступа: ${e.javaClass.simpleName}", label)
    } catch (_: IllegalArgumentException) {
        Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "адрес файла недоступен", label)
    }
}

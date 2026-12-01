package com.dpsmpx.dpai.android

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.ChatArtifactCard
import com.dpsmpx.dpai.chatui.ChatArtifactDestination
import com.dpsmpx.dpai.chatui.ChatArtifactFile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatImageReceipt
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Копии SAF остаются локальными. Очередь и запрос модели используют свой прежний снимок. */
internal object ChatImageCopies {
    private const val BUDGET = 32L * 1024 * 1024
    private const val MAX_RECORD = ChatImage.MAX_BYTES + 64
    private fun directory(context: Context) = File(context.noBackupFilesDir, "chat-images")
    private fun file(context: Context, ref: ChatImageReceipt) = File(directory(context), ref.id.value)
    private fun record(ref: ChatImageReceipt) = "api-chat-image:${ref.id.value}"

    @Synchronized
    fun keep(context: Context, ref: ChatImageReceipt, image: ChatImage): Outcome<Unit> =
        DraftEncryption.seal(record(ref), Base64.getDecoder().decode(image.base64)).then { data ->
            val atomic = AtomicFile(file(context, ref))
            try {
                val out = atomic.startWrite()
                try {
                    out.write(data)
                    atomic.finishWrite(out)
                } catch (e: IOException) {
                    atomic.failWrite(out)
                    throw e
                }
                if (atomic.baseFile.length() != data.size.toLong()) {
                    atomic.delete()
                    Outcome.failure(DiagCode.STORAGE_IO_FAILED, "копия изображения не сохранена")
                } else Outcome.success(Unit)
            } catch (_: IOException) {
                Outcome.failure(DiagCode.STORAGE_IO_FAILED, "копия изображения не сохранена")
            }
        }

    @Synchronized
    fun read(context: Context, ref: ChatImageReceipt): Outcome<ByteArray> = try {
        val atomic = AtomicFile(file(context, ref))
        atomic.openRead().use { input ->
            if (input.channel.size() > MAX_RECORD) unavailable() else DraftEncryption.open(record(ref), input.readBytes())
        }
    } catch (_: IOException) {
        unavailable()
    }

    private fun unavailable() = Outcome.failure(DiagCode.ENTITY_NOT_FOUND,
        "локальная копия изображения недоступна. Выберите исходный файл заново")

    @Synchronized
    fun discard(context: Context, ref: ChatImageReceipt) = AtomicFile(file(context, ref)).delete()

    @Synchronized
    fun prune(context: Context) {
        val files = directory(context).listFiles().orEmpty()
            .filter { it.isFile && com.dpsmpx.dpai.core.ids.IdKinds.OPERATION.parse(it.name).isSuccess }
            .sortedByDescending { it.name }
        var size = 0L
        for (file in files) {
            size += file.length()
            if (size > BUDGET) AtomicFile(file).delete()
        }
    }
}

@Composable
internal fun ChatPicture(image: ChatImage) {
    val thumbnail = produceState<ImageBitmap?>(null, image) {
        value = withContext(Dispatchers.IO) { decodeImage(Base64.getDecoder().decode(image.base64), 192) }
    }
    thumbnail.value?.let {
        Image(it, image.name, Modifier.size(40.dp), contentScale = ContentScale.Fit)
    }
}

@Composable
internal fun ChatPicture(image: ChatImageReceipt) {
    ChatArtifactCard(remember(image) { LocalChatPicture(image) })
}

private data class LocalChatPicture(val image: ChatImageReceipt) : ChatArtifactFile {
    override val path: String get() = image.name
    override val isImage: Boolean get() = true
    override fun preview(context: Context, maxSide: Int, cancelled: () -> Boolean): Outcome<ImageBitmap> =
        ChatImageCopies.read(context, image).then { bytes ->
            decodeImage(bytes, maxSide)?.let { Outcome.success(it) }
                ?: Outcome.failure(DiagCode.VALUE_INVALID, "изображение не открылось")
        }

    override fun save(context: Context, folder: Uri, cancelled: () -> Boolean): Outcome<Uri> =
        ChatImageCopies.read(context, image).then { bytes ->
            ChatArtifactDestination.write(context, folder, image.name) {
                if (cancelled()) Outcome.failure(DiagCode.CANCELLED_BY_USER, "сохранение отменено")
                else { it.write(bytes); Outcome.success(bytes.size.toLong()) }
            }
        }
}

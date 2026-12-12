package com.dpsmpx.dpai.android

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.dpsmpx.dpai.chatui.ChatDocument
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.media.Heif
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.providers.ChatImage
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer

internal val convertibleImages = setOf(ChatAttachments.BMP, Heif.AVIF)

/** Форматы выбора устройства. В очередь и к провайдеру попадает только проверенный PNG. */
internal fun convertChatImage(file: ChatDocument, type: String): Outcome<ChatImage> {
    fun invalid() = Outcome.failure(DiagCode.VALUE_INVALID, "не удалось прочитать статическое изображение до ${ChatImage.MAX_EDGE} пикселей по каждой стороне")
    if (type == Heif.AVIF && !Heif.isStillImage(file.bytes, type)) return invalid()
    val bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(file.bytes))) { decoder, info, _ ->
            require(!info.isAnimated && info.mimeType == type)
            require(info.size.width in 1..ChatImage.MAX_EDGE && info.size.height in 1..ChatImage.MAX_EDGE)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (_: IOException) {
        return invalid()
    } catch (_: IllegalArgumentException) {
        return invalid()
    }
    try {
        val png = ChatPngBuffer()
        val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)
        val bytes = png.result()
        if (bytes == null) return Outcome.failure(DiagCode.VALUE_INVALID,
            "после преобразования PNG больше ${ChatImage.MAX_BYTES shr 20} МиБ")
        if (!ok) return invalid()
        return ChatImage.fromBytes(file.name.take(251).trimEnd { it.isHighSurrogate() } + ".png", "image/png", bitmap.width, bitmap.height, bytes)
    } finally {
        bitmap.recycle()
    }
}

/** Не накапливаем сверх лимита даже при сильном увеличении размера после распаковки AVIF. */
internal class ChatPngBuffer : OutputStream() {
    private val data = ByteBuffer.allocate(ChatImage.MAX_BYTES)
    private var overflow = false

    override fun write(b: Int) {
        if (data.hasRemaining()) data.put(b.toByte()) else overflow = true
    }

    override fun write(bytes: ByteArray, off: Int, len: Int) {
        if (len <= data.remaining()) data.put(bytes, off, len) else overflow = true
    }

    fun result(): ByteArray? = if (overflow) null else data.array().copyOf(data.position())
}

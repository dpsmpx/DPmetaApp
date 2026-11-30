package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import java.util.Base64

/** Снимок одного явно выбранного изображения для текущего хода. */
class ChatImage private constructor(
    val name: String,
    val mediaType: String,
    val width: Int,
    val height: Int,
    val base64: String,
) {
    /** Верхняя оценка до уменьшения изображения провайдером (визуальные блоки 28×28). */
    internal val anthropicTokens: Long get() = ((width + 27) / 28L) * ((height + 27) / 28L)

    companion object {
        const val MAX_BYTES = 1024 * 1024
        const val MAX_EDGE = 2560
        private const val MAX_BASE64 = 4 * ((MAX_BYTES + 2) / 3)
        private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())

        fun fromBytes(name: String, mediaType: String?, width: Int, height: Int, bytes: ByteArray): Outcome<ChatImage> {
            if (name.isBlank() || name.length > 255 || name.any(Char::isISOControl)) {
                return Outcome.failure(DiagCode.VALUE_INVALID, "некорректное имя изображения")
            }
            if (bytes.size > MAX_BYTES || width > MAX_EDGE || height > MAX_EDGE) {
                return Outcome.failure(DiagCode.VALUE_INVALID, "уменьшите изображение до 1 МиБ и до $MAX_EDGE пикселей по каждой стороне")
            }
            val type = mediaType ?: return unsupported()
            val signature = when (type) {
                "image/png" -> png
                "image/jpeg" -> jpeg
                else -> return unsupported()
            }
            if (width < 1 || height < 1 || bytes.size <= signature.size || signature.indices.any { bytes[it] != signature[it] }) {
                return unsupported()
            }
            return Outcome.success(ChatImage(name, type, width, height, Base64.getEncoder().encodeToString(bytes)))
        }

        fun fromBase64(name: String, mediaType: String, width: Int, height: Int, base64: String): Outcome<ChatImage> {
            if (base64.length > MAX_BASE64) return unsupported()
            val bytes = try { Base64.getDecoder().decode(base64) } catch (_: IllegalArgumentException) { return unsupported() }
            return fromBytes(name, mediaType, width, height, bytes)
        }

        private fun unsupported() = Outcome.failure(DiagCode.VALUE_INVALID, "выберите читаемое изображение PNG или JPEG")
    }
}

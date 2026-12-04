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
        const val WEBP = "image/webp"
        val basicTypes: Set<String> = setOf("image/png", "image/jpeg")
        val mediaTypes: Set<String> = basicTypes + WEBP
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
            val valid = when (type) {
                "image/png" -> startsWith(bytes, png)
                "image/jpeg" -> startsWith(bytes, jpeg)
                WEBP -> staticWebp(bytes)
                else -> false
            }
            if (width < 1 || height < 1 || !valid) {
                return unsupported()
            }
            return Outcome.success(ChatImage(name, type, width, height, Base64.getEncoder().encodeToString(bytes)))
        }

        fun fromBase64(name: String, mediaType: String, width: Int, height: Int, base64: String): Outcome<ChatImage> {
            if (base64.length > MAX_BASE64) return unsupported()
            val bytes = try { Base64.getDecoder().decode(base64) } catch (_: IllegalArgumentException) { return unsupported() }
            return fromBytes(name, mediaType, width, height, bytes)
        }

        private fun startsWith(bytes: ByteArray, signature: ByteArray): Boolean =
            bytes.size > signature.size && signature.indices.all { bytes[it] == signature[it] }

        /** RIFF с одним изображением, без анимации. Длины чанков проверяются до обращения к данным. */
        private fun staticWebp(bytes: ByteArray): Boolean {
            if (bytes.size < 20) return false
            fun tag(at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
            fun length(at: Int): Long = (0..3).sumOf { (bytes[at + it].toLong() and 255L) shl (8 * it) }
            if (tag(0) != "RIFF" || tag(8) != "WEBP" || length(4) + 8 != bytes.size.toLong()) return false
            var at = 12
            var images = 0
            while (at < bytes.size) {
                if (bytes.size - at < 8) return false
                val size = length(at + 4)
                val end = at + 8L + size + size % 2
                if (end > bytes.size) return false
                when (tag(at)) {
                    "ANIM", "ANMF" -> return false
                    "VP8X" -> if (size != 10L || (bytes[at + 8].toInt() and 2) != 0) return false
                    "VP8 ", "VP8L" -> {
                        if (size == 0L) return false
                        images++
                    }
                }
                at = end.toInt()
            }
            return images == 1
        }

        private fun unsupported() = Outcome.failure(DiagCode.VALUE_INVALID, "выберите читаемое статическое изображение PNG, JPEG или WebP")
    }
}

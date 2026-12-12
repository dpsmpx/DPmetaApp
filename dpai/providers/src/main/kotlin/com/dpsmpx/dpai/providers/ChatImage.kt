package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.media.Heif
import com.dpsmpx.dpai.core.result.Outcome
import java.util.Base64

/** Снимок одного явно выбранного изображения для текущего хода. */
class ChatImage private constructor(
    val name: String,
    val mediaType: String,
    val width: Int,
    val height: Int,
    val base64: String,
    val projectRevision: String? = null,
) {
    /** Только локальная привязка снимка. В запрос входит само изображение. */
    fun fromProject(revision: String) = ChatImage(name, mediaType, width, height, base64, revision)

    /** Верхняя оценка до уменьшения изображения провайдером (визуальные блоки 28×28). */
    internal val anthropicTokens: Long get() = ((width + 27) / 28L) * ((height + 27) / 28L)

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        const val MAX_EDGE = 2560
        const val WEBP = "image/webp"
        const val GIF = "image/gif"
        val basicTypes: Set<String> = setOf("image/png", "image/jpeg")
        private val webpTypes: Set<String> = basicTypes + WEBP
        internal val gifTypes: Set<String> = webpTypes + GIF
        internal val heifTypes: Set<String> = webpTypes + Heif.mediaTypes
        val mediaTypes: Set<String> = gifTypes + Heif.mediaTypes
        private const val MAX_BASE64 = 4 * ((MAX_BYTES + 2) / 3)
        private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())

        fun fromBytes(name: String, mediaType: String?, width: Int, height: Int, bytes: ByteArray): Outcome<ChatImage> {
            if (name.isBlank() || name.length > 255 || name.any(Char::isISOControl)) {
                return Outcome.failure(DiagCode.VALUE_INVALID, "некорректное имя изображения")
            }
            if (bytes.size > MAX_BYTES || width > MAX_EDGE || height > MAX_EDGE) {
                return Outcome.failure(DiagCode.VALUE_INVALID, "уменьшите изображение до ${MAX_BYTES / (1024 * 1024)} МиБ и до $MAX_EDGE пикселей по каждой стороне")
            }
            val type = mediaType ?: return unsupported()
            val valid = when (type) {
                "image/png" -> startsWith(bytes, png)
                "image/jpeg" -> startsWith(bytes, jpeg)
                WEBP -> staticWebp(bytes)
                GIF -> staticGif(bytes, width, height)
                Heif.HEIC, Heif.HEIF -> Heif.isStillImage(bytes, type)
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

        /** Ровно один растр GIF87a/89a. Служебные блоки читаются по длинам, без распаковки LZW. */
        private fun staticGif(bytes: ByteArray, width: Int, height: Int): Boolean {
            if (bytes.size < 13) return false
            val signature = String(bytes, 0, 6, Charsets.US_ASCII)
            if (signature != "GIF87a" && signature != "GIF89a") return false

            fun unsigned(at: Int) = bytes[at].toInt() and 0xff
            fun short(at: Int) = unsigned(at) or (unsigned(at + 1) shl 8)
            fun tableSize(flags: Int) = if ((flags and 0x80) == 0) 0 else 3 shl ((flags and 7) + 1)

            if (short(6) != width || short(8) != height) return false
            val globalTable = tableSize(unsigned(10))
            var at = 13 + globalTable
            var imageSeen = false
            var controlSeen = false

            fun skipSubBlocks(): Boolean {
                while (at < bytes.size) {
                    val size = unsigned(at++)
                    if (size == 0) return true
                    if (size > bytes.size - at) return false
                    at += size
                }
                return false
            }

            while (at < bytes.size) {
                when (unsigned(at++)) {
                    0x3b -> return imageSeen && at == bytes.size
                    0x2c -> {
                        if (imageSeen || bytes.size - at < 9) return false
                        val frameWidth = short(at + 4)
                        val frameHeight = short(at + 6)
                        if (frameWidth == 0 || frameHeight == 0 || short(at) + frameWidth > width ||
                            short(at + 2) + frameHeight > height) return false
                        val localTable = tableSize(unsigned(at + 8))
                        if (globalTable == 0 && localTable == 0) return false
                        at += 9 + localTable
                        if (bytes.size - at < 2 || unsigned(at) !in 2..8 || unsigned(at + 1) == 0) return false
                        at++
                        if (!skipSubBlocks()) return false
                        imageSeen = true
                    }
                    0x21 -> {
                        if (at >= bytes.size) return false
                        when (unsigned(at++)) {
                            0xf9 -> {
                                if (controlSeen || imageSeen || bytes.size - at < 6 ||
                                    unsigned(at) != 4 || unsigned(at + 5) != 0) return false
                                at += 6
                                controlSeen = true
                            }
                            0xff -> {
                                if (bytes.size - at < 12 || unsigned(at) != 11) return false
                                val application = String(bytes, at + 1, 11, Charsets.US_ASCII)
                                if (application == "NETSCAPE2.0" || application == "ANIMEXTS1.0") return false
                                at += 12
                                if (!skipSubBlocks()) return false
                            }
                            0xfe -> if (!skipSubBlocks()) return false
                            else -> return false
                        }
                    }
                    else -> return false
                }
            }
            return false
        }

        private fun unsupported() = Outcome.failure(DiagCode.VALUE_INVALID,
            "выберите читаемое статическое изображение PNG, JPEG, WebP, GIF, HEIC или HEIF")
    }
}

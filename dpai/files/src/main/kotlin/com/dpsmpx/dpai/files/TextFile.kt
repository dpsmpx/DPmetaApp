package com.dpsmpx.dpai.files

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.media.Heif
import com.dpsmpx.dpai.core.result.Outcome
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Текст файла для просмотра и правки (D-99): только UTF-8, без нулевых
 * байтов, до [MAX_EDIT_BYTES]. Двоичный файл не «показывается как
 * получится» — отказ (D-05): правка такого «текста» испортила бы файл.
 */
object TextFile {
    const val MAX_EDIT_BYTES: Long = 2L * 1024 * 1024

    private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val IMAGES = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic")

    fun decode(bytes: ByteArray, max: Long = MAX_EDIT_BYTES): Outcome<String> {
        if (bytes.size > max) return Outcome.failure(DiagCode.VALUE_INVALID, "файл больше ${max / 1024} КиБ — не для правки")
        if (bytes.any { it == 0.toByte() }) return Outcome.failure(DiagCode.VALUE_INVALID, "двоичный файл — не текст")
        val body = if (bytes.size >= 3 && bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2]) bytes.copyOfRange(3, bytes.size) else bytes
        return try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(body))
                .toString()
            Outcome.success(text)
        } catch (_: CharacterCodingException) {
            Outcome.failure(DiagCode.VALUE_INVALID, "не UTF-8 — не для правки")
        }
    }

    fun encode(text: String): ByteArray = text.toByteArray(Charsets.UTF_8)

    fun isImage(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in IMAGES
}

/**
 * Файлы в чат «Модели» (D-98, D-99): текст файла — в вопрос, только по
 * выбору человека; блок кода с ограждением длиннее любой серии обратных
 * кавычек в тексте — файл не «закрывает» блок раньше времени.
 */
object ChatAttachments {
    const val MAX_BYTES: Long = 256L * 1024
    const val MAX_FILES = 16

    const val BMP = "image/bmp"

    /** Сигнатуры для смешанного выбора Android. Полная проверка выполняется отдельно. */
    fun binaryMediaType(bytes: ByteArray): String? {
        fun starts(vararg signature: Int) = bytes.size >= signature.size &&
            signature.indices.all { (bytes[it].toInt() and 255) == signature[it] }
        fun tag(at: Int, value: String) = bytes.size >= at + value.length &&
            value.indices.all { bytes[at + it].toInt() == value[it].code }
        return when {
            starts(137, 80, 78, 71, 13, 10, 26, 10) -> "image/png"
            starts(255, 216, 255) -> "image/jpeg"
            tag(0, "BM") && bytes.size >= 26 && ByteBuffer.wrap(bytes, 2, 4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).int == bytes.size -> BMP
            tag(0, "RIFF") && tag(8, "WEBP") -> "image/webp"
            tag(0, "GIF87a") || tag(0, "GIF89a") -> "image/gif"
            tag(0, "%PDF-") -> "application/pdf"
            else -> Heif.mediaType(bytes)
        }
    }

    /** Не доверяем метаданным провайдера файлов вместо байтов. */
    fun attachmentMediaType(declared: String?, bytes: ByteArray): Outcome<String?> {
        val actual = binaryMediaType(bytes)
        val type = when (val mime = declared?.substringBefore(';')?.trim()?.lowercase()) {
            "image/x-ms-bmp", "image/x-bmp" -> BMP
            else -> mime
        }
        if (type != null && (type.startsWith("image/") || type == "application/pdf") &&
            (actual == null || !Heif.matchesMime(actual, type)))
            return Outcome.failure(DiagCode.VALUE_INVALID, "формат файла не совпадает с заявленным или не поддерживается")
        return Outcome.success(actual)
    }

    /** Только импорт в чат: UTF-16/32 с явным BOM, без угадывания кодировки и изменения исходного файла. */
    fun decode(bytes: ByteArray): Outcome<String> {
        if (bytes.size > MAX_BYTES) return Outcome.failure(DiagCode.VALUE_INVALID, "вложение больше 256 КиБ")
        // UTF-32LE начинается с того же префикса, что UTF-16LE: длинный BOM проверяется первым.
        if (bytes.size >= 4) {
            val prefix = bytes.take(4).map { it.toInt() and 255 }
            if (prefix == listOf(255, 254, 0, 0)) return decodeUtf32(bytes, littleEndian = true)
            if (prefix == listOf(0, 0, 254, 255)) return decodeUtf32(bytes, littleEndian = false)
        }
        val charset = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            else -> return TextFile.decode(bytes, MAX_BYTES)
        }
        return try {
            val text = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, 2, bytes.size - 2)).toString()
            if ('\u0000' in text) Outcome.failure(DiagCode.VALUE_INVALID, "двоичный файл — не текст")
            else Outcome.success(text)
        } catch (_: CharacterCodingException) {
            Outcome.failure(DiagCode.VALUE_INVALID, "неверный UTF-16 во вложении")
        }
    }

    private fun decodeUtf32(bytes: ByteArray, littleEndian: Boolean): Outcome<String> {
        fun invalid() = Outcome.failure(DiagCode.VALUE_INVALID, "неверный UTF-32 во вложении")
        // Один BOM UTF-32LE неоднозначен: это также UTF-16LE с нулевым символом.
        if (bytes.size == 4 || (bytes.size - 4) % 4 != 0) return invalid()
        val out = StringBuilder((bytes.size - 4) / 4)
        for (at in 4 until bytes.size step 4) {
            var code = 0L
            for (i in 0..3) {
                val shift = if (littleEndian) i * 8 else (3 - i) * 8
                code = code or ((bytes[at + i].toLong() and 255L) shl shift)
            }
            if (code !in 1L..0x10FFFFL || code in 0xD800L..0xDFFFL) return invalid()
            out.appendCodePoint(code.toInt())
        }
        return Outcome.success(out.toString())
    }

    fun render(name: String, text: String): String {
        var longest = 0
        var run = 0
        for (c in text) {
            run = if (c == '`') run + 1 else 0
            longest = maxOf(longest, run)
        }
        val fence = "`".repeat(maxOf(3, longest + 1))
        return "Файл «$name»:\n$fence\n$text\n$fence"
    }

    /** Вопрос с файлами: сначала вопрос, затем файлы по порядку. */
    fun message(question: String, files: List<Pair<String, String>>): String =
        (listOf(question.trim()).filter { it.isNotEmpty() } + files.map { (n, t) -> render(n, t) }).joinToString("\n\n")

    /** Считаем весь текст, включая имена и ограждения. Отказ оставляет черновик целым. */
    fun checkedMessage(question: String, files: List<Pair<String, String>>, limit: Int): Outcome<String> {
        if (files.size > MAX_FILES) return Outcome.failure(DiagCode.VALUE_INVALID, "можно приложить до $MAX_FILES файлов")
        if (question.trim().length > limit) return Outcome.failure(DiagCode.VALUE_INVALID, "сообщение длиннее $limit знаков")
        // Проверяем нижнюю границу до построения больших строк и ограждений.
        if (files.sumOf { (name, body) -> name.length.toLong() + body.length } + question.trim().length > limit)
            return Outcome.failure(DiagCode.VALUE_INVALID, "сообщение с вложениями длиннее $limit знаков")
        if (files.any { (name, _) -> name.isBlank() || name.any(Char::isISOControl) })
            return Outcome.failure(DiagCode.VALUE_INVALID, "недопустимое имя вложения")
        val text = message(question, files)
        return if (text.length <= limit) Outcome.success(text)
        else Outcome.failure(DiagCode.VALUE_INVALID, "сообщение с вложениями длиннее $limit знаков")
    }
}

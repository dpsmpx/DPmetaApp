package com.dpsmpx.dpai.files

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.media.Heif
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonParser
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Связи папок `dpai.file-links` v1, текст файла, имена и вложения в чат (D-99). */
class FileLinkBookTest {
    private val id = IdKinds.CORRELATION.parse("cor_01J9ZQ3K8M7N6P5R4S3T2V1W0X").valueOrNull()!!
    private val sha = "a".repeat(64)
    private val link = FileLink(
        id, "Проекты", "content://com.android.externalstorage.documents/tree/primary%3AProjects", "Проекты", 1_700_000_000_000,
        mapOf("notes/a.md" to BaseEntry(sha, FileMeta(3, 10), FileMeta(3, 20))),
    )

    @Test
    fun roundTrip() {
        assertEquals(listOf(link), FileLinkBook.fromJson(FileLinkBook.toJson(listOf(link))).valueOrNull())
        val fresh = link.copy(lastSync = null, base = emptyMap())
        assertEquals(listOf(fresh), FileLinkBook.fromJson(FileLinkBook.toJson(listOf(fresh))).valueOrNull())
    }

    @Test
    fun strictReading() {
        val good = FileLinkBook.toJson(listOf(link)).toString()
        for (bad in listOf(
            good.replace("notes/a.md", "../a.md"),
            good.replace(sha, "zz"),
            good.replace("content://", "file:///"),
            good.replace("\"dir\":\"Проекты\"", "\"dir\":\"a/b\""),
            good.replace("\"title\":", "\"x\":1,\"title\":"),
            good.replace("\"version\":1", "\"version\":2"),
        )) {
            assertIs<Outcome.Failure>(FileLinkBook.fromJson(JsonParser().parse(bad).valueOrNull()!!), bad)
        }
        val twice = FileLinkBook.toJson(listOf(link, link.copy(id = IdKinds.CORRELATION.parse("cor_01J9ZQ3K8M7N6P5R4S3T2V1W0Y").valueOrNull()!!)))
        assertIs<Outcome.Failure>(FileLinkBook.fromJson(twice), "каталог копии повторяется")
    }

    @Test
    fun names() {
        assertTrue(FileNames.segmentValid("отчёт 2026.md"))
        for (bad in listOf("", ".", "..", "a/b", "a\\b", "a:b", "a\u0000b", "x".repeat(256))) assertTrue(!FileNames.segmentValid(bad), bad)
        assertEquals("Мои_файлы", FileNames.localDir("Мои/файлы", emptySet()))
        assertEquals("Docs-2", FileNames.localDir("Docs", setOf("Docs")))
        assertEquals("Docs-3", FileNames.localDir("Docs", setOf("Docs", "Docs-2")))
        assertEquals("folder", FileNames.localDir("..", emptySet()))
    }

    @Test
    fun textFiles() {
        assertEquals("привет", TextFile.decode("привет".toByteArray()).valueOrNull())
        assertEquals("x", TextFile.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte(), 'x'.code.toByte())).valueOrNull(), "BOM снят")
        for (bad in listOf(byteArrayOf(0x41, 0x00, 0x42), byteArrayOf(0xC3.toByte(), 0x28), ByteArray(11) { 0x41 })) {
            assertEquals(DiagCode.VALUE_INVALID, assertIs<Outcome.Failure>(TextFile.decode(bad, max = 10)).errors.single().code)
        }
        assertTrue(TextFile.isImage("фото.JPG"))
        assertTrue(!TextFile.isImage("readme.md"))
    }

    @Test
    fun attachments() {
        assertEquals("Вопрос?\n\nФайл «a.kt»:\n```\nfun x() = 1\n```", ChatAttachments.message(" Вопрос? ", listOf("a.kt" to "fun x() = 1")))
        // Файл с ``` внутри не закрывает блок раньше времени.
        val r = ChatAttachments.render("README.md", "пример:\n```\ncode\n```")
        assertTrue(r.startsWith("Файл «README.md»:\n````\n") && r.endsWith("\n````"), r)
    }

    @Test
    fun attachmentEncodingIsExplicitAndDoesNotChangeEditorPolicy() {
        val text = "Привет\n\uD83D\uDE80"
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        assertEquals(text, ChatAttachments.decode(text.toByteArray()).valueOrNull())
        assertEquals(text, ChatAttachments.decode(le + text.toByteArray(Charsets.UTF_16LE)).valueOrNull())
        assertEquals(text, ChatAttachments.decode(be + text.toByteArray(Charsets.UTF_16BE)).valueOrNull())
        assertIs<Outcome.Failure>(TextFile.decode(le + text.toByteArray(Charsets.UTF_16LE)))
        for (bad in listOf(
            text.toByteArray(Charsets.UTF_16LE),
            le + byteArrayOf(0x41),
            be + byteArrayOf(0xD8.toByte(), 0),
            le + byteArrayOf(0, 0),
            ByteArray(ChatAttachments.MAX_BYTES.toInt() + 1) { 0x41 },
        )) assertIs<Outcome.Failure>(ChatAttachments.decode(bad))
    }

    @Test
    fun utf32AttachmentsRequireBomAndUnicodeScalars() {
        val little = byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0, 0)
        val big = byteArrayOf(0, 0, 0xfe.toByte(), 0xff.toByte())
        val le = byteArrayOf(0x1f, 4, 0, 0, 0x80.toByte(), 0xf6.toByte(), 1, 0)
        val be = byteArrayOf(0, 0, 4, 0x1f, 0, 1, 0xf6.toByte(), 0x80.toByte())
        assertEquals("П🚀", ChatAttachments.decode(little + le).valueOrNull())
        assertEquals("П🚀", ChatAttachments.decode(big + be).valueOrNull())
        assertIs<Outcome.Failure>(ChatAttachments.decode(little))
        assertIs<Outcome.Failure>(ChatAttachments.decode(big))
        for (bad in listOf(le, be, little + byteArrayOf(1), big + byteArrayOf(0, 0, 0, 0),
            big + byteArrayOf(0, 0, 0xd8.toByte(), 0), big + byteArrayOf(0, 0x11, 0, 0))) {
            assertIs<Outcome.Failure>(ChatAttachments.decode(bad))
        }
        assertIs<Outcome.Failure>(TextFile.decode(little + le))
    }

    @Test
    fun mixedPickerRoutesRecognizedSignaturesInsteadOfGenericMime() {
        val png = byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)
        val jpeg = byteArrayOf(255.toByte(), 216.toByte(), 255.toByte())
        val webp = "RIFF0000WEBP".toByteArray()
        val pdf = "%PDF-1.7".toByteArray()
        val gif = listOf("GIF87a", "GIF89a").map { it.toByteArray() to "image/gif" }
        for ((bytes, type) in listOf(png to "image/png", jpeg to "image/jpeg", webp to "image/webp", pdf to "application/pdf") + gif) {
            for (declared in listOf(null, "application/octet-stream", type)) {
                assertEquals(type, ChatAttachments.attachmentMediaType(declared, bytes).valueOrNull())
            }
        }
        assertIs<Outcome.Success<*>>(ChatAttachments.attachmentMediaType("text/plain", "text".toByteArray()))
        assertEquals(null, ChatAttachments.attachmentMediaType(null, "text".toByteArray()).valueOrNull())
        assertIs<Outcome.Failure>(ChatAttachments.attachmentMediaType("image/jpeg", png))
        assertIs<Outcome.Failure>(ChatAttachments.attachmentMediaType("application/pdf", jpeg))
        assertIs<Outcome.Failure>(ChatAttachments.attachmentMediaType("image/gif", "GIF89b".toByteArray()))
        assertIs<Outcome.Failure>(ChatAttachments.attachmentMediaType("image/png", gif.first().first))
    }

    @Test
    fun deviceConversionRequiresMatchingMimeAndStillAvif() {
        val bmp = byteArrayOf(66, 77, 58).copyOf(58)
        assertEquals(ChatAttachments.BMP, ChatAttachments.attachmentMediaType("image/x-ms-bmp", bmp).valueOrNull())
        assertIs<Outcome.Failure>(ChatAttachments.attachmentMediaType("image/bmp", bmp.copyOf(57)))
        assertEquals(null, ChatAttachments.binaryMediaType("BM is also a text prefix".toByteArray()))
        // Однотонный AVIF 16×16, сохранённый Pillow.
        val still = java.util.Base64.getDecoder().decode(
            "AAAAIGZ0eXBhdmlmAAAAAGF2aWZtaWYxbWlhZk1BMUIAAADrbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAcGljdAAAAAAAAAAAAAAAAAAAAAAOcGl0bQAAAAAAAQAAAB5pbG9jAAAAAEQAAAEAAQAAAAEAAAETAAAAKwAAAChpaW5mAAAAAAABAAAAGmluZmUCAAAAAAEAAGF2MDFDb2xvcgAAAABqaXBycAAAAEtpcGNvAAAAFGlzcGUAAAAAAAAAEAAAABAAAAAQcGl4aQAAAAADCAgIAAAADGF2MUOBAAwAAAAAE2NvbHJuY2x4AAEADQAGgAAAABdpcG1hAAAAAAAAAAEAAQQBAoMEAAAAM21kYXQSAAoJGAz/2iAhoNCAMhwUx4eGZQIIIJ5QAAAAOtxBfmJJrQdEWgPNL5ao")
        assertEquals(Heif.AVIF, ChatAttachments.attachmentMediaType(null, still).valueOrNull())
        assertIs<Outcome.Failure>(ChatAttachments.attachmentMediaType(Heif.HEIF, still))
        assertEquals(true, Heif.isStillImage(still, Heif.AVIF))
        val movie = still + byteArrayOf(0, 0, 0, 8) + "moov".toByteArray()
        assertEquals(false, Heif.isStillImage(movie, Heif.AVIF))
        "avis".toByteArray().copyInto(still, 8)
        assertEquals(false, Heif.isStillImage(still, Heif.AVIF))
    }

    @Test
    fun heifAttachmentUsesTheContainerBrandWithEitherPickerMime() {
        for ((brand, mediaType) in listOf("heic" to Heif.HEIC, "miaf" to Heif.HEIF)) {
            val header = ByteBuffer.allocate(24).putInt(24).put("ftypmif1".toByteArray())
                .putInt(0).put("mif1$brand".toByteArray()).array()
            for (declared in listOf(null, "application/octet-stream", Heif.HEIC, Heif.HEIF)) {
                assertEquals(mediaType, ChatAttachments.attachmentMediaType(declared, header).valueOrNull())
            }
            assertIs<Outcome.Failure>(ChatAttachments.attachmentMediaType("image/png", header))
            assertIs<Outcome.Failure>(ChatAttachments.attachmentMediaType(mediaType, header.copyOf(23)))
        }
    }

    @Test
    fun attachmentBudgetRejectsUnsafeNamesAndHugeInputs() {
        assertIs<Outcome.Failure>(ChatAttachments.checkedMessage("q", listOf("bad\nname" to "body"), 1000))
        assertIs<Outcome.Failure>(ChatAttachments.checkedMessage("q", listOf("" to "body"), 1000))
        assertIs<Outcome.Failure>(ChatAttachments.checkedMessage("q", listOf("a" to "x".repeat(100_000)), 100))
        val ticks = "`".repeat(100)
        val text = ChatAttachments.render("test", ticks)
        assertTrue(text.endsWith("\n" + "`".repeat(101)))
        assertIs<Outcome.Failure>(ChatAttachments.checkedMessage("", listOf("test" to ticks), 200))
    }

    @Test
    fun messageLimitIncludesFileLabelsAndFencesWithoutTruncation() {
        val files = listOf("src/a.kt" to "val x = 1", "notes/b.txt" to "```\nописание\n```")
        val complete = ChatAttachments.message("Проверь", files)
        assertEquals(complete, ChatAttachments.checkedMessage("Проверь", files, complete.length).valueOrNull())
        assertIs<Outcome.Failure>(ChatAttachments.checkedMessage("Проверь", files, complete.length - 1))
        assertIs<Outcome.Failure>(ChatAttachments.checkedMessage("", List(ChatAttachments.MAX_FILES + 1) { "$it.txt" to "a" }, 200_000))
    }
}

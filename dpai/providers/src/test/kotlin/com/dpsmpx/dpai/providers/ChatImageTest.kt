package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.media.Heif
import com.dpsmpx.dpai.core.result.Outcome
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ChatImageTest {
    @Test
    fun staticGifVersionsKeepBytesAndAllowCommentAndTransparency() {
        val gif89 = "R0lGODlhEAAQAIEAAP8AAAAAAAAAAAAAACH+D3Rlc3QsZGVsaW1pdGVyOwAh+QQBAAAAACwAAAAAEAAQAEAIHQABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFgQEBADs="
        for (encoded in listOf(STATIC_GIF, gif89)) {
            val image = ChatImage.fromBase64("frame.gif", ChatImage.GIF, 16, 16, encoded).valueOrNull()!!
            assertEquals(ChatImage.GIF, image.mediaType)
            assertEquals(encoded, image.base64)
        }
    }

    @Test
    fun gifRejectsSecondFrameEvenWithoutLoopAndRejectsLoopOnSingleFrame() {
        val multiple = "R0lGODdhEAAQAIEAAP8AAAAAAAAAAAAAACwAAAAAEAAQAAAIHQABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFgQEBACwCAAIABQAHAIH/AAAAAP8AAAAAAAAIDAADCBxIsKDBgwcDAgA7"
        val looping = "R0lGODlhEAAQAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAsAAAAABAAEABACB0AAQgcSLCgwYMIEypcyLChw4cQI0qcSLGixYEBAQA7"
        for (encoded in listOf(multiple, looping)) {
            assertIs<Outcome.Failure>(ChatImage.fromBase64("motion.gif", ChatImage.GIF, 16, 16, encoded))
        }
    }

    @Test
    fun gifRejectsTruncationWrongDimensionsAndExtraBytes() {
        val bytes = Base64.getDecoder().decode(STATIC_GIF)
        for (length in bytes.indices) {
            assertIs<Outcome.Failure>(ChatImage.fromBytes("cut.gif", ChatImage.GIF, 16, 16, bytes.copyOf(length)))
        }
        assertIs<Outcome.Failure>(ChatImage.fromBytes("wrong.gif", ChatImage.GIF, 16, 15, bytes))
        assertIs<Outcome.Failure>(ChatImage.fromBytes("trailing.gif", ChatImage.GIF, 16, 16, bytes + 0.toByte()))
    }

    @Test
    fun heifRoundTripPreservesBytesAndContainerMime() {
        for (type in Heif.mediaTypes) {
            val bytes = sampleHeifBytes(type)
            val image = ChatImage.fromBytes("still", type, 16, 16, bytes).valueOrNull()!!
            val restored = ChatImage.fromBase64(image.name, image.mediaType, image.width, image.height, image.base64).valueOrNull()!!
            assertEquals(type, restored.mediaType)
            assertEquals(Base64.getEncoder().encodeToString(bytes), restored.base64)
        }
    }

    @Test
    fun heifRejectsTruncationOtherFormatsAndSizeLimits() {
        val bytes = sampleHeifBytes(Heif.HEIC)
        for (length in bytes.indices) {
            assertIs<Outcome.Failure>(ChatImage.fromBytes("cut.heic", Heif.HEIC, 16, 16, bytes.copyOf(length)))
        }
        for (brand in listOf("msf1", "hevc", "avif", "avis")) {
            val incompatible = bytes.copyOf()
            brand.toByteArray().copyInto(incompatible, 8)
            assertIs<Outcome.Failure>(ChatImage.fromBytes("other.heic", Heif.HEIC, 16, 16, incompatible))
        }
        val movie = bytes + byteArrayOf(0, 0, 0, 8) + "moov".toByteArray()
        assertIs<Outcome.Failure>(ChatImage.fromBytes("movie.heic", Heif.HEIC, 16, 16, movie))
        assertIs<Outcome.Failure>(ChatImage.fromBytes("wrong.heif", Heif.HEIF, 16, 16, bytes))
        assertIs<Outcome.Failure>(ChatImage.fromBytes("large.heic", Heif.HEIC, 16, ChatImage.MAX_EDGE + 1, bytes))
        assertIs<Outcome.Failure>(ChatImage.fromBytes("large.heic", Heif.HEIC, 16, 16, bytes.copyOf(ChatImage.MAX_BYTES + 1)))
    }
}

private const val STATIC_GIF = "R0lGODdhEAAQAIEAAP8AAAAAAAAAAAAAACwAAAAAEAAQAEAIHQABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFgQEBADs="

internal fun sampleChatGif(): ChatImage = ChatImage.fromBase64("picture.gif", ChatImage.GIF, 16, 16, STATIC_GIF).valueOrNull()!!

// Однотонный снимок 16×16, сохранённый pillow-heif. У .heif только общий профиль mif1.
internal fun sampleHeifBytes(mediaType: String): ByteArray = ChatImageTest::class.java
    .getResourceAsStream("/chat-images/static.${mediaType.substringAfter('/')}")!!.use { it.readBytes() }

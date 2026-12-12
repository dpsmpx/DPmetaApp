package com.dpsmpx.dpai.providers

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
}

private const val STATIC_GIF = "R0lGODdhEAAQAIEAAP8AAAAAAAAAAAAAACwAAAAAEAAQAEAIHQABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFgQEBADs="

internal fun sampleChatGif(): ChatImage = ChatImage.fromBase64("picture.gif", ChatImage.GIF, 16, 16, STATIC_GIF).valueOrNull()!!

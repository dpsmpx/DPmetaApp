package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.providers.ChatReply
import com.dpsmpx.dpai.providers.ChatUsage
import com.dpsmpx.dpai.providers.EntryStatus
import com.dpsmpx.dpai.providers.StopKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ApiChatTurnResultTest {
    @Test fun providerTerminationAndMeasuredUsageArePreserved() {
        val expected = mapOf(StopKind.END to EntryStatus.OK, StopKind.LENGTH to EntryStatus.LENGTH,
            StopKind.REFUSAL to EntryStatus.REFUSED, StopKind.OTHER to EntryStatus.OK)
        for ((stop, status) in expected) {
            val entry = ApiChatTurnResult.reply("model", ChatReply("ответ", stop, "reason", ChatUsage.of(12, null)))
            assertEquals(status, entry.status)
            assertEquals("model", entry.model)
            assertEquals("ответ", entry.text)
            assertEquals(12L, entry.inputTokens)
            assertNull(entry.outputTokens)
            if (stop == StopKind.END) assertNull(entry.note) else assertNotNull(entry.note)
        }
    }

    @Test fun cancellationAndFailureRetainPartialTextButAreDistinguished() {
        val failure = Outcome.failure(DiagCode.INTERNAL_ERROR, "сбой")
        val cancelled = Outcome.failure(DiagCode.CANCELLED_BY_USER, "отменён")
        assertEquals(EntryStatus.CANCELLED, ApiChatTurnResult.failure("model", "часть", failure, true).status)
        assertEquals(EntryStatus.CANCELLED, ApiChatTurnResult.failure("model", "часть", cancelled, false).status)
        val entry = ApiChatTurnResult.failure("model", "часть", failure, false)
        assertEquals(EntryStatus.FAILED, entry.status)
        assertEquals("часть", entry.text)
        assertEquals("model", entry.model)
    }
}

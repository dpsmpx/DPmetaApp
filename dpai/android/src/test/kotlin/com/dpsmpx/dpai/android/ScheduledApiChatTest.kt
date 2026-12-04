package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.EntryStatus
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScheduledApiChatTest {
    @Test fun onlyTheChosenSuccessfullySavedTurnReleasesTheQueuedMessage() {
        val ids = IdGenerator(ManualClock(), RandomSource.seeded(56))
        val profile = ApiProfile(ids.next(IdKinds.ACCOUNT), "Test", ProviderKind.OPENAI_COMPATIBLE,
            "https://example.org/v1", "model", null, customHostAllowed = true)
        val turn = Cancel()
        val message = ModelsStore.Submission("Проверь", "Проверь", emptyList(), profile, null, null, null, null)
        val queued = ModelsStore.Scheduled(message, turn, null, "unconfigured", ApiChatAccess.TEXT)

        assertFalse(queued.copy(after = null).follows(turn, EntryStatus.OK), "восстановленный вопрос не запускается сам")
        assertTrue(queued.follows(turn, EntryStatus.OK))
        assertTrue(queued.follows(turn, EntryStatus.LENGTH))
        assertFalse(queued.follows(Cancel(), EntryStatus.OK))
        for (status in listOf(EntryStatus.REFUSED, EntryStatus.CANCELLED, EntryStatus.FAILED, null)) {
            assertFalse(queued.follows(turn, status))
        }
        turn.cancel()
        assertFalse(queued.follows(turn, EntryStatus.OK))
    }
}

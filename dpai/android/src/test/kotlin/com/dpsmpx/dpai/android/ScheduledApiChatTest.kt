package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.EntryStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScheduledApiChatTest {
    @Test fun onlyTheChosenSuccessfullySavedTurnReleasesTheQueuedMessage() {
        val ids = IdGenerator(ManualClock(), RandomSource.seeded(56))
        val profile = ApiProfile(ids.next(IdKinds.ACCOUNT), "Test", ProviderKind.OPENAI_COMPATIBLE,
            "https://example.org/v1", "model", null, customHostAllowed = true)
        val turn = Cancel()
        val message = ApiChatSubmission("Проверь", "Проверь", emptyList(), profile, null, null, null, null)
        val queued = ScheduledApiMessage(message, turn, null, "unconfigured", ApiChatAccess.TEXT)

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

    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(57))
    private val profile = ApiProfile(ids.next(IdKinds.ACCOUNT), "Test", ProviderKind.OPENAI_COMPATIBLE,
        "https://example.org/v1", "model", null, customHostAllowed = true)
    private val turn = Cancel()
    private val message = ApiChatSubmission("Проверь", "Проверь", emptyList(), profile, null, null, null, null)
    private val queued = ScheduledApiMessage(message, turn, null, "unconfigured", ApiChatAccess.TEXT)
    private val conversation = Conversation(ids.next(IdKinds.CORRELATION), profile.id, "Test", emptyList())

    private fun environment(revision: String = "unconfigured", profiles: List<ApiProfile> = listOf(profile),
        access: ApiChatAccess = ApiChatAccess.TEXT, project: ProjectId? = null,
        workspace: (ProjectId) -> Outcome<ChatProjectFiles> = { error("text chat must not open workspace") },
    ) = ApiChatQueue.Environment({ revision }, { project }, { profiles }, { access }, workspace)

    @Test fun restoredCancelledAndUnsavedTurnsCannotAdvanceQueue() {
        val unused = ApiChatQueue.Environment({ error("read policy") }, { error("read project") },
            { error("read profiles") }, { error("read access") }, { error("open workspace") })
        fun decide(pending: ScheduledApiMessage, finished: Cancel, status: EntryStatus?, poll: Boolean = false) =
            ApiChatQueue.advance(pending, conversation, finished, status, poll, unused)

        assertEquals(ApiChatQueue.Decision.Ignore, decide(queued.copy(after = null), turn, EntryStatus.OK))
        assertEquals(ApiChatQueue.Decision.Ignore, decide(queued, Cancel(), EntryStatus.OK))
        assertEquals(ApiChatQueue.Decision.Ignore, decide(queued.copy(problem = "hold"), turn, EntryStatus.OK))
        for (status in listOf(null, EntryStatus.CANCELLED, EntryStatus.REFUSED, EntryStatus.FAILED))
            assertIs<ApiChatQueue.Decision.Hold>(decide(queued, turn, status))
        assertIs<ApiChatQueue.Decision.Hold>(decide(queued, turn, EntryStatus.OK, poll = true))
        turn.cancel()
        assertIs<ApiChatQueue.Decision.Hold>(decide(queued, turn, EntryStatus.OK))
    }

    @Test fun acceptedTurnUsesExactProfileAndCurrentPermissions() {
        fun decide(env: ApiChatQueue.Environment, conv: Conversation = conversation) =
            ApiChatQueue.advance(queued, conv, turn, EntryStatus.OK, false, env)
        val sent = assertIs<ApiChatQueue.Decision.Send>(decide(environment()))
        assertEquals(profile.model, sent.options.model)
        assertIs<ApiChatQueue.Decision.Hold>(decide(environment(revision = "changed")))
        assertIs<ApiChatQueue.Decision.Hold>(decide(environment(profiles = listOf(profile.copy(name = "changed")))))
        assertIs<ApiChatQueue.Decision.Hold>(decide(environment(access = ApiChatAccess.READ)))
        assertIs<ApiChatQueue.Decision.Hold>(decide(environment(), conversation.copy(project = ids.next(IdKinds.PROJECT))))
    }

    @Test fun projectQueueWaitsWhenProjectOrWorkspaceIsUnavailable() {
        val project = ids.next(IdKinds.PROJECT)
        val conv = conversation.copy(project = project)
        val pending = queued.copy(submission = message.copy(project = project), access = ApiChatAccess.READ)
        val missing = environment(access = ApiChatAccess.READ)
        assertEquals(ApiChatQueue.Decision.Hold("откройте проект этого разговора"),
            ApiChatQueue.advance(pending, conv, turn, EntryStatus.OK, false, missing))
        val failedWorkspace = environment(access = ApiChatAccess.READ, project = project,
            workspace = { Outcome.failure(DiagCode.STATE_CONFLICT, "дерево изменилось") })
        assertEquals(ApiChatQueue.Decision.Hold("дерево изменилось"),
            ApiChatQueue.advance(pending, conv, turn, EntryStatus.OK, false, failedWorkspace))
    }

    @Test fun draftReturnUsesIdentityAndRequiresSuccessfulPersist() {
        var writes = 0
        val stale = queued.copy(submission = message.copy())
        assertEquals(DiagCode.STATE_CONFLICT, ApiChatQueue.returnToDraft(queued, stale) { writes++; true }.errors.single().code)
        assertEquals(0, writes)
        assertEquals(DiagCode.STORAGE_IO_FAILED, ApiChatQueue.returnToDraft(queued, queued) { writes++; false }.errors.single().code)
        assertEquals(1, writes)
        val result = ApiChatQueue.returnToDraft(queued.copy(problem = "hold"), queued) { writes++; true }
        assertSame(message, result.valueOrNull())
        assertEquals(2, writes)
        assertIs<Outcome.Failure>(ApiChatQueue.returnToDraft(null, queued) { error("already removed") })
    }
}

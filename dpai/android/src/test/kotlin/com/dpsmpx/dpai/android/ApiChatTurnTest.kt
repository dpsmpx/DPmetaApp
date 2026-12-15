package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.providers.AIProvider
import com.dpsmpx.dpai.providers.ApiChatOptions
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatReply
import com.dpsmpx.dpai.providers.ChatRequest
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.ChatUsage
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.EntryStatus
import com.dpsmpx.dpai.providers.ModelInfo
import com.dpsmpx.dpai.providers.StopKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApiChatTurnTest {
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(58))
    private val profile = ApiProfile(ids.next(IdKinds.ACCOUNT), "Test", ProviderKind.OPENAI_COMPATIBLE,
        "https://example.org/v1", "model", null, customHostAllowed = true)
    private val backup = profile.copy(id = ids.next(IdKinds.ACCOUNT), model = "backup")
    private val conversation = Conversation(ids.next(IdKinds.CORRELATION), profile.id, "Test",
        listOf(ChatEntry(ChatRole.USER, "question")))
    private val message = ApiChatSubmission("question", "question", emptyList(), profile, null, null, null, null)

    private fun attempt(profile: ApiProfile = this.profile, onCall: () -> Unit = {},
        answer: (ChatRequest, (String) -> Unit) -> Outcome<ChatReply>): ApiChatAttempt =
        ApiChatAttempt(profile, ApiChatOptions.select(profile, null, null).valueOrNull()!!, object : AIProvider {
            override fun models(cancel: Cancel): Outcome<List<ModelInfo>> = Outcome.success(emptyList())
            override fun chat(request: ChatRequest, cancel: Cancel, onText: (String) -> Unit): Outcome<ChatReply> {
                onCall()
                assertIs<Outcome.Success<Unit>>(request.beforeSend!!.invoke())
                return answer(request, onText)
            }
        })

    private fun env(next: () -> ApiChatAttempt? = { error("unexpected fallback") }) =
        ApiChatTurn.Environment(clock, AiAdmission(), { listOf(profile, backup) },
            { error("unexpected workspace lookup") }, { _, _ -> error("unexpected project open") },
            { _, _, _, _, _ -> next() }, { _, _ -> "handover" }, { _, _, _ -> error("unexpected poll") })

    private fun reply(text: String) = Outcome.success(ChatReply(text, StopKind.END, null, ChatUsage.of(12, 3)))

    @Test fun textTurnStreamsAndPreservesUsage() {
        val chunks = mutableListOf<String>()
        val result = ApiChatTurn.execute(conversation, message, attempt { request, emit ->
            assertNull(request.system)
            assertTrue(request.messages.last().text.endsWith("question"))
            emit("part")
            emit(" two")
            reply("part two")
        }, ApiChatAccess.TEXT, null, Cancel(), null, false, env(), ApiChatTurn.Observers(text = { chunks += it }))
        assertEquals(listOf("part", "part two"), chunks)
        assertEquals("part two", result.entry.text)
        assertEquals(EntryStatus.OK, result.entry.status)
        assertEquals(15L, result.entry.work?.tokens?.known)
        assertNull(result.handover)
    }

    @Test fun cancelledOrStaleScheduledTurnNeverCallsProvider() {
        var sends = 0
        val initial = attempt(onCall = { sends++ }) { _, _ -> reply("unexpected") }
        val cancel = Cancel().apply { cancel() }
        val stopped = ApiChatTurn.execute(conversation, message, initial, ApiChatAccess.TEXT,
            null, cancel, null, false, env())
        assertEquals(EntryStatus.CANCELLED, stopped.entry.status)
        val pending = ScheduledApiMessage(message, null, null, "stale-policy", ApiChatAccess.TEXT)
        val stale = ApiChatTurn.execute(conversation, message, initial, ApiChatAccess.TEXT,
            null, Cancel(), pending, false, env())
        assertEquals(EntryStatus.FAILED, stale.entry.status)
        assertEquals(0, sends)
    }

    @Test fun rateLimitCanHandOverOnceBeforeAnyText() {
        val changes = mutableListOf<String>()
        val initial = attempt { _, _ -> Outcome.failure(DiagCode.PROVIDER_RATE_LIMITED, "limited") }
        val fallback = attempt(backup) { request, emit ->
            assertEquals("backup", request.model)
            emit("answer")
            reply("answer")
        }
        var retries = 0
        val result = ApiChatTurn.execute(conversation, message.copy(handoverRevision = "unconfigured"), initial,
            ApiChatAccess.TEXT, null, Cancel(), null, false, env { retries++; fallback },
            ApiChatTurn.Observers(handover = { model, _ -> changes += model }))
        assertEquals(1, retries)
        assertEquals(listOf("backup"), changes)
        assertEquals("backup", result.entry.model)
        assertEquals("handover", result.handover)
        assertEquals(EntryStatus.OK, result.entry.status)
    }

    @Test fun partialResponseCannotTriggerAnotherSend() {
        var retries = 0
        val initial = attempt { _, emit ->
            emit("partial")
            Outcome.failure(DiagCode.PROVIDER_RATE_LIMITED, "limited")
        }
        val result = ApiChatTurn.execute(conversation, message.copy(handoverRevision = "unconfigured"), initial,
            ApiChatAccess.TEXT, null, Cancel(), null, false, env { retries++; null })
        assertEquals(0, retries)
        assertEquals("partial", result.entry.text)
        assertEquals(EntryStatus.FAILED, result.entry.status)
    }
}

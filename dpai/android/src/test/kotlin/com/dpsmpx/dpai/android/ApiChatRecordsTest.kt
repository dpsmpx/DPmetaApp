package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.measure.ChatDecisions
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.execution.claude.TurnStatus
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.providers.ApiChatOptions
import com.dpsmpx.dpai.providers.ChatBook
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatPdf
import com.dpsmpx.dpai.core.chat.ChatPoll
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.core.chat.PollQuestion
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.storage.vfs.Vfs
import com.dpsmpx.dpai.ui.AgentDelta
import com.dpsmpx.dpai.ui.ChatLine
import com.dpsmpx.dpai.ui.CommandEvidence
import com.dpsmpx.dpai.ui.TrialExecutor
import com.dpsmpx.dpai.ui.DraftCipher
import com.dpsmpx.dpai.ui.agentSeries
import java.io.IOException
import java.nio.file.Path
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class ApiChatRecordsTest {
    @TempDir lateinit var dir: Path
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(58))
    private val cipher = TestCipher()
    private val profile = ApiProfile(ids.next(IdKinds.ACCOUNT), "Test", ProviderKind.ANTHROPIC,
        "https://api.anthropic.com/v1", "model", null, customHostAllowed = false)
    private val chat = Conversation(ids.next(IdKinds.CORRELATION), profile.id, "Проверка",
        listOf(ChatEntry(ChatRole.USER, "Первый вопрос")), ids.next(IdKinds.PROJECT))
    private val question = "Отложенный вопрос 🧩"
    private val file = ChatFileAttachments.Entry("src/a.kt", "private queued file marker", "ab".repeat(32))
    private val message = ApiChatSubmission(question, ChatAttachments.message(question, listOf(file.part)), listOf(file), profile,
        chat.project, "chosen", "high", "cd".repeat(32))

    private fun store(vfs: Vfs = NioVfs(dir), cipher: DraftCipher = this.cipher) = ApiChatRecords(DocumentStore(vfs, "docs"), cipher)

    @Test fun quickStartSurvivesRestartBeforeFirstMessage() {
        val blank = chat.copy(entries = emptyList(), title = "")
        assertIs<Outcome.Success<Unit>>(store().write(listOf(blank), emptyMap(), required = blank.id))
        assertEquals(blank, store().read().valueOrNull()!!.chats.single())
    }

    @Test fun attachAndSwitchKeepTheConversationAndPersistTheNewProject() {
        val original = chat.copy(project = null)
        val next = ids.next(IdKinds.PROJECT)
        for (project in listOf(chat.project, next)) {
            val changed = original.copy(project = project)
            assertIs<Outcome.Success<*>>(store().write(listOf(changed), emptyMap(), required = original.id))
            val reopened = store().read().valueOrNull()!!.chats.single()
            assertEquals(original.id, reopened.id)
            assertEquals(project, reopened.project)
            assertEquals(original.entries, reopened.entries)
        }
    }

    @Test fun sameProfileAndModelAcrossChatsShareOnlyTheirOwnPollCounts() {
        val poll = ChatPoll(ids.next(IdKinds.OPERATION), PollQuestion("Which?", listOf("A", "B"), true),
            profile.id, "ab".repeat(32), null)
        val reply = ChatEntry(ChatRole.ASSISTANT, "choose", model = "alpha", poll = poll)
        fun history(entry: ChatEntry) = chat.copy(id = ids.next(IdKinds.CORRELATION), entries = chat.entries + entry)
        val chats = listOf(history(reply), history(reply.copy(poll = poll.copy(answer = "A"))),
            history(reply.copy(poll = null)), history(reply.copy(model = "beta")),
            history(reply).copy(profile = ids.next(IdKinds.ACCOUNT)), history(reply.copy(model = null)),
            history(reply.copy(model = null)))
        val rows = agentSeries(chats.flatMap(::apiTrials), emptyList(), false)
        assertEquals(5, rows.size)
        val row = rows.first()
        assertEquals(3, row.attempts)
        assertEquals(1, row.completed)
        assertEquals(2, row.polls)
        assertEquals(1, row.answered)
        assertEquals(3, row.pollSamples)
    }

    @Test fun permissionTotalsSurviveReopeningAndExcludeUnmeasuredTurns() {
        val user = chat.entries.single()
        val reply = ChatEntry(ChatRole.ASSISTANT, "finished", model = "alpha")
        val history = chat.copy(entries = listOf(user, reply, user, reply.copy(decisions = ChatDecisions(1, 2, 0)),
            user, reply.copy(decisions = ChatDecisions(2, 0, 1)), user, reply.copy(decisions = ChatDecisions(0, 0, 0))))
        assertIs<Outcome.Success<Unit>>(store().write(listOf(history), emptyMap(), required = chat.id))
        val row = agentSeries(apiTrials(store().read().valueOrNull()!!.chats.single()), emptyList(), false).single()
        assertEquals(4, row.attempts)
        assertEquals(3, row.decisionSamples)
        assertEquals(3L, row.approved)
        assertEquals(2L, row.declined)
        assertEquals(1L, row.unanswered)
    }

    @Test fun noApiCallsAndMissingHistoryStayDistinctAfterReopening() {
        val user = chat.entries.single()
        val empty = ChatTools.Recorder().projectSummary()
        val measured = ChatEntry(ChatRole.ASSISTANT, "OK", model = "alpha", work = ChatWork(ChatTokens(10), 80, empty))
        val history = chat.copy(entries = listOf(user, measured, user, measured.copy(work = null)))
        assertTrue(store().write(listOf(history), emptyMap()).isSuccess)
        val attempts = apiTrials(store().read().valueOrNull()!!.chats.single())
        val optional = agentSeries(attempts, emptyList(), false).single()
        assertEquals(1, optional.accepted)
        assertEquals(1, optional.inconclusive)
        val strict = agentSeries(attempts, emptyList(), true).single()
        assertEquals(0, strict.accepted)
        assertEquals(1, strict.inconclusive)
        assertEquals(mapOf(CommandEvidence.ABSENT to 1, CommandEvidence.UNKNOWN to 1), strict.commands)
    }

    @Test fun samePromptAcrossTwoStoredApiChatsAndCliKeepsEvidenceAndBaselineSeparate() {
        val user = chat.entries.single()
        fun work(code: Long?, ms: Long, tokens: ChatTokens): ChatWork {
            val recorder = ChatTools.Recorder()
            val call = recorder.begin("run", command = true)
            recorder.finish(call, ChatToolState.FINISHED, exitCode = code)
            return ChatWork(tokens, ms, recorder.projectSummary())
        }
        val ok = ChatEntry(ChatRole.ASSISTANT, "OK", model = "alpha", work = work(0, 90, ChatTokens(30)))
        val first = chat.copy(entries = listOf(user, ok))
        val second = chat.copy(id = ids.next(IdKinds.CORRELATION), entries = listOf(
            user, ok.copy(work = work(null, 20, ChatTokens(10, true))), user.copy(text = user.text + "!"), ok))
        val other = first.copy(id = ids.next(IdKinds.CORRELATION), project = ids.next(IdKinds.PROJECT))
        assertTrue(store().write(listOf(first, second, other), emptyMap()).isSuccess)
        val session = ids.next(IdKinds.SESSION)
        val cli = listOf(ChatLine(user.text, "", mine = true, session = session), ChatLine("OK", "", session = session),
            ChatLine("", "", event = true, session = session, work = work(2, 60, ChatTokens(25)),
                turnStatus = TurnStatus.COMPLETED, cliExecutor = TrialExecutor("cli:test", "alpha", "CLI")))
        val groups = comparisonGroups(requireNotNull(chat.project), first.id.value, store().read().valueOrNull()!!.chats, cli)
        assertEquals(listOf(3, 1), groups.map { it.size })
        val (failed, passed, unknown) = groups.first()
        assertEquals(AgentDelta(-30, -5), failed.compareToBaseline(passed))
        assertEquals(AgentDelta(30, 5), passed.compareToBaseline(failed))
        assertEquals(AgentDelta(-70, null), unknown.compareToBaseline(passed))
        val (terminal, api) = agentSeries(groups.first(), listOf("OK"), true)
        assertEquals(mapOf(CommandEvidence.FAILED to 1), terminal.commands)
        assertEquals(0, terminal.accepted)
        assertEquals(mapOf(CommandEvidence.SUCCESS to 1, CommandEvidence.UNKNOWN to 1), api.commands)
        assertEquals(1, api.inconclusive)
        assertEquals(1, api.accepted)
        assertEquals(90L, api.acceptedDurationMs.value)
        assertEquals(30L, api.acceptedTokens.value)
    }

    @Test fun comparisonExcludesImportsUnsentRequestsAndBinaryTurns() {
        val user = chat.entries.single()
        val answer = ChatEntry(ChatRole.ASSISTANT, "finished", model = "alpha", inputTokens = 7, outputTokens = 3)
        val history = chat.copy(entries = listOf(user.copy(imported = true), answer.copy(imported = true),
            user, answer, user.copy(note = "PDF"), answer, user,
            answer.copy(status = com.dpsmpx.dpai.providers.EntryStatus.CANCELLED), user))
        val trials = apiTrials(history)
        assertEquals(2, trials.size)
        assertEquals(10L, trials.first().work?.tokens?.known)
        assertEquals(true, trials.first().finished)
        assertEquals(false, trials.last().finished)
        assertTrue(trials.first().executor.contains("alpha"))
        val transferred = apiTrials(chat.copy(entries = listOf(user.copy(imported = true), user.copy(text = "start"), answer)))
        assertEquals(user.text + "\n\nstart", transferred.single().prompt)
    }

    @Test fun importedStepSurvivesRestartWithoutBeingMistakenForAnInterruptedTurn() {
        val step = chat.copy(entries = listOf(ChatEntry(ChatRole.USER, "step", imported = true))).textTransfer()
        assertIs<Outcome.Success<Unit>>(store().write(listOf(step), emptyMap(), required = step.id))
        val restored = store().read().valueOrNull()!!.chats.single()
        assertFalse(restored.needsRecovery(false))
        val project = requireNotNull(restored.project).value
        assertEquals("step", restored.context(ApiChatAccess.TEXT.scope(project)).single().text)
        assertTrue(restored.context(ApiChatAccess.READ.scope(project)).isEmpty())
        val started = restored.plus(ChatEntry(ChatRole.USER, "go"))
        assertTrue(started.needsRecovery(false))
        val stopped = started.plus(ChatEntry(ChatRole.ASSISTANT, "unfinished", status = com.dpsmpx.dpai.providers.EntryStatus.CANCELLED))
        assertFalse(stopped.needsRecovery(true))
        assertEquals(listOf("step", "go"), stopped.context().map { it.text })
    }

    @Test fun restartPreservesTheQuestionFilesAndBindingWithOlderChatsStillReadable() {
        val document = DocumentStore(NioVfs(dir), "docs")
        assertIs<Outcome.Success<*>>(document.write("api-chats", ChatBook.toJson(listOf(chat))))
        assertEquals(ApiChatRecords.Stored(listOf(chat)), store().read().valueOrNull())

        val encrypted = store().seal(chat.id, message).valueOrNull()!!
        val newer = List(ChatBook.MAX_CONVERSATIONS + 1) { chat.copy(id = ids.next(IdKinds.CORRELATION)) }
        assertIs<Outcome.Success<Unit>>(store().write(listOf(chat) + newer, mapOf(chat.id to encrypted)))
        val restarted = store()
        val saved = restarted.read().valueOrNull()!!
        assertEquals(ChatBook.MAX_CONVERSATIONS, saved.chats.size)
        assertTrue(chat in saved.chats)
        assertEquals(message, restarted.open(chat.id, saved.queued.getValue(chat.id)).valueOrNull())
        assertIs<Outcome.Failure>(restarted.open(newer.first().id, encrypted))
        val disk = dir.resolve("docs").resolve("api-chats").toFile().readText()
        assertFalse(question in disk)
        assertFalse(file.text in disk)
        assertFalse(file.name in disk)
    }

    @Test fun aRedirectedGeminiModelStaysBoundToTheQueuedMessage() {
        val oldModel = "gemini-2.5-pro"
        val gemini = profile.copy(kind = ProviderKind.GEMINI, baseUrl = ProviderKind.GEMINI.fixedBaseUrl!!, model = oldModel)
        val pending = message.copy(profile = gemini, model = oldModel)
        val encrypted = store().seal(chat.id, pending).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(store().write(listOf(chat), mapOf(chat.id to encrypted)))

        val restarted = store()
        val saved = restarted.read().valueOrNull()!!.queued.getValue(chat.id)
        assertEquals(pending, restarted.open(chat.id, saved).valueOrNull())
    }

    @Test fun entryMovesFromQueueToHistoryInOneWriteAndFailedWritesKeepTheQueue() {
        val encrypted = store().seal(chat.id, message).valueOrNull()!!
        val pending = mapOf(chat.id to encrypted)
        assertIs<Outcome.Success<Unit>>(store().write(listOf(chat), pending))
        val changed = chat.plus(ChatEntry(ChatRole.USER, message.text))
        val failure = object : Vfs by NioVfs(dir) {
            override fun write(path: String, bytes: ByteArray) { throw IOException("disk full") }
        }
        assertIs<Outcome.Failure>(store(failure).write(listOf(changed), emptyMap(), chat.id))
        assertEquals(ApiChatRecords.Stored(listOf(chat), pending), store().read().valueOrNull())

        assertIs<Outcome.Success<Unit>>(store().write(listOf(changed), emptyMap(), chat.id))
        assertEquals(ApiChatRecords.Stored(listOf(changed)), store().read().valueOrNull())
    }

    @Test fun recoveredQueueCanReturnToDraftOnlyAfterDocumentCommit() {
        val records = store()
        val encrypted = records.seal(chat.id, message).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(records.write(listOf(chat), mapOf(chat.id to encrypted)))
        val restarted = store()
        val saved = restarted.read().valueOrNull()!!
        val recovered = restarted.open(chat.id, saved.queued.getValue(chat.id)).valueOrNull()!!
        val pending = ScheduledApiMessage(recovered, null, null, null, ApiChatAccess.TEXT, "recovered")
        val failure = object : Vfs by NioVfs(dir) {
            override fun write(path: String, bytes: ByteArray) { throw IOException("disk full") }
        }
        val failed = ApiChatQueue.returnToDraft(pending, pending) {
            store(failure).write(saved.chats, emptyMap()).isSuccess
        }
        assertEquals(DiagCode.STORAGE_IO_FAILED, failed.errors.single().code)
        assertEquals(saved, store().read().valueOrNull())
        val result = ApiChatQueue.returnToDraft(pending, pending) {
            restarted.write(saved.chats, emptyMap()).isSuccess
        }
        assertEquals(recovered, result.valueOrNull())
        val after = store().read().valueOrNull()!!
        assertEquals(saved.chats, after.chats)
        assertTrue(after.queued.isEmpty())
        assertIs<Outcome.Failure>(ApiChatQueue.returnToDraft(null, pending) { error("already returned") })
    }

    @Test fun imageOnlyMessageSurvivesRestartInEncryptedQueue() {
        val image = ChatImage.fromBytes("private-image.jpg", "image/jpeg", 1080, 2400,
            byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0x01).copyOf(ChatImage.MAX_BYTES)).valueOrNull()!!
        val visual = message.copy(question = "", text = chatQuestion("", image), attachments = emptyList(),
            model = "claude-sonnet-5-5", image = image)
        val encrypted = store().seal(chat.id, visual).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(store().write(listOf(chat), mapOf(chat.id to encrypted)))
        val restarted = store()
        val saved = restarted.read().valueOrNull()!!
        val restored = restarted.open(chat.id, saved.queued.getValue(chat.id)).valueOrNull()!!
        assertEquals(visual.copy(image = null), restored.copy(image = null))
        assertEquals(image.name, restored.image?.name)
        assertEquals(image.mediaType, restored.image?.mediaType)
        assertEquals(image.width, restored.image?.width)
        assertEquals(image.height, restored.image?.height)
        assertEquals(image.base64, restored.image?.base64)
        val disk = dir.resolve("docs").resolve("api-chats").toFile().readText()
        assertFalse(image.name in disk)
        assertFalse(image.base64 in disk)
    }

    @Test fun staticGifSurvivesRestartInEncryptedQueue() {
        val bytes = "R0lGODdhEAAQAIEAAP8AAAAAAAAAAAAAACwAAAAAEAAQAEAIHQABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFgQEBADs="
        val gif = ChatImage.fromBase64("frame.gif", ChatImage.GIF, 16, 16, bytes).valueOrNull()!!
        val visual = message.copy(image = gif)
        val encrypted = store().seal(chat.id, visual).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(store().write(listOf(chat), mapOf(chat.id to encrypted)))
        val restarted = store()
        val saved = restarted.read().valueOrNull()!!.queued.getValue(chat.id)
        val restored = restarted.open(chat.id, saved).valueOrNull()!!.image!!
        assertEquals(ChatImage.GIF, restored.mediaType)
        assertEquals(bytes, restored.base64)
        assertEquals(16, restored.width)
        assertEquals(16, restored.height)
    }

    @Test fun pdfAtTheByteLimitSurvivesRestartWithItsPageCountAndStaysEncrypted() {
        val bytes = "%PDF-1.7\nprivate report bytes".toByteArray().copyOf(ApiChatOptions.MAX_BINARY_BYTES.toInt())
        val pdf = ChatPdf.fromBytes("private-report.pdf", 7, bytes).valueOrNull()!!
        val document = message.copy(question = "", text = chatQuestion("", null, pdf), attachments = emptyList(),
            profile = profile.copy(kind = ProviderKind.GEMINI, baseUrl = ProviderKind.GEMINI.fixedBaseUrl!!),
            model = "gemini-4-carbon", pdf = pdf)
        val encrypted = store().seal(chat.id, document).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(store().write(listOf(chat), mapOf(chat.id to encrypted)))
        val restarted = store()
        val saved = restarted.read().valueOrNull()!!
        val more = List(2) { chat.copy(id = ids.next(IdKinds.CORRELATION)) }
        val tooMany = saved.queued + more.associate { it.id to restarted.seal(it.id, document).valueOrNull()!! }
        assertEquals(DiagCode.JSON_TOO_LARGE, restarted.write(saved.chats + more, tooMany).errors.single().code)
        val preserved = store().read().valueOrNull()!!
        assertEquals(saved, preserved)
        val restored = restarted.open(chat.id, preserved.queued.getValue(chat.id)).valueOrNull()!!
        assertEquals(document.copy(pdf = null), restored.copy(pdf = null))
        assertEquals(pdf.name, restored.pdf?.name)
        assertEquals(pdf.pages, restored.pdf?.pages)
        assertEquals(pdf.base64, restored.pdf?.base64)
        val disk = dir.resolve("docs").resolve("api-chats").toFile().readText()
        assertFalse(pdf.name in disk)
        assertFalse(pdf.base64 in disk)
    }

    @Test fun multipleBinarySnapshotsRoundTripAndStayEncrypted() {
        fun image(name: String) = ChatImage.fromBytes(name, "image/jpeg", 16, 32,
            byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1)).valueOrNull()!!
        fun pdf(name: String, pages: Int) = ChatPdf.fromBytes(name, pages, "%PDF-1.7 private bytes".toByteArray()).valueOrNull()!!
        val revision = "fa".repeat(32)
        val images = listOf(image("secret-one.jpg").fromProject(revision), image("secret-two.jpg"))
        val pdfs = listOf(pdf("secret-one.pdf", 6), pdf("secret-two.pdf", 10).fromProject(revision))
        val visual = message.copy(question = "", text = chatQuestion("", images, pdfs), attachments = emptyList(),
            image = images.first(), pdf = pdfs.first(), additionalImages = images.drop(1), additionalPdfs = pdfs.drop(1))
        val encrypted = store().seal(chat.id, visual).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(store().write(listOf(chat), mapOf(chat.id to encrypted)))
        val restarted = store()
        val restored = restarted.open(chat.id, restarted.read().valueOrNull()!!.queued.getValue(chat.id)).valueOrNull()!!
        assertEquals(visual.text, restored.text)
        assertIs<Outcome.Failure>(restored.checkProjectAttachments { id ->
            assertEquals(chat.project, id)
            Outcome.failure(DiagCode.STATE_CONFLICT, "проект удалён")
        })
        assertEquals(listOf(revision, null), restored.images.map { it.projectRevision })
        assertEquals(listOf(null, revision), restored.pdfs.map { it.projectRevision })
        assertIs<Outcome.Failure>(store().seal(chat.id, visual.copy(project = null)))
        assertIs<Outcome.Failure>(store().seal(chat.id, visual.copy(image = images.first().fromProject("invalid"))))
        val draft = ChatFileAttachments(2000)
        draft.restore(restored.attachments, restored.images, restored.pdfs)
        assertIs<Outcome.Failure>(draft.message(""))
        draft.removeImage(restored.images.first())
        assertIs<Outcome.Failure>(draft.message(""))
        draft.removePdf(restored.pdfs.last())
        assertIs<Outcome.Success<*>>(draft.message(""))
        assertEquals(images.map { it.name to it.base64 }, restored.images.map { it.name to it.base64 })
        assertEquals(pdfs.map { Triple(it.name, it.pages, it.base64) }, restored.pdfs.map { Triple(it.name, it.pages, it.base64) })
        val disk = dir.resolve("docs").resolve("api-chats").toFile().readText()
        assertFalse(revision in disk)
        for (item in images) assertFalse(item.name in disk || item.base64 in disk)
        for (item in pdfs) assertFalse(item.name in disk || item.base64 in disk)
        assertIs<Outcome.Failure>(store().seal(chat.id, visual.copy(additionalImages = images)))
        assertIs<Outcome.Failure>(store().seal(chat.id, visual.copy(pdf = pdf("too-many.pdf", 7))))
    }

    @Test fun historyWritesDoNotDiscardAnUnreadableEncryptedQuestion() {
        val encrypted = store().seal(chat.id, message).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(store().write(listOf(chat), mapOf(chat.id to encrypted)))
        val unavailable = store(cipher = TestCipher())
        val saved = unavailable.read().valueOrNull()!!
        assertIs<Outcome.Failure>(unavailable.open(chat.id, saved.queued.getValue(chat.id)))
        val changed = chat.plus(ChatEntry(ChatRole.ASSISTANT, "Ответ сохранён"))
        assertIs<Outcome.Success<Unit>>(unavailable.write(listOf(changed), saved.queued))
        assertEquals(message, store().open(chat.id, store().read().valueOrNull()!!.queued.getValue(chat.id)).valueOrNull())
    }

    @Test fun answeringPollKeepsAnIndependentQueuedMessageAcrossRestart() {
        val poll = ChatPoll(ids.next(IdKinds.OPERATION), PollQuestion("Что проверить?", listOf("Сборку", "Тесты"), false),
            profile.id, "ab".repeat(32), null)
        val open = chat.plus(ChatEntry(ChatRole.ASSISTANT, "", "model", poll = poll))
        val waiting = mapOf(chat.id to store().seal(chat.id, message).valueOrNull()!!)
        assertIs<Outcome.Success<Unit>>(store().write(listOf(open), waiting))

        val stored = store().read().valueOrNull()!!
        val (answered, answer) = stored.chats.single().answerPoll(poll.id, 1, "")!!
        val continued = answered.plus(ChatEntry(ChatRole.USER, answer))
        assertIs<Outcome.Success<Unit>>(store().write(listOf(continued), stored.queued, chat.id))

        val resumed = store().read().valueOrNull()!!
        assertEquals(ApiChatRecords.Stored(listOf(continued), waiting), resumed)
        assertEquals("Тесты", resumed.chats.single().entries[1].poll?.answer)
        assertEquals(message, store().open(chat.id, resumed.queued.getValue(chat.id)).valueOrNull())
    }

    private class TestCipher : DraftCipher {
        private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun seal(record: String, bytes: ByteArray): Outcome<ByteArray> {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key); updateAAD(record.toByteArray()) }
            return Outcome.success(cipher.iv + cipher.doFinal(bytes))
        }
        override fun open(record: String, bytes: ByteArray): Outcome<ByteArray> = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
                updateAAD(record.toByteArray())
            }
            Outcome.success(cipher.doFinal(bytes, 12, bytes.size - 12))
        } catch (_: GeneralSecurityException) {
            Outcome.failure(DiagCode.STORAGE_CORRUPTED, "копия не открыта")
        }
    }
}

package com.dpsmpx.dpmeta.app

import com.dpsmpx.dpai.core.measure.ChatToolCall
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.storage.vfs.Vfs
import com.dpsmpx.dpmeta.app.data.AskStore
import com.dpsmpx.dpmeta.app.screens.AskActions
import java.io.IOException
import java.nio.file.Path
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import org.junit.jupiter.api.io.TempDir

class AskStoreTest {
    @TempDir lateinit var dir: Path
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun pollAndIndependentQueueSurviveEncryptedHistoryWrites() {
        val fixture = javaClass.getResource("/ask/poll-v4.json")!!.readText()
        val open = AskActions.fromJson(JsonParser().parse(fixture).valueOrNull()!!).valueOrNull()!!
        fun reopen() = AskStore(NioVfs(dir), keyProvider = { key })
        assertIs<Outcome.Success<Unit>>(reopen().save(open))
        val restored = reopen().load().valueOrNull()!!
        assertEquals(open, restored)
        val (answered, prompt) = restored.answerPoll(restored.openPoll()!!.id, 1, "")!!
        val tools = ChatTools(1, 0, listOf(ChatToolCall("project_card", null, false)))
        val reply = answered.entries.last().copy(work = ChatWork(ChatTokens(23), 1500, tools))
        val history = answered.copy(entries = answered.entries.dropLast(1) + reply).plus(AskActions.Entry(true, prompt.question, 3))
        assertIs<Outcome.Success<Unit>>(reopen().save(history))
        val saved = reopen().load().valueOrNull()!!
        assertEquals("PR", saved.entries[1].poll?.answer)
        assertEquals(open.queued, saved.queued)
        assertEquals(history, saved)
    }

    @Test
    fun queuedQuestionSurvivesReopeningAndAnInterruptedWrite() {
        val vfs = NioVfs(dir)
        val store = AskStore(vfs, keyProvider = { key })
        val prior = AskActions.Entry(true, "Первый вопрос", 1)
        val files = listOf(
            AskActions.AttachedDocument("Alpha:README.md", "README.md", "private snapshot"),
            AskActions.AttachedDocument("Устройство:notes.txt", "notes.txt", "saved device text"),
        )
        val prompt = AskActions.Prompt("profile", "model", "high", "Отложенный вопрос 🧩", files, "ac".repeat(32))
        val saved = AskActions.Saved(listOf(prior), queued = prompt)
        assertIs<Outcome.Success<Unit>>(store.save(saved))
        val disk = vfs.read("ask.sealed")!!.decodeToString()
        assertFalse(prompt.question in disk)
        assertFalse("private snapshot" in disk)
        assertFalse("saved device text" in disk)
        assertEquals(saved, AskStore(NioVfs(dir), keyProvider = { key }).load().valueOrNull())

        val delivered = saved.copy(entries = listOf(prior, AskActions.Entry(true, prompt.question, 2, files = prompt.files)), queued = null)
        val torn = object : Vfs by vfs {
            override fun rename(from: String, to: String) { throw IOException("replacement failed") }
        }
        assertIs<Outcome.Failure>(AskStore(torn, keyProvider = { key }).save(delivered))
        assertEquals(saved, store.load().valueOrNull())
        assertIs<Outcome.Success<Unit>>(store.save(delivered))
        assertEquals(delivered, store.load().valueOrNull())
    }
}

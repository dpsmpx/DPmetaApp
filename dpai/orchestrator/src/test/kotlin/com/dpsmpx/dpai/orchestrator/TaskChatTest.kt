package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.measure.ChatToolCall
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.execution.claude.TurnStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Лента чата задачи (D-59): формат, пределы по роли, редактирование секретов, последние записи. */
class TaskChatTest {
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(9))

    @Test
    fun roundTripAndLimits() {
        val s = ids.next(IdKinds.SESSION)
        val tools = ChatTools(0, 1, listOf(ChatToolCall("Bash", null, true, exitCode = 1)))
        val list = TaskChat.append(
            emptyList(),
            listOf(
                TaskChat.entry(Timestamp(1), ChatRole.USER, "сделай отчёт"),
                TaskChat.entry(Timestamp(2), ChatRole.THINKING, "x".repeat(10_000), s),
                TaskChat.entry(Timestamp(3), ChatRole.ASSISTANT, "Готово.", s),
                TaskChat.entry(Timestamp(4), ChatRole.EVENT, "  ", s),
                TaskChat.entry(Timestamp(5), ChatRole.EVENT, "", s).copy(work = ChatWork(ChatTokens(20), 1000, tools)),
            ),
        )
        assertEquals(4, list.size, "запись без текста сохраняется с измерениями")
        assertTrue(list[1].text.length <= TaskChat.limit(ChatRole.THINKING) + 2, "рассуждение — кратко")
        val back = TaskChat.fromJson(JsonParser().parse(CanonicalJson.write(TaskChat.toJson(list))).valueOrNull() as JsonObject)
        assertEquals(list, back.valueOrNull())
        assertIs<Outcome.Failure>(TaskChat.fromJson(JsonParser().parse("""{"format":"dpai.task-chat","version":${TaskChat.VERSION + 1},"entries":[]}""").valueOrNull() as JsonObject))
    }

    @Test
    fun requestLinksValidateRolesOrderAndBatchSize() {
        val source = ids.next(IdKinds.SESSION)
        val target = ids.next(IdKinds.SESSION)
        val link = ChatRequestLink(ids.next(IdKinds.HANDOFF), 0, 2)
        val launch = TaskChat.entry(Timestamp(2), ChatRole.EVENT, "старт", target).copy(request = link)
        val first = TaskChat.entry(Timestamp(1), ChatRole.USER, "A", source).copy(request = link.copy(part = 1))
        val second = first.copy(text = "B", request = link.copy(part = 2))
        val batch = listOf(first, second, launch)
        assertEquals(batch, TaskChat.fromJson(TaskChat.toJson(batch)).valueOrNull())
        val parts = batch.take(2).map { it.request!! to it.text }
        assertEquals("A\n\nB", link.prompt(parts))
        assertEquals(null, link.prompt(parts.reversed()))
        assertEquals(null, link.prompt(parts + parts))
        assertEquals(null, link.copy(handoff = ids.next(IdKinds.HANDOFF)).prompt(parts))
        for (bad in listOf(launch.copy(session = null), first.copy(request = link), launch.copy(request = first.request),
            launch.copy(request = link.copy(count = QueuedMessages.MAX + 1)), second.copy(request = link.copy(part = 3))))
            assertIs<Outcome.Failure>(TaskChat.fromJson(TaskChat.toJson(listOf(bad))))
    }

    @Test
    fun terminalStatusRequiresSessionAndWorkAndIsNeverInferredForOldEntries() {
        val session = ids.next(IdKinds.SESSION)
        val event = TaskChat.entry(Timestamp(5), ChatRole.EVENT, "COMPLETED", session)
            .copy(work = ChatWork(ChatTokens(20), 1000))
        val old = TaskChat.toJson(listOf(event))
        val v4 = JsonObject(old.fields + ("version" to com.dpsmpx.dpai.core.serialization.JsonNumber.of(4L)))
        assertEquals(listOf(event), TaskChat.fromJson(v4).valueOrNull())
        val completed = event.copy(turnStatus = TurnStatus.COMPLETED)
        val v5 = JsonObject(TaskChat.toJson(listOf(completed)).fields +
            ("version" to com.dpsmpx.dpai.core.serialization.JsonNumber.of(5L)))
        assertEquals(listOf(completed), TaskChat.fromJson(v5).valueOrNull())
        val results = TurnStatus.entries.map { event.copy(turnStatus = it) }
        assertEquals(results, TaskChat.fromJson(TaskChat.toJson(results)).valueOrNull())
        for (invalid in listOf(completed.copy(role = ChatRole.ASSISTANT), completed.copy(session = null), completed.copy(work = null)))
            assertIs<Outcome.Failure>(TaskChat.fromJson(TaskChat.toJson(listOf(invalid))))
        val invalid = CanonicalJson.write(TaskChat.toJson(listOf(completed))).replace("COMPLETED", "MAYBE")
        assertIs<Outcome.Failure>(TaskChat.fromJson(JsonParser().parse(invalid).valueOrNull() as JsonObject))
    }

    @Test
    fun completedPollReplacesTheFenceAndRoundTripsWithAnEmptyBody() {
        val s = ids.next(IdKinds.SESSION)
        val block = "```dpai-poll\n" + """{"question":"Что проверить?","options":["Сборку","Тесты"],"allowText":false}""" + "\n```"
        val original = listOf(TaskChat.entry(Timestamp(5), ChatRole.ASSISTANT, block, s))
        val open = TaskChat.addPoll(original, s, Timestamp(6), block, Executor.CODEX) { ids.next(IdKinds.OPERATION) }.single()
        assertEquals("", open.text)
        assertEquals(Executor.CODEX, open.poll?.executor)
        val answered = open.copy(poll = open.poll!!.copy(answer = "Тесты"))
        val history = TaskChat.append(emptyList(), listOf(answered))
        assertEquals(listOf(answered), TaskChat.fromJson(TaskChat.toJson(history)).valueOrNull())
        val fixture = javaClass.getResource("/task-chat/poll-v3.json")!!.readText()
        val stored = TaskChat.fromJson(JsonParser().parse(fixture).valueOrNull() as JsonObject).valueOrNull()!!.single().poll!!
        assertEquals(answered.poll, stored.copy(id = answered.poll!!.id))
    }

    @Test
    fun secretsAreRedactedAndOnlyTheLatestKept() {
        val token = "sk-ant-" + "api03-" + "A".repeat(40)
        assertTrue(token !in TaskChat.entry(Timestamp(1), ChatRole.ASSISTANT, "ключ $token").text, "секрет не попадает в ленту (D-14)")
        val many = (1..TaskChat.MAX + 10).map { TaskChat.entry(Timestamp(it.toLong()), ChatRole.EVENT, "событие $it") }
        val kept = TaskChat.append(emptyList(), many)
        assertEquals(TaskChat.MAX, kept.size)
        assertEquals("событие 11", kept.first().text)
    }

    @Test
    fun queuedMessagesRoundTrip() {
        // D-60: очередь сообщений задачи переживает перезапуск.
        val list = listOf(QueuedMessage("первое", Timestamp(1)), QueuedMessage("второе", Timestamp(2), model = "sonnet", effort = "high"))
        val back = QueuedMessages.fromJson(JsonParser().parse(CanonicalJson.write(QueuedMessages.toJson(list))).valueOrNull() as JsonObject)
        assertEquals(list, back.valueOrNull())
    }

    @Test
    fun queueRejectsPartialDecodingAndPreservesLegacyRecords() {
        fun read(raw: String) = QueuedMessages.fromJson(JsonParser().parse(raw).valueOrNull() as JsonObject)
        val legacy = read("""{"format":"dpai.task-queued","version":1,"messages":[{"text":"старое","at":1}]}""")
        assertEquals(listOf(QueuedMessage("старое", Timestamp(1))), legacy.valueOrNull())
        val valid = QueuedMessage("новое", Timestamp(2), id = ids.next(IdKinds.OPERATION))
        assertEquals(listOf(valid), QueuedMessages.fromJson(QueuedMessages.toJson(listOf(valid))).valueOrNull())
        assertIs<Outcome.Failure>(read("""{"format":"dpai.task-queued","version":2,"messages":[{"text":"старое","at":1},42]}"""))
        assertIs<Outcome.Failure>(read("""{"format":"dpai.task-queued","version":2,"messages":[{"text":" ","at":1}]}"""))
        assertIs<Outcome.Failure>(read("""{"format":"dpai.task-queued","version":${QueuedMessages.VERSION + 1},"messages":[]}"""))
        val binding = com.dpsmpx.dpai.contexts.CliFileBinding("a".repeat(64), listOf("src/large.log"))
        val bound = valid.copy(fileBinding = binding)
        assertEquals(listOf(bound), QueuedMessages.fromJson(QueuedMessages.toJson(listOf(bound))).valueOrNull())
        assertTrue(QueuedMessages.revision(listOf(bound)) != QueuedMessages.revision(listOf(valid)))
        assertIs<Outcome.Failure>(com.dpsmpx.dpai.contexts.CliFileBinding.merge(listOf(binding, binding.copy(revision = "b".repeat(64)))))
        assertEquals(binding, com.dpsmpx.dpai.contexts.CliFileBinding.merge(listOf(binding, binding)).valueOrNull())
        assertIs<Outcome.Failure>(QueuedMessages.fromJson(QueuedMessages.toJson(listOf(valid, valid))))
        val tooMany = List(QueuedMessages.MAX + 1) { QueuedMessage("сообщение", Timestamp(it.toLong())) }
        assertIs<Outcome.Failure>(QueuedMessages.fromJson(QueuedMessages.toJson(tooMany)))
    }

    @Test
    fun backgroundJobsAndPinRoundTrip() {
        // D-66: фоновые команды и слот следующего хода переживают перезапуск.
        val s = ids.next(IdKinds.SESSION)
        val jobs = listOf(BackgroundJob(Timestamp(5), s, "npm run dev"))
        assertEquals(jobs, BackgroundJobs.fromJson(JsonParser().parse(CanonicalJson.write(BackgroundJobs.toJson(jobs))).valueOrNull() as JsonObject).valueOrNull())
        val target = ids.next(IdKinds.TARGET)
        assertEquals(target, TaskPin.fromJson(JsonParser().parse(CanonicalJson.write(TaskPin.toJson(target))).valueOrNull() as JsonObject).valueOrNull())
    }
}

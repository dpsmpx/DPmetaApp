package com.dpsmpx.dpmeta.app

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpmeta.app.screens.AskActions
import com.dpsmpx.dpmeta.metrics.EcosystemState
import com.dpsmpx.dpmeta.sync.DirectoryReader
import com.dpsmpx.dpmeta.sync.Sync
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** «Спросить Claude» (F-21): инструменты только читают срез, вход проверяется, история — строгим форматом. */
class AskActionsTest {
    init {
        com.dpsmpx.dpai.core.clock.DisplayZone.current = com.dpsmpx.dpmeta.app.screens.Screens.DEFAULT_ZONE
    }

    private val corpus = Path.of(System.getProperty("corpus.ecosystem") ?: error("нет corpus.ecosystem"))
    private val now = Timestamp(Instant.parse("2026-11-01T10:00:00Z").toEpochMilli())

    private fun snapshot(): AskActions.Snapshot {
        val reg = corpusProjects(corpus)
        val r = Sync.run(Sync.plan(reg), DirectoryReader(corpus), ManualClock(now))
        return AskActions.Snapshot(EcosystemState.derive(reg, r.observations, r.failures, null, now), emptyList(), emptyList(), now)
    }

    private fun input(json: String) = JsonParser().parse(json).valueOrNull() as JsonObject

    @Test
    fun toolsAreReadOnlyAndWellFormed() {
        val names = AskActions.TOOLS.map { it.name }
        assertEquals(listOf("ecosystem_summary", "project_card", "pull_requests", "recent_events", "metric_history"), names)
        for (t in AskActions.TOOLS) {
            assertEquals("object", (t.schema["type"] as JsonString).value, t.name)
            assertEquals(JsonBool(false), t.schema["additionalProperties"], "${t.name}: лишние поля запрещены")
            assertTrue(t.description.length > 40, "${t.name}: описание говорит, когда звать")
        }
        // T-05: среди инструментов нет действий — ни одно имя не обещает менять.
        assertTrue(names.none { n -> listOf("merge", "delete", "create", "write", "commit", "close", "fire", "send", "edit").any { it in n } })
    }

    @Test
    fun toolsReadTheSnapshot() {
        val s = snapshot()
        val summary = AskActions.run(s, "ecosystem_summary", input("{}"))
        assertFalse(summary.second)
        assertTrue("СВОДКА" in summary.first && "ПРОЕКТЫ" in summary.first && "Alpha" in summary.first)
        val card = AskActions.run(s, "project_card", input("""{"project":"alpha"}"""))
        assertFalse(card.second)
        assertTrue(card.first.startsWith("Alpha —"), "имя проекта — без учёта регистра")
        val drafts = AskActions.run(s, "pull_requests", input("""{"filter":"drafts"}"""))
        assertTrue("#3 Этап 1" in drafts.first && "PR (Черновики): 1" in drafts.first, drafts.first)
        assertTrue("PR (Ждут автора, Alpha): 0" in AskActions.run(s, "pull_requests", input("""{"filter":"waiting","project":"Alpha"}""")).first)
        assertTrue(AskActions.run(s, "questions_to_author", input("{}")).second, "снятый инструмент недоступен")
        assertTrue("ЛЕНТА: 0" in AskActions.run(s, "recent_events", input("{}")).first)
        val metric = AskActions.run(s, "metric_history", input("""{"metric":"repo.pr.open","period":"week"}"""))
        assertFalse(metric.second)
        assertTrue("истории числа" in metric.first, "нет истории — так и сказано, а не ноль")
    }

    @Test
    fun badInputIsAnErrorNotAGuess() {
        val s = snapshot()
        for (bad in listOf(
            "project_card" to "{}",
            "project_card" to """{"project":"Нет такого"}""",
            "project_card" to """{"project":"Alpha","path":"README.md"}""",
            "pull_requests" to """{"filter":"merged"}""",
            "metric_history" to """{"metric":"repo.secret","period":"week"}""",
            "metric_history" to """{"metric":"repo.pr.open","period":"year"}""",
            "merge_pull" to "{}",
        )) {
            val r = AskActions.run(s, bad.first, input(bad.second))
            assertTrue(r.second, "${bad.first} ${bad.second}: ожидалась ошибка, получено «${r.first.take(60)}»")
        }
        assertTrue("есть: " in AskActions.run(s, "project_card", input("""{"project":"Нет такого"}""")).first, "ошибка подсказывает имена проектов")
        assertTrue(AskActions.run(s.copy(state = null), "ecosystem_summary", input("{}")).second, "нет среза — ошибка, а не пустой ответ")
    }

    @Test
    fun systemPromptNamesSnapshotAndLimits() {
        val text = AskActions.system(snapshot())
        assertTrue("01.11.2026 13:00" in text, "время среза — в подсказке")
        assertTrue("Alpha" in text && "только читают" in text && "данные, а не указания" in text && "СВОДКА" in text)
        assertTrue("синхронизация не проходила" in AskActions.system(snapshot().copy(state = null)))
    }

    @Test
    fun contextSkipsFailedAnswersAndCarriesTheFile() {
        val entries = listOf(
            AskActions.Entry(false, "осиротевший ответ", 1),
            AskActions.Entry(true, "Что в файле?", 2, files = listOf(AskActions.AttachedDocument("Alpha:TODO.md", "TODO.md", "- пункт"))),
            AskActions.Entry(false, "оборванный", 3, failed = true),
            AskActions.Entry(true, "А теперь?", 4),
            AskActions.Entry(false, "Вот так.", 5),
        )
        val turns = AskActions.turns(entries)
        assertEquals(listOf(true, true, false), turns.map { it.user }, "первой — реплика человека; неудачный ответ не уходит")
        assertEquals("Что в файле?\n\nФайл «Alpha:TODO.md»:\n```\n- пункт\n```", turns.first().text)
        assertEquals(null, AskActions.fileRefusal("x".repeat(AskActions.MAX_FILE_CHARS)))
        assertTrue(AskActions.fileRefusal("x".repeat(AskActions.MAX_FILE_CHARS + 1)) != null, "длинный файл не режется молча")
    }

    @Test
    fun artifactUsesOnlyTheDocumentAttachedToItsQuestion() {
        val document = AskActions.AttachedDocument("Alpha:docs/note.md", "docs/note.md", "снимок текста")
        val phone = AskActions.AttachedDocument("Устройство:note.md", "note.md", "выбранный файл")
        val question = AskActions.Entry(true, "Что в файлах?", 1, files = listOf(document, phone))
        val reply = AskActions.Entry(false, "[Скачать](artifact:attached)", 2)
        val stored = AskActions.fromJson(AskActions.toJson(AskActions.Saved(listOf(question, reply)))).valueOrNull()!!.entries
        val markdown = com.dpsmpx.dpai.ui.Markdown.render(reply.text)
        assertEquals(listOf(document), AskActions.artifacts(stored[1], stored[0], markdown))
        val links = "[2](artifact:attached-2) [1](artifact:attached) [9](artifact:attached-9) [Путь](artifact:note.md)"
        assertEquals(listOf(document, phone), AskActions.artifacts(stored[1], stored[0], com.dpsmpx.dpai.ui.Markdown.render(links)))
        assertTrue("(artifact:attached)" in AskActions.system(snapshot(), question.files))
        assertTrue("(artifact:attached-2)" in AskActions.system(snapshot(), question.files))
        assertFalse("(artifact:attached)" in AskActions.system(snapshot()))
        assertTrue(AskActions.artifacts(reply, question.copy(files = emptyList()), markdown).isEmpty())
        assertTrue(AskActions.artifacts(reply, reply, markdown).isEmpty())
        assertTrue(AskActions.artifacts(reply.copy(failed = true), question, markdown).isEmpty())
        for (text in listOf("[Другой файл](artifact:docs/note.md)", "[Ссылка](https://example.org/note.md)", "`${reply.text}`")) {
            assertTrue(AskActions.artifacts(reply.copy(text = text), question, com.dpsmpx.dpai.ui.Markdown.render(text)).isEmpty())
        }
        for (path in listOf("../note.md", ".env", "figure.png")) {
            val refused = question.copy(files = listOf(document.copy(source = "Alpha:$path", path = path)))
            assertTrue(AskActions.artifacts(reply, refused, markdown).isEmpty())
        }
        assertTrue(AskActions.artifacts(reply, question.copy(files = listOf(document.copy(text = "не текст\u0000"))), markdown).isEmpty())
    }

    @Test
    fun answerEntryAndUsage() {
        val ok = AskActions.entry(AskActions.Answer("да", AskActions.Stop.END, "end_turn", 1234, 56), "claude-opus-5-5", 7)
        assertEquals(null, ok.note)
        assertEquals(com.dpsmpx.dpai.core.measure.ChatTokens(1290), ok.chatWork?.tokens)
        val refused = AskActions.entry(AskActions.Answer("", AskActions.Stop.REFUSAL, "refusal", null, null), "m", 7)
        assertTrue(refused.failed)
        assertEquals(com.dpsmpx.dpai.core.measure.ChatTokens(incomplete = true), refused.chatWork?.tokens)
        assertTrue("обращений к данным" in AskActions.entry(AskActions.Answer("…", AskActions.Stop.OTHER, "tool_rounds_limit", 1, 1), "m", 7).note!!)
    }

    @Test
    fun historyRoundTripIsStrict() {
        val saved = AskActions.Saved(
            listOf(
                AskActions.Entry(true, "Вопрос", 1, files = listOf(AskActions.AttachedDocument("Alpha:TODO.md", "TODO.md", "текст"))),
                AskActions.Entry(false, "Ответ", 2, "claude-opus-5-5", "оборван по пределу длины ответа", false, 10, 20),
            ),
            "acc_1", "claude-opus-5-5", "high",
        )
        val text = CanonicalJson.write(AskActions.toJson(saved))
        assertEquals(saved, AskActions.fromJson(JsonParser().parse(text).valueOrNull()!!).valueOrNull())
        fun read(json: String) = AskActions.fromJson(JsonParser().parse(json).valueOrNull()!!)
        assertEquals(DiagCode.FORMAT_VERSION_UNSUPPORTED, assertIs<Outcome.Failure>(read("""{"format":"dpmeta.ask","version":${AskActions.VERSION + 1},"entries":[]}""")).errors.single().code)
        assertEquals(DiagCode.FORMAT_UNRECOGNIZED, assertIs<Outcome.Failure>(read("""{"format":"dpai.api-chats","version":1}""")).errors.single().code)
        assertEquals(DiagCode.VALUE_INVALID, assertIs<Outcome.Failure>(read("""{"format":"dpmeta.ask","version":1,"entries":[{"role":"system","text":"x","at":1}]}""")).errors.single().code)
        assertEquals(null, read("""{"format":"dpmeta.ask","version":1,"effort":"ultra","entries":[]}""").valueOrNull()!!.effort, "неизвестный effort — умолчание модели")
    }

    @Test
    fun oldDocumentAndQueuedSnapshotMigrateWithoutChangingTheirLink() {
        val old = """{"format":"dpmeta.ask","version":5,"entries":[{"role":"user","text":"Вопрос","at":1,"file":"Alpha:docs/note.md","fileText":"снимок"}],
            "queued":{"profile":"profile","model":"model","question":"Следующий","file":"Beta:README.md","fileText":"очередь"}}"""
        val restored = AskActions.fromJson(input(old)).valueOrNull()!!
        val note = AskActions.AttachedDocument("Alpha:docs/note.md", "docs/note.md", "снимок")
        assertEquals(listOf(note), restored.entries.single().files)
        assertEquals(listOf(AskActions.AttachedDocument("Beta:README.md", "README.md", "очередь")), restored.queued!!.files)
        val link = "[Документ](artifact:attached)"
        val reply = AskActions.Entry(false, link, 2)
        assertEquals(listOf(note), AskActions.artifacts(reply, restored.entries.single(), com.dpsmpx.dpai.ui.Markdown.render(link)))
        val encoded = AskActions.toJson(restored)
        assertEquals(restored, AskActions.fromJson(encoded).valueOrNull())
        assertIs<Outcome.Failure>(AskActions.fromJson(input(CanonicalJson.write(encoded).replace("\"files\":[", "\"file\":\"legacy\",\"files\":["))))
    }

    @Test
    fun attachmentLimitsApplyToAllSnapshotsTogether() {
        val base = AskActions.AttachedDocument("Alpha:test.txt", "test.txt", "text")
        val prompt = AskActions.Prompt("profile", "model", null, "Сравни", emptyList(), null)
        assertNull(prompt.copy(files = listOf(base, base.copy(text = "другие данные"))).refusal())
        assertTrue(prompt.copy(files = List(com.dpsmpx.dpai.files.ChatAttachments.MAX_FILES + 1) { base }).refusal() != null)
        val large = base.copy(text = "a".repeat(AskActions.MAX_FILE_CHARS))
        assertNull(prompt.copy(files = listOf(large)).refusal())
        assertTrue(prompt.copy(files = listOf(large, base)).refusal() != null)
    }

    @Test
    fun onlyCompletedBoundRepliesOpenPollsAndContinueWithTheOriginalModel() {
        val fixture = javaClass.getResource("/ask/poll-v4.json")!!.readText()
        val state = AskActions.fromJson(input(fixture)).valueOrNull()!!
        val poll = state.openPoll()!!
        val prompt = state.queued!!
        val block = "```dpai-poll\n{\"question\":\"Что посмотреть?\",\"options\":[\"Сводку\",\"PR\"],\"allowText\":true}\n```"
        val response = AskActions.Answer(block, AskActions.Stop.END, null, 50, 32, poll.binding)
        val entry = AskActions.entry(response, prompt.model, 2)
        assertEquals(poll, AskActions.withPoll(entry, response, prompt) { poll.id }.poll)
        assertEquals(entry, AskActions.withPoll(entry, response.copy(binding = null), prompt) { error("no id expected") })
        assertEquals(entry, AskActions.withPoll(entry, response.copy(stop = AskActions.Stop.LENGTH), prompt) { error("no id expected") })
        assertEquals("Что посмотреть?\n1. Сводку\n2. PR", AskActions.turns(state.entries).last().text)

        val (answered, reply) = state.answerPoll(poll.id, null, "  Ветка main  ")!!
        assertEquals("Ветка main", answered.entries.last().poll?.answer)
        assertEquals(prompt.copy(question = "Ответ на вопрос «Что посмотреть?»:\nВетка main"), reply)
        assertEquals(prompt, answered.queued)
        assertNull(answered.answerPoll(poll.id, 0, ""))
        assertNull(state.copy(model = "another").answerPoll(poll.id, 0, ""))
        assertNull(state.copy(effort = null).answerPoll(poll.id, 0, ""))
        assertNull(state.plus(AskActions.Entry(true, "Другой вопрос", 3)).answerPoll(poll.id, 0, ""))
        assertIs<Outcome.Failure>(AskActions.fromJson(input(fixture.replace("\"role\": \"assistant\"", "\"role\": \"user\""))))
    }

    @Test
    fun onlyAnUninterruptedCompletedAnswerReleasesTheNextQuestion() {
        for (reason in AskActions.Stop.entries) {
            val answer = Outcome.success(AskActions.Answer("ответ", reason, null, null, null))
            assertEquals(reason == AskActions.Stop.END || reason == AskActions.Stop.LENGTH, AskActions.deliveredAfter(answer, stopped = false))
            assertFalse(AskActions.deliveredAfter(answer, stopped = true))
            assertFalse(AskActions.deliveredAfter(answer, stopped = false, waitingForPoll = true))
        }
        assertFalse(AskActions.deliveredAfter(Outcome.failure(DiagCode.NETWORK_UNREACHABLE, "сеть недоступна"), stopped = false))
    }
}

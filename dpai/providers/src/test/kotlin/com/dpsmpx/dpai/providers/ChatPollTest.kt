package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.chat.ChatPoll
import com.dpsmpx.dpai.core.chat.PollQuestion
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.serialization.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChatPollTest {
    private val payload = """{"question":"Что проверить?","options":["Сборку","Тесты"],"allowText":true}"""
    private val block = "```dpai-poll\n$payload\n```"
    private val question = PollQuestion("Что проверить?", listOf("Сборку", "Тесты"), true)
    private val suffix = "01J9ZQ3K8M7N6P5R4S3T2V1W0X"
    private val chat = IdKinds.CORRELATION.parse("cor_$suffix").valueOrNull()!!
    private val profile = IdKinds.ACCOUNT.parse("acc_$suffix").valueOrNull()!!
    private val id = IdKinds.OPERATION.parse("op_$suffix").valueOrNull()!!

    @Test fun readsOnlyOneCompleteFinalPollWithKnownFields() {
        assertEquals("Нужен выбор." to question, PollQuestion.extract("Нужен выбор.\r\n\r\n$block\r\n"))
        for (text in listOf(
            "````markdown\n$block\n````",
            "~~~markdown\n$block\n~~~",
            block.prependIndent("    "),
            block.removeSuffix("```"),
            "$block\nДальше идёт ответ",
            "$block\n$block",
            block.replace("\"allowText\":true", "\"allowText\":true,\"command\":\"build\""),
            block.replace("\"Тесты\"", "\"Сборку\""),
            block.replace("\"Тесты\"", "17"),
        )) assertNull(PollQuestion.extract(text), text)
    }

    @Test fun persistsOpenAndAnsweredPollAndProvidesContextEvenWithoutProse() {
        val poll = ChatPoll(id, question, profile, "a".repeat(64), null)
        val conv = Conversation(chat, profile, "Проверка", listOf(ChatEntry(ChatRole.USER, "Помоги"),
            ChatEntry(ChatRole.ASSISTANT, "", "model", poll = poll)))
        fun roundTrip(c: Conversation) = ChatBook.fromJson(ChatBook.toJson(listOf(c))).valueOrNull()?.single()
        val fixture = javaClass.getResource("/api-chats/poll-v5.json")!!.readText()
        val stored = ChatBook.fromJson(JsonParser().parse(fixture).valueOrNull()!!).valueOrNull()?.single()
        assertEquals(conv, stored)
        assertEquals(conv, roundTrip(conv))
        assertEquals(ChatMessage(ChatRole.ASSISTANT, "Что проверить?\n1. Сборку\n2. Тесты"), conv.context().last())

        val (answered, userText) = conv.answerPoll(id, 1, "лишний ввод")!!
        val continued = answered.plus(ChatEntry(ChatRole.USER, userText))
        assertEquals("Тесты", roundTrip(continued)?.entries?.get(1)?.poll?.answer)
        assertEquals("Ответ на вопрос «Что проверить?»:\nТесты", userText)
        assertNull(answered.answerPoll(id, 0, ""))
        assertNull(conv.plus(ChatEntry(ChatRole.USER, "Новая тема")).answerPoll(id, 0, ""))
        assertNull(conv.answerPoll(id, 2, ""))
    }

    @Test fun freeTextRequiresPermissionAndRejectsBlankOrOversizedInput() {
        assertNull(question.copy(allowText = false).answer(null, "свой ответ"))
        assertNull(question.answer(null, "   "))
        assertNull(question.answer(null, "a".repeat(PollQuestion.MAX_ANSWER + 1)))
        assertEquals("свой ответ", question.answer(null, "  свой ответ  "))
    }
}

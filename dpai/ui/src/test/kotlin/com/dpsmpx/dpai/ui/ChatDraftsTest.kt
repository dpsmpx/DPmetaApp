package com.dpsmpx.dpai.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChatDraftsTest {
    @Test fun dictationAppendsToTheCurrentDraftAndPreservesFormatting() {
        assertEquals("проверить сборку", appendDictation("проверить", " сборку "))
        assertEquals("Проверь:\n  Gradle", appendDictation("Проверь:\n  ", "Gradle"))
        assertEquals("hello", appendDictation("", "hello"))
        assertEquals("draft\n", appendDictation("draft\n", " \t"))
    }

    @Test fun differentConnectionsKeepIndependentDraftsAcrossScreenRecreation() {
        val api = "chat:api:sample"
        val cli = "chat:sample"
        val pult = "pult:sample"
        try {
            ChatDrafts.set(api, "API\nчерновик")
            ChatDrafts.set(cli, "CLI")
            ChatDrafts.set(pult, "Пульт")
            assertEquals("API\nчерновик", ChatDrafts.get(api))
            assertEquals("CLI", ChatDrafts.get(cli))
            assertEquals("Пульт", ChatDrafts.get(pult))
            ChatDrafts.set(api, "")
            assertNull(ChatDrafts.get(api))
            assertEquals("CLI", ChatDrafts.get(cli))
        } finally { listOf(api, cli, pult).forEach { ChatDrafts.set(it, null) } }
    }
}

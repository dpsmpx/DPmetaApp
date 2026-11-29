package com.dpsmpx.dpai.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ChatArtifactsTest {
    @Test fun onlyExplicitProjectFileLinksBecomeCards() {
        val markdown = listOf("[APK](artifact:out/app.apk)", "![Снимок](artifact:out/a b.png)",
            "[Повтор](artifact:out/app.apk)", "[Документ](guide.md)", "[Сеть](https://example.org/image.png)",
            "`[Пример](artifact:out/example.png)`", "~~~", "[Пример](artifact:out/example.png)", "~~~").joinToString("\n")
        assertEquals(listOf("out/app.apk", "out/a b.png"), ChatArtifacts.paths(Markdown.render(markdown)))
    }

    @Test fun rejectsUnexpectedDestinationsAndBoundsTheNumberOfCards() {
        for (path in listOf("/tmp/x.png", "../x.png", "out/../x.png", "out/%2e%2e/x.png", "out//x.png",
            ".git/config", ".env", "C:/temp/x.png", "file:///tmp/x.png", "out/x.png#part", "content://files/x")) {
            assertFalse(ChatArtifacts.allowedPath(path), path)
            assertEquals(emptyList(), ChatArtifacts.paths(Markdown.render("[Файл](artifact:$path)")))
        }
        val links = (0..ChatArtifacts.MAX_LINKS).joinToString("\n") { "[Файл](artifact:out/$it.bin)" }
        assertEquals(ChatArtifacts.MAX_LINKS, ChatArtifacts.paths(Markdown.render(links)).size)
    }
}

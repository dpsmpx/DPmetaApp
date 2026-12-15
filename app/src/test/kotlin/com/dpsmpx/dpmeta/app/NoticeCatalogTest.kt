package com.dpsmpx.dpmeta.app

import com.dpsmpx.dpmeta.app.data.NoticeCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NoticeCatalogTest {
    @Test fun onlySafeLocalPathsAreAcceptedAndIdenticalTextsAreGrouped() {
        val file = "a".repeat(64) + ".txt"
        val entries = NoticeCatalog.entries(listOf("MIT.txt", "../other.txt", "x/y.txt", "MIT.txt"),
            "$file\ta.jar!/LICENSE\n$file\tb.jar!/NOTICE\n../bad.txt\tx\nhttps://host/license\tx\n")
        assertEquals(1, entries.count { it.path == "licenses/upstream/MIT.txt" })
        assertEquals("a.jar!/LICENSE\nb.jar!/NOTICE", entries.single { it.path == "about/notices/$file" }.title)
        assertTrue(entries.none { ".." in it.path || "https:" in it.path })
    }

    @Test fun originalBundledLicenseTextsRemainAccessibleWithoutIndex() {
        val entries = NoticeCatalog.entries(emptyList(), null)
        assertTrue(entries.any { it.path == "editor/SORA-LICENSE.txt" })
        assertTrue(entries.any { it.path == "linux/GPL-2.0.txt" })
        assertTrue(entries.any { it.path == "voice/licenses/APACHE-2.0.txt" })
        assertEquals(entries.size, entries.map { it.path }.distinct().size)
    }
}

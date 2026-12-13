package com.dpsmpx.dpai.terminal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TerminalLinksTest {
    @Test
    fun highlightingAndHitsAgreeAcrossWrapsAndResizes() {
        val terminal = TerminalEmulator(16, 5)
        terminal.feed("https://a.org, http://b.org/界. https://c.org!")
        for (width in listOf(16, 48, 9)) {
            terminal.resize(width, 5)
            val hits = mutableSetOf<String>()
            for (line in 0 until terminal.lineCount) {
                val marked = terminal.linkCells(line)
                for (col in marked.indices) {
                    val link = terminal.linkAt(line, col)
                    assertEquals(link != null, marked[col], "width=$width line=$line col=$col")
                    if (link != null) hits += link
                }
            }
            assertEquals(setOf("https://a.org", "http://b.org/界", "https://c.org"), hits)
        }
    }

    @Test
    fun explicitLinkWinsAndNeverExtendsPastItsCells() {
        val terminal = TerminalEmulator(40, 2)
        terminal.feed("\u001b]8;;https://actual.org\u0007https://shown.org\u001b]8;;\u0007. ")
        assertEquals("https://actual.org", terminal.linkAt(0, 4))
        assertNull(terminal.linkAt(0, 17))
        assertNull(terminal.linkAt(0, -1))
        assertNull(terminal.linkAt(0, 40))
    }
}

package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.terminal.TerminalEmulator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TerminalFrameTest {
    @Test
    fun captureIsIndependentUntilNextFrameAndReusesRows() {
        val emu = TerminalEmulator(8, 2)
        emu.feed("https://example.org")
        val frame = TerminalFrame()
        frame.capture(emu, 0, 0x112233, 0x445566)
        assertEquals(1, frame.top)
        assertEquals(2, frame.visible)
        val row = frame.rows[frame.top]
        assertEquals("example.", row.text())
        assertTrue(TerminalEmulator.linkCells(frame.count, { frame.rows[it] }, frame.top).all { it })
        emu.feed("\r\nnext")
        assertEquals("example.", row.text())
        frame.capture(emu, 1, 0x112233, 0x445566)
        assertSame(row, frame.rows[frame.top])
        frame.capture(emu, 0, 0x112233, 0x445566)
        assertEquals("next", frame.rows[frame.top + 1].text())
        assertEquals(emu.cursorX, frame.cursorX)
        assertEquals(0xff112233.toInt(), frame.defFg)
    }
}

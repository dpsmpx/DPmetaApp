package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.terminal.TerminalEmulator
import com.dpsmpx.dpai.terminal.TerminalRow

/**
 * Снимок кадра (терминал:A-10): под замком сессии — копия видимых строк
 * и курсора, а рисование идёт без замка, и поток вывода не ждёт конца
 * кадра. Строки снимка переиспользуются от кадра к кадру. Сверху и снизу —
 * до восьми строк продолжения переноса: адрес, начатый за краем
 * экрана, подчёркнут и на экране.
 */
internal class TerminalFrame {
    var rows: Array<TerminalRow> = emptyArray()
        private set
    var count = 0
        private set
    var top = 0
        private set
    var visible = 0
        private set
    var first = 0
        private set
    var cols = 0
        private set
    var screenRows = 0
        private set
    var lineCount = 0
        private set
    var defFg = 0
        private set
    var defBg = 0
        private set
    var cursorX = 0
        private set
    var cursorY = 0
        private set
    var cursorOn = false
        private set
    var cursorShape = 0
        private set
    var cursorBlink = false
        private set

    private fun row(i: Int): TerminalRow {
        if (i >= rows.size) {
            val old = rows
            rows = Array(maxOf(i + 1, old.size * 2)) { if (it < old.size) old[it] else TerminalRow(0) }
        }
        return rows[i]
    }

    /** Вызывается под замком сессии, пока история и курсор согласованы. */
    fun capture(emu: TerminalEmulator, scrollBack: Int, foreground: Int, background: Int) {
        emu.foregroundRgb = foreground and 0x00ffffff
        emu.backgroundRgb = background and 0x00ffffff
        defFg = 0xff000000.toInt() or (if (emu.reverseVideo) emu.backgroundRgb else emu.foregroundRgb)
        defBg = 0xff000000.toInt() or (if (emu.reverseVideo) emu.foregroundRgb else emu.backgroundRgb)
        first = emu.scrollbackSize - scrollBack
        cols = emu.cols
        screenRows = emu.rows
        lineCount = emu.lineCount
        val end = minOf(first + emu.rows, emu.lineCount)
        var from = first
        while (from > 0 && first - from < LINK_SPAN && emu.line(from - 1).wrapped) from--
        var to = end
        while (to < emu.lineCount && to - end < LINK_SPAN && emu.line(to - 1).wrapped) to++
        top = first - from
        visible = end - first
        count = to - from
        for (i in 0 until count) emu.line(from + i).copyInto(row(i))
        cursorX = emu.cursorX
        cursorY = emu.cursorY
        cursorOn = emu.cursorVisible
        cursorShape = emu.cursorShape
        cursorBlink = emu.cursorBlink
    }

    private companion object {
        const val LINK_SPAN = 8
    }
}

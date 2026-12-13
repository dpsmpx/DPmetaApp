package com.dpsmpx.dpai.terminal

/**
 * Поиск по истории и экрану (терминал:A-4): без регистра, по строкам;
 * [up] — к старым, от строки перед [from], иначе — к новым, от строки
 * после [from]; нет — `null`. Совпадение — столбцами, для подсветки.
 */
internal fun TerminalEmulator.findText(query: String, from: Int, up: Boolean): TerminalEmulator.Match? {
    if (query.isEmpty()) return null
    val range = if (up) (minOf(from, lineCount) - 1) downTo 0 else (maxOf(from, -1) + 1) until lineCount
    for (l in range) {
        val r = line(l)
        val text = StringBuilder()
        val colOf = IntArray(r.cols * 2 + 8)
        var n = 0
        for (c in 0 until r.cols) {
            val piece = r.text(c)
            for (ch in piece) {
                if (n >= colOf.size) break
                colOf[n++] = c
                text.append(ch)
            }
        }
        val at = text.indexOf(query, ignoreCase = true)
        if (at >= 0) {
            val end = at + query.length - 1
            return TerminalEmulator.Match(l, colOf[at]..colOf[end.coerceAtMost(n - 1)])
        }
    }
    return null
}

/**
 * Текст выделения по сквозным номерам строк: от ([fromLine], [fromCol])
 * до ([toLine], [toCol]) включительно; мягкий перенос — без `\n`.
 */
internal fun TerminalEmulator.selectedText(fromLine: Int, fromCol: Int, toLine: Int, toCol: Int): String = buildString {
    for (l in fromLine..toLine.coerceAtMost(lineCount - 1)) {
        val r = line(l)
        val a = if (l == fromLine) fromCol.coerceIn(0, r.cols) else 0
        val b = if (l == toLine) (toCol + 1).coerceIn(a, r.cols) else r.cols
        val piece = StringBuilder()
        for (c in a until b) piece.append(r.text(c))
        append(if (r.wrapped && l != toLine) piece else piece.trimEnd())
        if (l != toLine && !r.wrapped) append('\n')
    }
}

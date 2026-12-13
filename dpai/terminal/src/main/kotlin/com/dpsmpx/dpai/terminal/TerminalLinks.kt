package com.dpsmpx.dpai.terminal

/** Одинаковые границы адресов для подсветки в снимке и касания в живом терминале. */
internal object TerminalLinks {
    private val address = Regex("https?://[^\\s<>\"'`]+")

    private inline fun scan(count: Int, row: (Int) -> TerminalRow, line: Int,
                            visit: (IntArray, Int, String) -> Unit) {
        var first = line
        while (first > 0 && row(first - 1).wrapped) first--
        var last = line
        while (last < count - 1 && row(last).wrapped) last++
        val text = StringBuilder()
        val offsets = IntArray(row(line).cols)
        for (index in first..last) {
            val current = row(index)
            for (col in 0 until current.cols) {
                if (index == line) offsets[col] = text.length
                text.append(current.text(col))
            }
        }
        for (match in address.findAll(text)) {
            val url = match.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '»', '"', '\'')
            visit(offsets, match.range.first, url)
        }
    }

    fun at(count: Int, row: (Int) -> TerminalRow, line: Int, col: Int): String? {
        if (line !in 0 until count) return null
        val current = row(line)
        if (col !in 0 until current.cols) return null
        val cell = if (col > 0 && current.codePoint(col) == TerminalRow.WIDE_TAIL) col - 1 else col
        current.linkAt(cell)?.let { return it }
        scan(count, row, line) { offsets, start, url ->
            if (offsets[cell] in start until start + url.length) return url
        }
        return null
    }

    fun cells(count: Int, row: (Int) -> TerminalRow, line: Int): BooleanArray {
        if (line !in 0 until count) return BooleanArray(0)
        val current = row(line)
        val marked = BooleanArray(current.cols) { current.linkAt(it) != null }
        // Совпадения и смещения упорядочены. Каждый столбец проверяем один раз за строку.
        var next = 0
        scan(count, row, line) { offsets, start, url ->
            while (next < offsets.size && offsets[next] < start) next++
            val end = start + url.length
            while (next < offsets.size && offsets[next] < end) marked[next++] = true
        }
        for (col in 1 until current.cols) {
            if (current.codePoint(col) == TerminalRow.WIDE_TAIL) marked[col] = marked[col - 1]
        }
        return marked
    }
}

package com.dpsmpx.dpai.terminal

private class Cell(val cp: Int, val style: Long, val combining: String?, val link: String? = null)

/** Перестройка истории и основного экрана; итог — экран и новое место курсора (строка экрана, столбец). */
internal fun reflow(
    history: ArrayDeque<TerminalRow>,
    scrollbackMax: Int,
    screenRows: Array<TerminalRow>,
    newCols: Int,
    newRows: Int,
    cursor: Pair<Int, Int>?,
): Pair<Array<TerminalRow>, Pair<Int, Int>?> {
    val all = ArrayList<TerminalRow>(history.size + screenRows.size).apply { addAll(history); addAll(screenRows) }
    // Пустые строки под курсором (и под последней непустой) — не содержимое.
    var last = all.size - 1
    val keepTo = cursor?.first ?: -1
    while (last > keepTo && all[last].used() == 0 && !all[last].wrapped) last--
    val out = ArrayList<TerminalRow>()
    var newCursor: Pair<Int, Int>? = null
    var i = 0
    while (i <= last) {
        // Логическая строка: подряд строки с мягким переносом.
        val cells = ArrayList<Cell>()
        var cursorOffset = -1
        while (true) {
            val r = all[i]
            // Пустой хвост перенесённой строки — отступ перед широким символом, не содержимое.
            val width = r.used()
            if (cursor != null && i == cursor.first) {
                // Номер ячейки курсора в логической строке: правые половины широких — не ячейки.
                var idx = cells.size
                for (c in 0 until minOf(cursor.second, width)) if (r.codePoint(c) != TerminalRow.WIDE_TAIL) idx++
                cursorOffset = idx + (cursor.second - width).coerceAtLeast(0)
            }
            for (c in 0 until width) {
                val cp = r.codePoint(c)
                if (cp == TerminalRow.WIDE_TAIL) continue
                cells += Cell(cp, r.styles[c], r.combiningAt(c), r.linkAt(c))
            }
            if (!r.wrapped || i == last) break
            i++
        }
        i++
        // Раскладка по новой ширине.
        val startRow = out.size
        var row = TerminalRow(newCols)
        var x = 0
        var cursorPlaced = false
        fun placeCursorIfHere(cellIndex: Int) {
            if (!cursorPlaced && cursorOffset >= 0 && cellIndex >= cursorOffset) {
                newCursor = out.size to x
                cursorPlaced = true
            }
        }
        for ((k, cell) in cells.withIndex()) {
            // Широкий знак в один столбец не входит: занимает одну ячейку, без правой половины.
            val wide = cell.cp != TerminalRow.EMPTY && CharWidth.cluster(cell.cp, cell.combining) == 2 && newCols >= 2
            val w = if (wide) 2 else 1
            if (x + w > newCols) {
                row.wrapped = true
                out += row
                row = TerminalRow(newCols)
                x = 0
            }
            placeCursorIfHere(k)
            row.set(x, cell.cp, Style(cell.style))
            cell.combining?.codePoints()?.forEach { row.combine(x, it) }
            row.setLink(x, cell.link)
            if (wide) {
                row.set(x + 1, TerminalRow.WIDE_TAIL, Style(cell.style))
                row.setLink(x + 1, cell.link)
            }
            x += w
        }
        if (!cursorPlaced && cursorOffset >= 0) {
            // Курсор за последним символом: столбец — отступ от начала логической строки.
            val extra = cursorOffset - cells.size
            var cx = x + extra
            // Ровно за последним символом во всю ширину — отложенный перенос: тот же ряд, столбец newCols.
            while (cx > newCols || (cx == newCols && extra > 0)) {
                row.wrapped = true
                out += row
                row = TerminalRow(newCols)
                cx -= newCols
            }
            newCursor = out.size to cx
        }
        out += row
        if (out.size == startRow) out += TerminalRow(newCols)
    }
    // Курсор ниже всего содержимого (пустые строки внизу экрана).
    if (cursor != null && newCursor == null) newCursor = out.size to cursor.second.coerceAtMost(newCols - 1)
    val cursorLine = newCursor?.first ?: (out.size - 1)
    while (out.size <= cursorLine) out += TerminalRow(newCols)
    // Окно экрана: последние строки, но курсор — на экране.
    val end = maxOf(out.size, cursorLine + 1)
    // Строк под курсором больше, чем рядов, — лишние нижние уходят, а не строка курсора в историю.
    val start = (end - newRows).coerceAtLeast(0).let { if (cursor != null) minOf(it, cursorLine) else it }
    history.clear()
    for (k in 0 until start) history.addLast(out[k])
    while (history.size > scrollbackMax) history.removeFirst()
    val screenOut = Array(newRows) { y -> out.getOrNull(start + y) ?: TerminalRow(newCols) }
    return screenOut to newCursor?.let { (it.first - start) to it.second }
}

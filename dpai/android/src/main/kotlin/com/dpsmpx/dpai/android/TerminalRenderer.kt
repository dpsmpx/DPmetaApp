package com.dpsmpx.dpai.android

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.withScale
import com.dpsmpx.dpai.terminal.Attr
import com.dpsmpx.dpai.terminal.BoxDrawing
import com.dpsmpx.dpai.terminal.Style
import com.dpsmpx.dpai.terminal.TermColor
import com.dpsmpx.dpai.terminal.TerminalEmulator
import com.dpsmpx.dpai.terminal.TerminalRow
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Переиспользует кисти и буфер текста. Читает только снимок, без доступа к сессии. */
internal class TerminalRenderer(private val frame: TerminalFrame) {
    var cellW = 1f
        private set
    var cellH = 1f
        private set
    private var ascent = 0f
    private var boldBright = true
    private val frameRow: (Int) -> TerminalRow = { frame.rows[it] }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val fill = Paint()

    /** Рамки и блоки — по сетке, а не шрифтом (терминал:A-18): толщина тонкой линии от ячейки. */
    private var boxLight = 1
    private var boxCanvas: Canvas? = null
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val oval = RectF()
    private val boxSink = object : BoxDrawing.Sink {
        override fun rect(l: Float, t: Float, r: Float, b: Float, alpha: Float) {
            val c = boxCanvas ?: return
            if (alpha >= 1f) {
                c.drawRect(l, t, r, b, fill)
                return
            }
            val keep = fill.alpha
            fill.alpha = (keep * alpha).roundToInt()
            c.drawRect(l, t, r, b, fill)
            fill.alpha = keep
        }

        override fun arc(l: Float, t: Float, r: Float, b: Float, startDeg: Float, stroke: Float) {
            val c = boxCanvas ?: return
            this@TerminalRenderer.stroke.color = fill.color
            this@TerminalRenderer.stroke.strokeWidth = stroke
            oval.set(l, t, r, b)
            c.drawArc(oval, startDeg, 90f, false, this@TerminalRenderer.stroke)
        }

        override fun line(x0: Float, y0: Float, x1: Float, y1: Float, stroke: Float) {
            val c = boxCanvas ?: return
            this@TerminalRenderer.stroke.color = fill.color
            this@TerminalRenderer.stroke.strokeWidth = stroke
            c.drawLine(x0, y0, x1, y1, this@TerminalRenderer.stroke)
        }
    }

    /** Нарисовать знак рамки или блока цветом [color]; `false` — знак рисует шрифт. */
    private fun box(canvas: Canvas, row: TerminalRow, x: Int, left: Float, top: Float, w: Float, color: Int): Boolean {
        val cp = row.codePoint(x)
        if (!BoxDrawing.covers(cp) || row.combiningAt(x) != null) return false
        fill.color = color
        boxCanvas = canvas
        BoxDrawing.draw(cp, left, top, w, cellH, boxLight, boxSink)
        boxCanvas = null
        return true
    }

    fun metrics(fontPx: Float) {
        paint.textSize = fontPx
        cellW = paint.measureText("M").coerceAtLeast(1f)
        val fm = paint.fontMetrics
        cellH = ceil(fm.descent - fm.ascent).coerceAtLeast(1f)
        ascent = -fm.ascent
        boxLight = BoxDrawing.lightWidth(cellW)
    }

    fun drawRows(canvas: Canvas, sel: IntArray?, bright: Boolean) {
        boldBright = bright
        val f = frame
        for (y in 0 until f.visible) {
            // Адреса и ссылки OSC 8 — подчёркнуты (терминал:A-19): видно, что касание их откроет.
            val links = TerminalEmulator.linkCells(f.count, frameRow, f.top + y)
            drawRow(canvas, f.rows[f.top + y], y, f.first + y, links, sel)
        }
    }

    private fun inSelection(s: IntArray, line: Int, col: Int): Boolean {
        if (line < s[0] || line > s[2]) return false
        if (line == s[0] && col < s[1]) return false
        if (line == s[2] && col > s[3]) return false
        return true
    }

    private fun color(c: Int, fg: Boolean, bold: Boolean, defFg: Int, defBg: Int): Int = when {
        c == TermColor.DEFAULT -> if (fg) defFg else defBg
        TermColor.isRgb(c) -> 0xff000000.toInt() or TermColor.rgbValue(c)
        else -> {
            var i = TermColor.index(c)
            // Жирный — ярче для восьми основных цветов, как в xterm; выключается настройкой (терминал:A-18).
            if (fg && bold && i < 8 && boldBright) i += 8
            0xff000000.toInt() or TermColor.PALETTE[i]
        }
    }

    /** Стиль ячейки на экране: адрес или ссылка OSC 8 — с подчёркиванием (терминал:A-19). */
    private fun shown(row: TerminalRow, x: Int, links: BooleanArray): Style {
        val st = row.style(x)
        return if (x < links.size && links[x] && !st.has(Attr.UNDERLINE)) st.with(Attr.UNDERLINE, true) else st
    }

    /** Цвета ячейки — в [cellFg] и [cellBg], без объектов на каждую ячейку кадра. */
    private var cellFg = 0
    private var cellBg = 0

    private fun colors(style: Style, selected: Boolean) {
        val f = frame
        var fg = color(style.fg, true, style.has(Attr.BOLD), f.defFg, f.defBg)
        var bg = color(style.bg, false, false, f.defFg, f.defBg)
        if (style.has(Attr.INVERSE) != selected) {
            val k = fg
            fg = bg
            bg = k
        }
        if (style.has(Attr.DIM)) fg = (fg and 0x00ffffff) or 0x99000000.toInt()
        cellFg = fg
        cellBg = bg
    }

    private fun wideAt(row: TerminalRow, x: Int): Boolean = x + 1 < row.cols && row.codePoint(x + 1) == TerminalRow.WIDE_TAIL

    /** Буфер куска ASCII одного стиля: одна строка — один `drawText` (терминал:A-10). */
    private val run = CharArray(TerminalEmulator.MAX_COLS)

    /**
     * Строка экрана (терминал:A-10): сначала фон — подряд идущие ячейки
     * одного цвета одним прямоугольником, потом текст — подряд идущий ASCII
     * одного стиля одним `drawText` и без замера ширины (у моноширинного
     * шрифта она равна ячейке); прочие знаки — по ячейке.
     */
    private fun drawRow(canvas: Canvas, row: TerminalRow, y: Int, line: Int, links: BooleanArray, sel: IntArray?) {
        val n = minOf(frame.cols, row.cols)
        val top = y * cellH
        var start = 0
        var end = 0
        var bgRun = frame.defBg
        for (x in 0 until n) {
            if (row.codePoint(x) == TerminalRow.WIDE_TAIL) continue
            colors(shown(row, x, links), sel != null && inSelection(sel, line, x))
            val span = if (wideAt(row, x)) 2 else 1
            if (cellBg == bgRun && x == end) {
                end = x + span
                continue
            }
            if (bgRun != frame.defBg && end > start) {
                fill.color = bgRun
                canvas.drawRect(start * cellW, top, end * cellW, top + cellH, fill)
            }
            bgRun = cellBg
            start = x
            end = x + span
        }
        if (bgRun != frame.defBg && end > start) {
            fill.color = bgRun
            canvas.drawRect(start * cellW, top, end * cellW, top + cellH, fill)
        }
        var x = 0
        while (x < n) {
            val cp = row.codePoint(x)
            if (cp == TerminalRow.WIDE_TAIL || cp == TerminalRow.EMPTY) {
                x++
                continue
            }
            val style = shown(row, x, links)
            val selected = sel != null && inSelection(sel, line, x)
            colors(style, selected)
            if (style.has(Attr.INVISIBLE)) {
                x++
                continue
            }
            val left = x * cellW
            if (cp in ASCII && row.combiningAt(x) == null) {
                var k = 0
                var next = x
                while (next < n) {
                    val c = row.codePoint(next)
                    if (c !in ASCII || row.combiningAt(next) != null) break
                    if (next > x && (shown(row, next, links) != style || (sel != null && inSelection(sel, line, next)) != selected)) break
                    run[k++] = c.toChar()
                    next++
                }
                text(style)
                canvas.drawText(run, 0, k, left, top + ascent, paint)
                decorate(canvas, style, left, next * cellW, top)
                x = next
                continue
            }
            val right = left + cellW * (if (wideAt(row, x)) 2 else 1)
            if (!box(canvas, row, x, left, top, right - left, cellFg)) {
                text(style)
                val s = row.text(x)
                val base = top + ascent
                // Знак шрифта бывает шире своих ячеек (широкие, эмодзи): сжать, чтобы не налезал на соседа.
                val need = right - left
                val w = paint.measureText(s)
                if (w > need * 1.05f) {
                    canvas.withScale(need / w, 1f, left, base) {
                        drawText(s, left, base, paint)
                    }
                } else {
                    canvas.drawText(s, left, base, paint)
                }
            }
            decorate(canvas, style, left, right, top)
            x++
        }
    }

    private fun text(style: Style) {
        paint.color = cellFg
        paint.isFakeBoldText = style.has(Attr.BOLD)
        paint.textSkewX = if (style.has(Attr.ITALIC)) -0.25f else 0f
    }

    /** Подчёркивание, зачёркивание и надчёркивание куска `left..right` цветом текста. */
    private fun decorate(canvas: Canvas, style: Style, left: Float, right: Float, top: Float) {
        if (style.has(Attr.UNDERLINE) || style.has(Attr.DOUBLE_UNDERLINE)) {
            fill.color = cellFg
            canvas.drawRect(left, top + cellH - 2f, right, top + cellH - 1f, fill)
            if (style.has(Attr.DOUBLE_UNDERLINE)) canvas.drawRect(left, top + cellH - 4f, right, top + cellH - 3f, fill)
        }
        if (style.has(Attr.STRIKE)) {
            fill.color = cellFg
            canvas.drawRect(left, top + cellH / 2, right, top + cellH / 2 + 1f, fill)
        }
        if (style.has(Attr.OVERLINE)) {
            fill.color = cellFg
            canvas.drawRect(left, top, right, top + 1f, fill)
        }
    }

    fun drawCursor(canvas: Canvas, focused: Boolean) {
        val f = frame
        val x = f.cursorX
        val y = f.cursorY
        val left = x * cellW
        val top = y * cellH
        val row = f.rows[f.top + y]
        val right = left + cellW * (if (wideAt(row, x)) 2 else 1)
        fill.color = f.defFg
        if (!focused) {
            fill.style = Paint.Style.STROKE
            canvas.drawRect(left + 0.5f, top + 0.5f, right - 0.5f, top + cellH - 0.5f, fill)
            fill.style = Paint.Style.FILL
            return
        }
        when (f.cursorShape) {
            3, 4 -> canvas.drawRect(left, top + cellH - 3f, right, top + cellH, fill)
            5, 6 -> canvas.drawRect(left, top, left + 3f, top + cellH, fill)
            else -> {
                canvas.drawRect(left, top, right, top + cellH, fill)
                val cp = if (x < row.cols) row.codePoint(x) else TerminalRow.EMPTY
                if (cp != TerminalRow.EMPTY && cp != TerminalRow.WIDE_TAIL && !box(canvas, row, x, left, top, right - left, f.defBg)) {
                    paint.color = f.defBg
                    paint.isFakeBoldText = false
                    paint.textSkewX = 0f
                    canvas.drawText(row.text(x), left, top + ascent, paint)
                }
            }
        }
    }

    private companion object {
        /** Печатный ASCII: его ширина — ячейка, кусок рисуется одним вызовом. */
        private val ASCII = 0x20..0x7E
    }
}

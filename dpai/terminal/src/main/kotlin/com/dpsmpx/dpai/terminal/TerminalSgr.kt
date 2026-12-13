package com.dpsmpx.dpai.terminal

/** Группы SGR одной команды CSI. Текущее оформление передаётся явно. */
internal fun applySgr(initial: Style, params: List<IntArray>): Style {
    var style = initial
    if (params.isEmpty()) {
        return Style.DEFAULT
    }
    var i = 0
    while (i < params.size) {
        val group = params[i]
        when (val code = group[0].coerceAtLeast(0)) {
            0 -> style = Style.DEFAULT
            1 -> style = style.with(Attr.BOLD, true)
            2 -> style = style.with(Attr.DIM, true)
            3 -> style = style.with(Attr.ITALIC, true)
            4 -> {
                val kind = group.getOrNull(1) ?: 1
                style = style.with(Attr.UNDERLINE, kind != 0 && kind != 2).with(Attr.DOUBLE_UNDERLINE, kind == 2)
            }
            5, 6 -> style = style.with(Attr.BLINK, true)
            7 -> style = style.with(Attr.INVERSE, true)
            8 -> style = style.with(Attr.INVISIBLE, true)
            9 -> style = style.with(Attr.STRIKE, true)
            21 -> style = style.with(Attr.DOUBLE_UNDERLINE, true)
            22 -> style = style.with(Attr.BOLD, false).with(Attr.DIM, false)
            23 -> style = style.with(Attr.ITALIC, false)
            24 -> style = style.with(Attr.UNDERLINE, false).with(Attr.DOUBLE_UNDERLINE, false)
            25 -> style = style.with(Attr.BLINK, false)
            27 -> style = style.with(Attr.INVERSE, false)
            28 -> style = style.with(Attr.INVISIBLE, false)
            29 -> style = style.with(Attr.STRIKE, false)
            in 30..37 -> style = style.withFg(TermColor.indexed(code - 30))
            38, 48, 58 -> {
                val (color, used) = extendedColor(params, i)
                if (color != null) {
                    if (code == 38) style = style.withFg(color) else if (code == 48) style = style.withBg(color)
                }
                i += used
            }
            39 -> style = style.withFg(TermColor.DEFAULT)
            in 40..47 -> style = style.withBg(TermColor.indexed(code - 40))
            49 -> style = style.withBg(TermColor.DEFAULT)
            53 -> style = style.with(Attr.OVERLINE, true)
            55 -> style = style.with(Attr.OVERLINE, false)
            in 90..97 -> style = style.withFg(TermColor.indexed(code - 90 + 8))
            in 100..107 -> style = style.withBg(TermColor.indexed(code - 100 + 8))
            else -> Unit
        }
        i++
    }
    return style
}

/**
 * Цвет 38/48 в двух записях: через `:` в одной группе (`38:5:n`,
 * `38:2::r:g:b`, `38:2:r:g:b`) и через `;` (`38;5;n`, `38;2;r;g;b`).
 * Итог — цвет и сколько групп `;` занято сверх первой.
 */
private fun extendedColor(params: List<IntArray>, i: Int): Pair<Int?, Int> {
    val g = params[i]
    if (g.size > 1) {
        return when (g[1]) {
            5 -> (g.getOrNull(2)?.takeIf { it in 0..255 }?.let(TermColor::indexed)) to 0
            2 -> {
                val rgb = if (g.size >= 6) g.copyOfRange(3, 6) else g.copyOfRange(2, minOf(5, g.size))
                (if (rgb.size == 3 && rgb.all { it in 0..255 }) TermColor.rgb(rgb[0], rgb[1], rgb[2]) else null) to 0
            }
            else -> null to 0
        }
    }
    fun at(k: Int) = params.getOrNull(i + k)?.firstOrNull() ?: -1
    return when (at(1)) {
        5 -> (at(2).takeIf { it in 0..255 }?.let(TermColor::indexed)) to 2
        2 -> {
            val r = at(2)
            val gg = at(3)
            val b = at(4)
            (if (r in 0..255 && gg in 0..255 && b in 0..255) TermColor.rgb(r, gg, b) else null) to 4
        }
        else -> null to 0
    }
}

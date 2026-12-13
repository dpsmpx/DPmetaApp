package com.dpsmpx.dpai.terminal

/**
 * Что эмулятор отдаёт наружу (D-71): ответы терминала программе (`DA`,
 * `DSR`, отчёты о цветах — в сессию, тем же путём, что ввод), заголовок,
 * звонок, запись в буфер обмена (OSC 52 — экран спрашивает человека).
 */
interface TerminalHost {
    fun write(bytes: ByteArray) {}
    fun title(title: String) {}
    fun bell() {}
    fun clipboard(text: String) {}

    companion object {
        val NONE: TerminalHost = object : TerminalHost {}
    }
}

/** Отслеживание мыши программой (DECSET 1000, 1002, 1003). */
enum class MouseMode { NONE, PRESS, DRAG, ANY }

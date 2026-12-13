package com.dpsmpx.dpai.android

import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.dpsmpx.dpai.terminal.Key

internal fun TerminalView.terminalInputConnection(outAttrs: EditorInfo): InputConnection {
    // Без подсказок и автоисправлений: клавиатура шлёт символы, а не слова.
    outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    // Без обучения клавиатуры: тип «видимый пароль» его не запрещает, а здесь набирают коды и пароли (терминал:A-11).
    outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE or
        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    return object : BaseInputConnection(this, true) {
        private fun flush() {
            val e = editable ?: return
            if (e.isEmpty()) return
            val s = e.toString()
            e.clear()
            input(s)
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            super.commitText(text, newCursorPosition)
            flush()
            return true
        }

        override fun finishComposingText(): Boolean {
            super.finishComposingText()
            flush()
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val e = editable
            if (e != null && e.isNotEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
            repeat(beforeLength.coerceAtLeast(1)) { key(Key.BACKSPACE) }
            return true
        }
    }
}

/** Специальные клавиши внешней клавиатуры после обработки сочетаний окна. */
internal fun terminalKey(keyCode: Int): Key? = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_UP -> Key.UP
    KeyEvent.KEYCODE_DPAD_DOWN -> Key.DOWN
    KeyEvent.KEYCODE_DPAD_LEFT -> Key.LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> Key.RIGHT
    KeyEvent.KEYCODE_MOVE_HOME -> Key.HOME
    KeyEvent.KEYCODE_MOVE_END -> Key.END
    KeyEvent.KEYCODE_PAGE_UP -> Key.PAGE_UP
    KeyEvent.KEYCODE_PAGE_DOWN -> Key.PAGE_DOWN
    KeyEvent.KEYCODE_INSERT -> Key.INSERT
    KeyEvent.KEYCODE_FORWARD_DEL -> Key.DELETE
    KeyEvent.KEYCODE_DEL -> Key.BACKSPACE
    KeyEvent.KEYCODE_TAB -> Key.TAB
    KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Key.ENTER
    KeyEvent.KEYCODE_ESCAPE -> Key.ESCAPE
    in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> Key.valueOf("F${keyCode - KeyEvent.KEYCODE_F1 + 1}")
    else -> null
}

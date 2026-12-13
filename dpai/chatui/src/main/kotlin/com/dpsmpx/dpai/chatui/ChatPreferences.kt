package com.dpsmpx.dpai.chatui

import android.annotation.SuppressLint
import android.content.SharedPreferences

/** Объединяем настройки в одну асинхронную запись после успешного заполнения. */
@SuppressLint("UseKtx") // Общая реализация без прямой зависимости chatui от Core KTX.
internal inline fun SharedPreferences.updateChatPreferences(change: SharedPreferences.Editor.() -> Unit) {
    val editor = edit()
    editor.change()
    editor.apply()
}

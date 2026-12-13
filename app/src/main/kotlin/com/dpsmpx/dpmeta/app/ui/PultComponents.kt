package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.dpsmpx.dpmeta.app.screens.Screens

/**
 * Ключи списка без своих id (UX-20): содержимое и номер повтора — сдвиг
 * или обрезка начала не перерисовывает весь список.
 */
internal fun <T> contentKeys(list: List<T>, of: (T) -> Any): List<String> {
    val seen = HashMap<Any, Int>()
    return list.map { item ->
        val k = of(item)
        val n = (seen[k] ?: 0) + 1
        seen[k] = n
        "$k#$n"
    }
}

/** Выбор из списка (UX-14, UX-16): «Подпись: выбранное ▾», меню — по касанию; выбранное видно без меню. */
@Composable
internal fun <T> Choice(label: String, current: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        androidx.compose.material3.OutlinedButton(onClick = { open = true }) { Text("$label: $current ▾", maxLines = 1) }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((value, title) in options) androidx.compose.material3.DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onPick(value) })
        }
    }
}

/** Отказ: причина словом, код и сообщение — по «Подробнее» (ТЗ, §6.9; UX-13). */
@Composable
internal fun FailureText(what: String, f: Screens.Failure) = Column {
    DiagnosticBlock("$what: ${f.text}", color = MaterialTheme.colorScheme.error)
    Details(f.details)
}

/** Строка итога синхронизации и действий; у отказа — «Подробнее». */
@Composable
internal fun StatusText(view: PultView) = Column {
    DiagnosticBlock(view.status)
    if (view.statusDetails.isNotEmpty()) Details(view.statusDetails)
}

@Composable
private fun Details(details: String) {
    var shown by rememberSaveable(details) { mutableStateOf(false) }
    TextButton(onClick = { shown = !shown }) { Text(if (shown) "Скрыть" else "Подробнее") }
    if (shown) DiagnosticBlock(details)
}

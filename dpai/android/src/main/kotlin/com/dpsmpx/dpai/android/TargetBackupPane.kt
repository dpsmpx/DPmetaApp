package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Ключ приложения для `~/.ssh/authorized_keys` на target (D-35). */
@Composable
internal fun AppKeyCard(controller: Controller) {
    val scope = rememberCoroutineScope()
    var publicKey by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Ключ приложения", style = MaterialTheme.typography.titleMedium)
            Text("Добавьте строку в ~/.ssh/authorized_keys на target.", style = MaterialTheme.typography.bodySmall)
            val key = publicKey
            if (key == null) {
                // Испорченный файл ключа — сообщение, а не падение окна (проверка PR #190).
                TextButton(onClick = { scope.launch { publicKey = withContext(Dispatchers.IO) { runCatching { controller.publicKeyLine() }.getOrElse { "Ключ не читается: ${it.message}. «Резервная копия» → «Новый переносимый ключ SSH…»." } } } }) {
                    Text("Показать открытый ключ")
                }
            } else {
                SelectionContainer { Text(key, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

/**
 * Копия настроек (D-51): в «Загрузки/dpai-backup» — сама после изменения и
 * раз в час, и по кнопке; загрузка — системным выбором файла. Ключ SSH
 * приложения в копию не входит: после восстановления на новом ключе его
 * строку надо снова добавить в authorized_keys targets.
 */
@Composable
internal fun BackupCard(controller: Controller, framed: Boolean = true, onRestored: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var last by remember { mutableStateOf(SettingsBackups.last(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    val undo = LocalUndo.current
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val r = withContext(Dispatchers.IO) { SettingsBackups.restore(context, uri, controller) }
                message = when (r) {
                    is com.dpsmpx.dpai.core.result.Outcome.Success ->
                        "Восстановлено: targets — ${r.value.targets.size}, проект — ${if (r.value.project != null) "есть" else "нет"}. " +
                            "Ключ приложения мог смениться: «Показать открытый ключ» и добавьте строку в authorized_keys каждого target."
                    is com.dpsmpx.dpai.core.result.Outcome.Failure -> "Не восстановлено: ${r.errors.firstOrNull()?.message}"
                }
                last = SettingsBackups.last(context)
                onRestored()
            }
        }
    }
    Framed(framed) {
        Column(Modifier.padding(12.dp)) {
            Text("Копия настроек", style = MaterialTheme.typography.titleMedium)
            Text(
                "Загрузки/dpai-backup — сама после изменений и раз в час. " +
                    (last?.let { "Последняя: ${it.first}" } ?: "Копий ещё нет."),
                style = MaterialTheme.typography.bodySmall,
            )
            message?.let { DiagnosticText(it, style = MaterialTheme.typography.bodySmall) }
            Row {
                TextButton(onClick = {
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { SettingsBackups.save(context, controller.snapshot(), controller) }
                        // Сохранено — снэкбаром (AI:A-19); отказ — строкой на месте.
                        val text = when (r) {
                            is com.dpsmpx.dpai.core.result.Outcome.Success -> "Сохранено: Загрузки/dpai-backup/${r.value}"
                            is com.dpsmpx.dpai.core.result.Outcome.Failure -> "Не сохранено: ${r.errors.firstOrNull()?.message}"
                        }
                        if (r is com.dpsmpx.dpai.core.result.Outcome.Success) undo.tell(text) { message = it } else message = text
                        last = SettingsBackups.last(context)
                    }
                }) { Text("Сохранить сейчас") }
                TextButton(onClick = { pick.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) }) { Text("Загрузить…") }
            }
        }
    }
}

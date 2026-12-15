package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.jsch.ProbedHostKey
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.TargetEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Новый target: форма → ключ хоста → человек сверяет отпечаток с тем, что
 * показывает target (`ssh-keygen -l -f <ключ хоста>.pub`) → сохранение.
 */
@Composable
internal fun AddTargetDialog(controller: Controller, onDone: (TargetEntry?) -> Unit) {
    val scope = rememberCoroutineScope()
    var label by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("22") }
    var user by remember { mutableStateOf("") }
    var agent by remember { mutableStateOf("") }
    var configDir by remember { mutableStateOf("") }
    var windows by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Pair<TargetEntry, ProbedHostKey>?>(null) }
    var busy by remember { mutableStateOf(false) }

    val probed = pending
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(if (probed == null) "Новый target" else "Ключ хоста") },
        text = {
            if (probed == null) {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Заготовки (AI:A-22): хост, порт, команда агента и каталог слота — одним касанием; дальше — правка.
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        androidx.compose.material3.AssistChip(onClick = {
                            if (label.isBlank()) label = "ПК с Windows"
                            port = "22"
                            configDir = ""
                            windows = true
                        }, label = { Text("ПК с Windows") })
                        androidx.compose.material3.AssistChip(onClick = {
                            if (label.isBlank()) label = "ПК с Linux"
                            port = "22"
                            configDir = ""
                            windows = false
                        }, label = { Text("ПК с Linux") })
                        androidx.compose.material3.AssistChip(onClick = {
                            label = "Termux на телефоне"
                            host = com.dpsmpx.dpai.ui.TermuxSetup.HOST
                            port = com.dpsmpx.dpai.ui.TermuxSetup.PORT
                            agent = com.dpsmpx.dpai.ui.TermuxSetup.AGENT
                            configDir = com.dpsmpx.dpai.ui.TermuxSetup.CLAUDE_DIR
                            windows = false
                        }, label = { Text("Termux · телефон") })
                    }
                    val mono = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace)
                    OutlinedTextField(label, { label = it }, label = { Text("Имя") }, singleLine = true)
                    OutlinedTextField(host, { host = it }, label = { Text("Хост") }, singleLine = true, textStyle = mono)
                    // Порт — цифровой клавиатурой (AI:A-22).
                    OutlinedTextField(
                        port, { v -> port = v.filter { it.isDigit() }.take(5) }, label = { Text("Порт") }, singleLine = true, textStyle = mono,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    )
                    OutlinedTextField(user, { user = it }, label = { Text("Пользователь") }, singleLine = true, textStyle = mono)
                    if (host == com.dpsmpx.dpai.ui.TermuxSetup.HOST && port == com.dpsmpx.dpai.ui.TermuxSetup.PORT)
                        Text("Впишите имя из id -un в Termux. Каталог Claude предзаполнен для проекта; вход в Claude не нужен для ручного BUILD. SSH-сервер и ключ: «Инструкция» → «Termux: сборка APK». Ключ хоста сверяется вручную.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(agent, { agent = it }, label = { Text("Команда агента dpai") }, singleLine = true, textStyle = mono)
                    OutlinedTextField(configDir, { configDir = it }, label = { Text("Каталог Claude слота (для сессий)") }, singleLine = true, textStyle = mono)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(windows, { windows = it })
                        Text("Windows")
                    }
                    error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
                }
            } else {
                Column {
                    Text("Сверьте отпечаток с тем, что показывает сам target:")
                    Text("ssh-keygen -l -f <каталог ssh>/ssh_host_*_key.pub", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text(probed.second.type, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                    SelectionContainer { Text(probed.second.fingerprint, fontFamily = FontFamily.Monospace) }
                    error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            if (probed == null) {
                TextButton(enabled = !busy, onClick = {
                    when (val f = controller.form(label, host, port, user, windows, agent, configDir)) {
                        is Outcome.Failure -> error = f.diagnostics.first().message
                        is Outcome.Success -> {
                            busy = true
                            scope.launch {
                                when (val p = withContext(Dispatchers.IO) { controller.probe(f.value) }) {
                                    is Outcome.Failure -> error = p.diagnostics.first().message
                                    is Outcome.Success -> {
                                        error = null
                                        pending = f.value to p.value
                                    }
                                }
                                busy = false
                            }
                        }
                    }
                }) { Text(if (busy) "Связь…" else "Получить ключ хоста") }
            } else {
                TextButton(onClick = {
                    scope.launch {
                        when (val a = withContext(Dispatchers.IO) { controller.add(probed.first, probed.second) }) {
                            is Outcome.Failure -> error = a.diagnostics.first().message
                            // Сохранён — сразу «Проверить» на его карточке (AI:A-22).
                            is Outcome.Success -> onDone(probed.first)
                        }
                    }
                }) { Text("Совпадает — сохранить") }
            }
        },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Отмена") } },
    )
}

/**
 * Проект на target: репозиторий, каталог деревьев задач, ветка интеграции,
 * команда проверки и где идёт ход Claude — на этом target или на другом
 * с каталогом Claude (D-50: дерево — по SSH ключом того target).
 */
@Composable
internal fun ProjectDialog(controller: Controller, target: TargetEntry, withClaude: List<TargetEntry>, onDone: (ProjectEntry?) -> Unit) {
    val scope = rememberCoroutineScope()
    var root by remember { mutableStateOf("") }
    var trees by remember { mutableStateOf("") }
    var branch by remember { mutableStateOf("main") }
    var check by remember { mutableStateOf("") }
    var claudeOn by remember { mutableStateOf(withClaude.firstOrNull { it.id == target.id } ?: withClaude.firstOrNull { it.inApp } ?: withClaude.firstOrNull()) }
    var key by remember { mutableStateOf(com.dpsmpx.dpai.ui.ProjectForm.DEFAULT_IDENTITY) }
    var known by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Проект на ${target.label}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(root, { root = it }, label = { Text("Каталог репозитория") }, singleLine = true)
                OutlinedTextField(trees, { trees = it }, label = { Text("Каталог деревьев задач") }, singleLine = true)
                OutlinedTextField(branch, { branch = it }, label = { Text("Ветка интеграции") }, singleLine = true)
                OutlinedTextField(check, { check = it }, label = { Text("Команда проверки (необязательно)") }, singleLine = true)
                Text("Где работает Claude", style = MaterialTheme.typography.labelLarge)
                if (withClaude.isEmpty()) Text("Нет target с каталогом Claude", style = MaterialTheme.typography.bodySmall)
                withClaude.forEach { c ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = claudeOn?.id == c.id, onClick = { claudeOn = c })
                        Text(if (c.id == target.id) "${c.label} (здесь же)" else "${c.label} — дерево по SSH", style = MaterialTheme.typography.bodySmall)
                    }
                }
                val on = claudeOn
                if (on != null && on.id != target.id) {
                    OutlinedTextField(key, { key = it }, label = { Text("Ключ SSH на ${on.label}") }, singleLine = true)
                    OutlinedTextField(known, { known = it }, label = { Text("known_hosts на нём (необязательно)") }, singleLine = true)
                }
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (val f = controller.projectForm(target, root, trees, branch, check, claudeOn, key, known)) {
                    is Outcome.Failure -> error = f.diagnostics.first().message
                    is Outcome.Success -> scope.launch {
                        when (val w = withContext(Dispatchers.IO) { controller.setProject(f.value) }) {
                            is Outcome.Failure -> error = w.diagnostics.first().message
                            is Outcome.Success -> onDone(f.value)
                        }
                    }
                }
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Отмена") } },
    )
}

/**
 * Удаление target — с подтверждением (ревью 8 октября 2026, A-32). Пока на
 * нём идут сессии, удалить нельзя: ход Claude на target удаление не
 * останавливает, а сессии и задачи без target зависли бы навсегда.
 * Сначала — выключить приём задач и дождаться конца сессий.
 */
@Composable
internal fun RemoveDialog(t: TargetEntry, model: DemoModel, onCancel: () -> Unit, onRemove: () -> Unit) {
    val active by produceState<Int?>(null, t.id) { value = withContext(Dispatchers.IO) { model.activeSessionsOn(t.id) } ?: 0 }
    val busy = (active ?: 0) > 0
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Удалить target «${t.label}»?") },
        text = {
            Text(
                when {
                    active == null -> "Проверка сессий на target…"
                    busy -> "На target идут сессии: $active. Удаление их не остановит — ход Claude продолжится без контроля, " +
                        "а задачи зависнут. Сначала выключите «Принимает новые задачи» и дождитесь конца сессий."
                    else -> "Target уйдёт из списка; ключ хоста останется в known_hosts. Задачи на нём больше не запустятся."
                },
            )
        },
        confirmButton = { TextButton(onClick = onRemove, enabled = active != null && !busy) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Отмена") } },
    )
}

/** Новое имя слота (target): от 1 до 60 знаков; `null` — отмена. */
@Composable
internal fun RenameDialog(t: TargetEntry, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(t.label) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Имя target") },
        text = { OutlinedTextField(name, { name = it.take(60) }, label = { Text("Имя") }, singleLine = true) },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onDone(name) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Отмена") } },
    )
}

package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.LocalStudioLook
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.LinkTaps
import com.dpsmpx.dpmeta.app.screens.EditActions
import com.dpsmpx.dpmeta.app.screens.IdeOpen
import com.dpsmpx.dpmeta.app.screens.IssueActions
import com.dpsmpx.dpmeta.app.screens.LineDiff
import com.dpsmpx.dpmeta.app.screens.PullActions
import com.dpsmpx.dpmeta.github.GitHub

/**
 * Новый issue в репозитории проекта (F-26): заголовок и текст → окно «Что уйдёт» →
 * «Отправить» (уровень 1, D-07). Итог — строкой в окне и в журнале действий.
 */
@Composable
internal fun IssueDialog(project: String, loader: Loader, onClose: () -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var command by remember { mutableStateOf<com.dpsmpx.dpmeta.actions.ActionCommand?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val c = command
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (c == null) "Новый issue — $project" else "Что уйдёт") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (c == null) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Заголовок") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Текст") }, minLines = 3, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                    IssueActions.invalid(title)?.takeIf { title.isNotEmpty() }?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                } else {
                    for (line in IssueActions.preview(c)) Text(line)
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                result?.let { (ok, line) -> Text(line, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                result?.first == true -> TextButton(onClick = onClose) { Text("Готово") }
                c == null -> TextButton(
                    enabled = IssueActions.invalid(title) == null && !busy,
                    onClick = {
                        busy = true
                        result = null
                        loader.repo(project) { r ->
                            busy = false
                            when (r) {
                                is Outcome.Success -> command = IssueActions.command(r.value, title, body)
                                is Outcome.Failure -> result = false to "Не выйдет: ${r.errors.first().message}"
                            }
                        }
                    },
                ) { Text("Дальше") }
                else -> TextButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        loader.act(PullActions.Request(c, PullActions.Way.SHOWN)) { r ->
                            busy = false
                            result = when (r) {
                                is Outcome.Success -> true to ("Готово: ${r.value.detail}" + (r.value.link?.let { " — $it" } ?: ""))
                                is Outcome.Failure -> false to "Не выполнено: ${r.errors.first().message}"
                            }
                        }
                    },
                ) { Text("Отправить") }
            }
        },
        dismissButton = { if (result?.first != true) TextButton(onClick = onClose, enabled = !busy) { Text("Отмена") } },
    )
}

/**
 * Согласие открыть документ в IDE (D-177): клон есть — «Сделать рабочим проектом IDE?» (один
 * раз: «Нет» запоминается, документ — для чтения в пульте); клона нет — клон и рабочий проект
 * одним согласием. [onDone] — итог строкой для экрана или `null`.
 */
@Composable
internal fun IdeAskDialog(project: String, path: String, access: IdeOpen.Access, loader: Loader, onRead: (() -> Unit)?, onDone: (String?) -> Unit) {
    val text = IdeOpen.askText(access) ?: run {
        // Доступ сменился, пока окно открывалось (проект уже рабочий): закрыть без вопроса.
        LaunchedEffect(Unit) { onDone(null) }
        return
    }
    var busy by remember { mutableStateOf(false) }
    val clone = access is IdeOpen.Access.NoClone
    AlertDialog(
        onDismissRequest = { if (!busy) onDone(null) },
        title = { Text(if (clone) "Клонировать и открыть в IDE?" else "Сделать рабочим проектом IDE?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(text)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                val done: (Outcome<Unit>) -> Unit = { r ->
                    busy = false
                    onDone(
                        when (r) {
                            is Outcome.Success -> if (clone) "Клонирую — файл откроется в IDE после «Обновить»." else null
                            is Outcome.Failure -> "Не вышло: ${r.errors.first().message}"
                        },
                    )
                }
                if (clone) loader.cloneAndOpen(project, path, done) else loader.openInIde(project, path, adopt = true, done)
            }) { Text(if (clone) "Клонировать" else "Да") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = {
                // «Нет» на рабочий проект — запомнить и читать в пульте; отмена клона — ничего.
                if (!clone) {
                    loader.declineIde(project)
                    onRead?.invoke()
                }
                onDone(null)
            }) { Text(if (clone) "Отмена" else "Нет") }
        },
    )
}

/**
 * Документы и чек-листы проекта (D-176): пути в репозитории — по одному на строке. Документы —
 * чипами в карточке, чек-листы — прогрессом по чекбоксам со следующей синхронизации.
 */
@Composable
internal fun PathsDialog(project: String, user: com.dpsmpx.dpmeta.model.UserProject, loader: Loader, onClose: () -> Unit, onSaved: () -> Unit) {
    var docs by rememberSaveable(project) { mutableStateOf(user.docs.joinToString("\n")) }
    var checklists by rememberSaveable(project) { mutableStateOf(user.checklists.joinToString("\n")) }
    var error by remember { mutableStateOf<String?>(null) }
    fun lines(text: String) = text.lines().map(String::trim).filter(String::isNotEmpty)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Документы и чек-листы — $project") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Пути от корня репозитория, по одному на строке, например docs/plan.md.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = docs, onValueChange = { docs = it; error = null }, label = { Text("Ключевые документы") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = checklists, onValueChange = { checklists = it; error = null }, label = { Text("Файлы с чекбоксами [ ] / [x]") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                Text("Прогресс по чек-листам появится после следующего обновления.", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (val r = loader.saveProjectPaths(project, lines(docs), lines(checklists))) {
                    is Outcome.Success -> onSaved()
                    is Outcome.Failure -> error = r.errors.first().let { d -> "Не сохранено: ${d.message}" + (d.subject?.let { " — $it" } ?: "") }
                }
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Отмена") } },
    )
}

/**
 * Правка файла проекта (F-69; D-36): текст с основной ветки GitHub, сообщение коммита и
 * куда — новая ветка с PR (уровень 1: окно «что уйдёт») или прямо в основную (уровень 2:
 * окно «что изменится» и PIN). В окне — дифф по строкам. Файл на GitHub изменили, пока он
 * был открыт, — отказ, правка не затирает чужую.
 */
@Composable
internal fun EditScreen(project: String, path: String, loader: Loader, onBack: () -> Unit) {
    var loaded by remember(project, path) { mutableStateOf<Outcome<EditActions.Edit>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(project, path, reload) {
        loaded = null
        loader.editable(project, path) { loaded = it }
    }
    var text by rememberSaveable(project, path, reload) { mutableStateOf<String?>(null) }
    var message by rememberSaveable(project, path) { mutableStateOf("") }
    var toDefault by rememberSaveable(project, path) { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PullActions.Request?>(null) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val context = LocalContext.current
    val taps = remember { LinkTaps() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
        Text("Правка: $project · $path", style = MaterialTheme.typography.titleMedium)
        result?.let { (ok, line) ->
            Text(line, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            line.substringAfter(" — ", "").takeIf { it.startsWith("https://") }?.let { url -> TextButton(onClick = { external(context, taps, url) }) { Text("Ссылка") } }
        }
        when (val l = loaded) {
            null -> Text("Читаю файл с GitHub…", style = MaterialTheme.typography.bodySmall)
            is Outcome.Failure -> {
                Text("Файл не прочитан: ${l.errors.first().message}", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { reload++ }) { Text("Повторить") }
            }
            is Outcome.Success -> {
                val e = l.value
                val current = text ?: e.blob.text
                // Сообщение по умолчанию — один раз после загрузки; стереть его человек может.
                LaunchedEffect(e) { if (message.isEmpty()) message = EditActions.defaultMessage(e) }
                Text("${e.repo} · ветка ${e.base} · блоб ${e.blob.sha.take(7)}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = current, onValueChange = { text = it }, label = { Text("Текст") }, enabled = !running,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.fillMaxWidth(), minLines = 8,
                )
                OutlinedTextField(value = message, onValueChange = { message = it }, label = { Text("Сообщение коммита") }, enabled = !running, modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth().toggleable(value = !toDefault, role = Role.RadioButton) { toDefault = false }.padding(vertical = 4.dp)) {
                    Text((if (!toDefault) "● " else "○ ") + "Новая ветка и PR")
                }
                Row(Modifier.fillMaxWidth().toggleable(value = toDefault, role = Role.RadioButton) { toDefault = true }.padding(vertical = 4.dp)) {
                    Text((if (toDefault) "● " else "○ ") + "Прямо в ${e.base} — с PIN")
                }
                val why = EditActions.invalid(e, current, message)
                Button(
                    enabled = why == null && !running,
                    onClick = {
                        val branch = EditActions.branchName(e, com.dpsmpx.dpai.core.clock.Clock.SYSTEM.now())
                        val c = EditActions.command(e, current, message, toDefault, branch)
                        pending = PullActions.Request(c, if (toDefault) PullActions.Way.DEVICE else PullActions.Way.SHOWN, text = current)
                    },
                ) { Text("Показать изменения…") }
                why?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                pending?.let { req ->
                    val hunks = remember(req) { LineDiff.hunks(LineDiff.diff(e.blob.text, req.text.orEmpty())) }
                    AlertDialog(
                        onDismissRequest = { pending = null },
                        title = { Text(if (req.way == PullActions.Way.SHOWN) "Что уйдёт" else "Что изменится") },
                        text = {
                            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                for (line in EditActions.preview(req.command)) Text(line)
                                for (h in hunks.take(MAX_DIFF_LINES)) {
                                    Text(
                                        h, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = when {
                                            h.startsWith("+ ") -> Color(com.dpsmpx.dpai.ui.AppPalette.semantic(com.dpsmpx.dpai.ui.AppPalette.Role.DONE, LocalStudioLook.current.dark(isSystemInDarkTheme())))
                                            h.startsWith("- ") -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                }
                                if (hunks.size > MAX_DIFF_LINES) Text("… ещё ${hunks.size - MAX_DIFF_LINES} строк", style = MaterialTheme.typography.bodySmall)
                                if (req.way == PullActions.Way.DEVICE) Text("Дальше — PIN или отпечаток.", style = MaterialTheme.typography.bodySmall)
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                pending = null
                                running = true
                                result = null
                                loader.act(req) { r ->
                                    running = false
                                    result = when (r) {
                                        is Outcome.Success -> true to ("Готово: ${r.value.detail}" + (r.value.link?.let { " — $it" } ?: ""))
                                        is Outcome.Failure -> false to "Не выполнено: ${r.errors.first().message}"
                                    }
                                    if (r is Outcome.Success) {
                                        text = null
                                        message = ""
                                        reload++
                                    }
                                }
                            }) { Text(if (req.way == PullActions.Way.SHOWN) "Отправить" else "Дальше — PIN") }
                        },
                        dismissButton = { TextButton(onClick = { pending = null }) { Text("Отмена") } },
                    )
                }
            }
        }
    }
}

/** Сколько строк диффа показывает окно правки — остальное счётом. */
private const val MAX_DIFF_LINES = 400

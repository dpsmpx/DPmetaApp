package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.LinkTaps
import com.dpsmpx.dpmeta.actions.ActionKind
import com.dpsmpx.dpmeta.app.screens.BranchActions
import com.dpsmpx.dpmeta.app.screens.PullActions
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.github.GitHub
import com.dpsmpx.dpmeta.github.PullDetail

/**
 * PR всех проектов (F-11): фильтры «Все», «Ждут автора», «Черновики», «Давние» и проект;
 * касание — экран PR с карточкой и действиями (F-12). Данные — из среза синхронизации.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun Pulls(
    rows: List<Screens.PullRow>,
    now: com.dpsmpx.dpai.core.clock.Timestamp,
    filter: Screens.PullFilter,
    project: String?,
    onFilter: (Screens.PullFilter) -> Unit,
    onProject: (String?) -> Unit,
    open: (Screens.PullRow) -> Unit,
) {
    val shown = remember(rows, filter, project) { Screens.filterPulls(rows, filter, project) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "filters") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (f in Screens.PullFilter.entries) {
                        val n = Screens.filterPulls(rows, f, project).size
                        FilterChip(selected = f == filter, onClick = { onFilter(f) }, label = { Text("${f.title} $n") })
                    }
                }
                val projects = rows.map { it.project }.distinct().sorted()
                if (projects.size > 1) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = project == null, onClick = { onProject(null) }, label = { Text("Все проекты") })
                        for (p in projects) FilterChip(selected = p == project, onClick = { onProject(if (p == project) null else p) }, label = { Text(p) })
                    }
                }
                Text("PR: ${shown.size}", style = MaterialTheme.typography.titleMedium)
            }
        }
        items(shown.size, key = { "pr:${shown[it].project}:${shown[it].number}" }) { n ->
            val r = shown[n]
            Column(Modifier.fillMaxWidth().clickable { open(r) }.padding(vertical = 4.dp)) {
                Text("#${r.number} ${r.title}", fontWeight = FontWeight.SemiBold)
                Text(Screens.pullLine(r, now), style = MaterialTheme.typography.bodySmall, color = if (r.stale) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * «Ждут меня» (D-176, п. 4): запросы ИИ — к «AI» на «Запросах», ревью — к экрану PR, назначенные
 * issues — на GitHub. Ревью и issues отбираются по логину владельца токена.
 */
@Composable
internal fun WaitingList(list: List<Screens.Waiting>, me: String?, loader: Loader, onAi: ((requests: Boolean) -> Unit)?, open: (Nav) -> Unit) = LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    item { Text("Ждут меня: ${Screens.waitingCount(list, me)}", style = MaterialTheme.typography.titleMedium) }
    if (me == null) item { Text("Логин GitHub появится после «Обновить»: по нему отбираются ревью и назначенные issues.", style = MaterialTheme.typography.bodySmall) }
    if (list.isEmpty() && me != null) item { Text("Ничего не ждёт: ревью не запрошено, issues не назначены, запросов ИИ нет.", style = MaterialTheme.typography.bodySmall) }
    val keys = contentKeys(list) { "${it.project}|${it.title}" }
    items(list.size, key = { "w:${keys[it]}" }) { n ->
        val w = list[n]
        val context = LocalContext.current
        val taps = remember { LinkTaps() }
        Column(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                when {
                    w.pull != null -> open(Nav.Pull(w.project, w.pull.toInt()))
                    w.issue != null -> loader.repo(w.project) { r -> r.valueOrNull()?.let { repo -> external(context, taps, "https://github.com/$repo/issues/${w.issue}") } }
                    else -> onAi?.invoke(true)
                }
            }.padding(vertical = 4.dp),
        ) {
            if (w.project.isNotEmpty()) Text(w.project, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            Text(w.title + " ▸")
        }
    }
}

/**
 * Карточка PR (F-11): описание — разделы «Сделано / Осталось / Проверки» выделены, прочие
 * свёрнуты под ними; коммиты, файлы со статистикой и обсуждение — по кнопке (три запроса).
 */
@Composable
private fun PullCardView(project: String, p: PullDetail, loader: Loader) {
    val sections = remember(p) { PullActions.sections(p) }
    var card by remember(project, p.number) { mutableStateOf<Outcome<PullActions.Card>?>(null) }
    var loading by remember(project, p.number) { mutableStateOf(false) }
    var more by rememberSaveable(project, p.number) { mutableStateOf(false) }
    for ((title, text) in sections) {
        val main = PullActions.isMain(title)
        if (!main && !more) continue
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, color = if (main) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                androidx.compose.foundation.text.selection.SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    val hidden = sections.count { !PullActions.isMain(it.first) }
    if (hidden > 0) TextButton(onClick = { more = !more }) { Text(if (more) "Скрыть прочие разделы" else "Прочие разделы описания: $hidden") }
    when (val c = card) {
        null -> TextButton(enabled = !loading, onClick = {
            loading = true
            loader.pullCard(project, p.number) { card = it; loading = false }
        }) { Text("Коммиты, файлы и обсуждение") }
        is Outcome.Failure -> {
            Text("Не прочитано: ${c.errors.first().message}", color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { card = null }) { Text("Повторить") }
        }
        is Outcome.Success -> {
            val v = c.value
            Text("Коммиты: ${v.commits.size}" + if (v.commits.size >= com.dpsmpx.dpmeta.github.GitHubWrite.MAX_LIST) " (первые)" else "", fontWeight = FontWeight.SemiBold)
            for (x in v.commits) Text(PullActions.commitLine(x), style = MaterialTheme.typography.bodySmall)
            Text("Файлы: ${v.files.size}" + if (v.files.size >= com.dpsmpx.dpmeta.github.GitHubWrite.MAX_LIST) " (первые)" else "", fontWeight = FontWeight.SemiBold)
            for (f in v.files) Text(PullActions.fileLine(f), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            Text("Обсуждение: ${v.notes.size}", fontWeight = FontWeight.SemiBold)
            for (n in v.notes) {
                Text(PullActions.noteHead(n), style = MaterialTheme.typography.labelMedium)
                if (n.text.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer { Text(n.text, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
}

/**
 * PR из карточки (F-12, F-13): свежий PR с GitHub и действия с уровнями (D-07, D-36).
 * Комментарий, ревью и «Из черновика» — окно «что уйдёт» и «Отправить» (уровень 1);
 * «Влить» и «Закрыть» — окно «что изменится», затем PIN или отпечаток (уровень 2). Если
 * «Влить» не чист (F-13: проверки описания не зелёные, GitHub видит препятствие) — причины
 * и отметка «понимаю»; черновик и конфликт — кнопка недоступна. Итог — строкой и в журнале.
 */
@Composable
internal fun PullScreen(project: String, number: Int, checks: String?, loader: Loader, onBack: () -> Unit) {
    var loaded by remember(project, number) { mutableStateOf<Outcome<Pair<com.dpsmpx.dpai.core.git.RepoRef, PullDetail>>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(project, number, reload) {
        loaded = null
        loader.pull(project, number) { loaded = it }
    }
    var text by rememberSaveable(project, number) { mutableStateOf("") }
    var pending by remember { mutableStateOf<PullActions.Request?>(null) }
    var accept by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val context = LocalContext.current
    val taps = remember { LinkTaps() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
        Text("$project · PR #$number", style = MaterialTheme.typography.titleMedium)
        when (val l = loaded) {
            null -> Text("Читаю PR с GitHub…", style = MaterialTheme.typography.bodySmall)
            is Outcome.Failure -> {
                Text("PR не прочитан: ${l.errors.first().message}", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { reload++ }) { Text("Повторить") }
            }
            is Outcome.Success -> {
                val (repo, p) = l.value
                Text(p.title, fontWeight = FontWeight.SemiBold)
                for (line in PullActions.lines(p, checks)) Text(line, style = MaterialTheme.typography.bodySmall)
                PullActions.sizeLine(p).takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (p.url.isNotEmpty()) TextButton(onClick = { external(context, taps, p.url) }) { Text("Ссылка на GitHub") }
                PullCardView(project, p, loader)
                if (PullActions.open(p)) {
                    OutlinedTextField(
                        value = text, onValueChange = { text = it }, label = { Text("Комментарий или текст ревью") },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, enabled = !running,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { pending = PullActions.Request(PullActions.comment(repo, p, text.trim()), PullActions.Way.SHOWN) }, enabled = text.isNotBlank() && !running) { Text("Комментарий…") }
                        OutlinedButton(onClick = { pending = PullActions.Request(PullActions.review(repo, p, true, text.trim()), PullActions.Way.SHOWN) }, enabled = !running) { Text("Одобрить…") }
                        OutlinedButton(onClick = { pending = PullActions.Request(PullActions.review(repo, p, false, text.trim()), PullActions.Way.SHOWN) }, enabled = text.isNotBlank() && !running) { Text("Запросить изменения…") }
                        if (p.draft) OutlinedButton(onClick = { pending = PullActions.Request(PullActions.ready(repo, p), PullActions.Way.SHOWN) }, enabled = !running) { Text("Из черновика…") }
                    }
                    val blocked = PullActions.mergeBlocked(p)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = { accept = false; pending = PullActions.Request(PullActions.merge(repo, p), PullActions.Way.DEVICE) }, enabled = blocked == null && !running) { Text("Влить…") }
                        OutlinedButton(onClick = { pending = PullActions.Request(PullActions.close(repo, p), PullActions.Way.DEVICE) }, enabled = !running) {
                            Text("Закрыть…", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    blocked?.let { Text("Влить нельзя: $it", style = MaterialTheme.typography.bodySmall) }
                }
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                result?.let { (ok, line) -> Text(line, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error) }
                pending?.let { req ->
                    val warnings = if (req.command.kind == ActionKind.PR_MERGE) PullActions.mergeWarnings(p, checks) else emptyList()
                    AlertDialog(
                        onDismissRequest = { pending = null },
                        title = { Text(if (req.way == PullActions.Way.SHOWN) "Что уйдёт" else "Что изменится") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (line in PullActions.preview(req.command, p)) Text(line)
                                if (warnings.isNotEmpty()) {
                                    Text("Внимание:", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                                    for (w in warnings) Text("• $w", color = MaterialTheme.colorScheme.error)
                                    Row(
                                        Modifier.fillMaxWidth().toggleable(value = accept, role = Role.Checkbox) { accept = it },
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = accept, onCheckedChange = null)
                                        Text("Понимаю, влить всё равно")
                                    }
                                }
                                if (req.way == PullActions.Way.DEVICE) Text("Дальше — PIN или отпечаток.", style = MaterialTheme.typography.bodySmall)
                            }
                        },
                        confirmButton = {
                            TextButton(
                                enabled = warnings.isEmpty() || accept,
                                onClick = {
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
                                            text = ""
                                            reload++
                                        }
                                    }
                                },
                            ) { Text(if (req.way == PullActions.Way.SHOWN) "Отправить" else "Дальше — PIN") }
                        },
                        dismissButton = { TextButton(onClick = { pending = null }) { Text("Отмена") } },
                    )
                }
            }
        }
    }
}

/**
 * Ветка из карточки (F-14; D-36, D-37): влита ли в основную, голова, защита; удалить.
 * Влитая — окно «что изменится» и PIN (уровень 2); невлитая — красный экран «что будет
 * потеряно безвозвратно» и ввод имени ветки, без биометрии (уровень 3). Основную и
 * защищённую пульт не удаляет. Итог — строкой и в журнале действий (с SHA головы).
 */
@Composable
internal fun BranchScreen(project: String, name: String, openPulls: List<Long>, loader: Loader, onBack: () -> Unit) {
    var loaded by remember(project, name) { mutableStateOf<Outcome<BranchActions.View>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(project, name, reload) {
        loaded = null
        loader.branch(project, name) { loaded = it }
    }
    var asking by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
        Text("$project · ветка $name", style = MaterialTheme.typography.titleMedium)
        result?.let { (ok, line) -> Text(line, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error) }
        when (val l = loaded) {
            null -> Text("Читаю ветку с GitHub…", style = MaterialTheme.typography.bodySmall)
            is Outcome.Failure -> {
                // После удаления ветки на GitHub нет — это не ошибка экрана, а итог выше.
                if (result?.first != true) Text("Ветка не прочитана: ${l.errors.first().message}", color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { reload++ }) { Text("Повторить") }
            }
            is Outcome.Success -> {
                val v = l.value
                for (line in BranchActions.lines(v)) Text(line, style = MaterialTheme.typography.bodySmall)
                if (openPulls.isNotEmpty()) Text("Открытые PR из неё: " + openPulls.joinToString(", ") { "#$it" }, style = MaterialTheme.typography.bodySmall)
                val blocked = BranchActions.deleteBlocked(v)
                if (blocked != null) {
                    Text("Удалить нельзя: $blocked", style = MaterialTheme.typography.bodySmall)
                } else {
                    OutlinedButton(onClick = { typed = ""; asking = true }, enabled = !running) {
                        Text(if (v.merged) "Удалить влитую ветку…" else "Удалить невлитую ветку…", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (asking) {
                    val command = BranchActions.delete(v)
                    val go: (PullActions.Request) -> Unit = { req ->
                        asking = false
                        running = true
                        result = null
                        loader.act(req) { r ->
                            running = false
                            result = when (r) {
                                is Outcome.Success -> true to "Готово: ${r.value.detail}"
                                is Outcome.Failure -> false to "Не выполнено: ${r.errors.first().message}"
                            }
                            if (r is Outcome.Success) reload++
                        }
                    }
                    if (v.merged) {
                        AlertDialog(
                            onDismissRequest = { asking = false },
                            title = { Text("Что изменится") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    for (line in BranchActions.preview(v, openPulls)) Text(line)
                                    Text("Дальше — PIN или отпечаток.", style = MaterialTheme.typography.bodySmall)
                                }
                            },
                            confirmButton = { TextButton(onClick = { go(PullActions.Request(command, PullActions.Way.DEVICE)) }) { Text("Дальше — PIN") } },
                            dismissButton = { TextButton(onClick = { asking = false }) { Text("Отмена") } },
                        )
                    } else {
                        DangerDialog(
                            title = "Что будет потеряно безвозвратно",
                            losses = BranchActions.losses(v, openPulls),
                            name = command.nameToType,
                            typed = typed,
                            onTyped = { typed = it },
                            onDismiss = { asking = false },
                            onConfirm = { go(PullActions.Request(command, PullActions.Way.TYPED, typed)) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Красный экран уровня 3 (D-37, F-70): что будет потеряно безвозвратно и ввод [name] —
 * кнопка включается только при точном совпадении (ядро сверяет ещё раз). Без биометрии —
 * слово автора: ввод имени и есть подтверждение.
 */
@Composable
private fun DangerDialog(title: String, losses: List<String>, name: String, typed: String, onTyped: (String) -> Unit, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.errorContainer,
        titleContentColor = MaterialTheme.colorScheme.onErrorContainer,
        textContentColor = MaterialTheme.colorScheme.onErrorContainer,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (line in losses) Text("• $line")
                Text("Чтобы подтвердить, введите: $name", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = typed, onValueChange = onTyped, singleLine = true, label = { Text("Имя") },
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = typed.trim() == name) { Text("Удалить навсегда", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.LocalStudioLook
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.LinkTaps
import com.dpsmpx.dpmeta.actions.ActionEntry
import com.dpsmpx.dpmeta.actions.ActionKind
import com.dpsmpx.dpmeta.actions.ActionStatus
import com.dpsmpx.dpmeta.app.data.CommandSession
import com.dpsmpx.dpmeta.app.screens.CommandActions
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.formats.CommandSpec

/**
 * Журнал действий (F-44): новые сверху; что, где, когда, как подтверждено и чем
 * кончилось; поиск по всем полям; «Поделиться» — текстом, найденное.
 */
@Composable
internal fun JournalScreen(loader: Loader, onBack: () -> Unit) {
    var entries by remember { mutableStateOf<Outcome<List<ActionEntry>>?>(null) }
    LaunchedEffect(Unit) { loader.journal { entries = it } }
    var query by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val taps = remember { LinkTaps() }
    val rows = (entries as? Outcome.Success)?.value?.filter { it.matches(query) }?.asReversed().orEmpty()
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { loader.share("Журнал действий DP_IDE", rows.joinToString("\n") { journalLine(it) }) }, enabled = rows.isNotEmpty()) { Text("Поделиться") }
            }
        }
        item { Text("Журнал действий", style = MaterialTheme.typography.titleMedium) }
        item {
            OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Поиск") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        when (val e = entries) {
            null -> item { Text("Читаю журнал…", style = MaterialTheme.typography.bodySmall) }
            is Outcome.Failure -> item { Text("Журнал не прочитан: ${e.errors.first().message}", color = MaterialTheme.colorScheme.error) }
            is Outcome.Success -> if (rows.isEmpty()) {
                item { Text(if (e.value.isEmpty()) "Действий из пульта ещё не было." else "Нет записей по поиску.", style = MaterialTheme.typography.bodySmall) }
            } else {
                items(rows, key = { it.id }) { r ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text("${Screens.time(r.at)} · уровень ${r.level} · ${r.target}", style = MaterialTheme.typography.bodySmall)
                        Text(ActionKind.of(r.kind)?.what ?: r.kind, fontWeight = FontWeight.SemiBold)
                        val bad = r.status == ActionStatus.FAILED || r.status == ActionStatus.REFUSED || r.status == ActionStatus.UNKNOWN
                        Text(r.status.word + (r.detail.takeIf { it.isNotEmpty() }?.let { ": $it" } ?: ""), color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        r.link?.let { url -> Text(url, Modifier.clickable(onClickLabel = "ссылка") { external(context, taps, url) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                    }
                }
            }
        }
    }
}

/**
 * Команды проектов (F-40, F-43; D-82): реестр, готовность Linux-среды и
 * рабочее дерево клона. Уровень 1 — окно «что изменится» и журнал. Вывод
 * по ходу; запуск переживает уход с экрана ([CommandSession]).
 */
@Composable
internal fun CommandsScreen(loader: Loader, onBack: () -> Unit) {
    var catalog by remember { mutableStateOf<Outcome<CommandActions.Catalog>?>(null) }
    LaunchedEffect(Unit) { loader.commands { catalog = it } }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") } }
        item { Text("Команды проектов", style = MaterialTheme.typography.titleMedium) }
        item {
            Text(
                "Идут в Linux-среде приложения, в клонах ~/projects — там же, где работают терминал, IDE и «AI». Чтение — сразу; правка рабочего дерева — после окна «что изменится», с записью в журнал.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        when (val c = catalog) {
            null -> item { Text("Читаю реестр…", style = MaterialTheme.typography.bodySmall) }
            is Outcome.Failure -> item { Text("Реестр не прочитан: ${c.errors.first().message}", color = MaterialTheme.colorScheme.error) }
            is Outcome.Success -> items(c.value.commands, key = { it.id }) { spec ->
                val open = opened == spec.id
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = if (open) "свернуть" else "готовность и запуск") { opened = if (open) null else spec.id }.padding(vertical = 4.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(spec.title, fontWeight = FontWeight.SemiBold)
                            Text(
                                (if (spec.anyProject) "любой проект" else spec.project) + " · " + if (spec.level == 0) "только чтение" else "правка рабочего дерева",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (CommandSession.runs.any { (k, r) -> k.startsWith("${spec.id}@") && r.running }) {
                            Text("идёт", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 6.dp))
                        }
                        Text(if (open) "▾" else "▸")
                    }
                    if (open) CommandDetail(spec, c.value, loader)
                }
            }
        }
    }
}

@Composable
private fun CommandDetail(spec: CommandSpec, catalog: CommandActions.Catalog, loader: Loader) {
    var project by rememberSaveable(spec.id) { mutableStateOf(if (spec.anyProject) catalog.anyProjects.firstOrNull() else spec.project) }
    var round by remember { mutableIntStateOf(0) }
    var checked by remember { mutableStateOf<Outcome<CommandActions.Checked>?>(null) }
    LaunchedEffect(spec.id, project, round) {
        checked = null
        project?.let { p ->
            loader.commandCheck(spec, catalog.catalog, p) { checked = it }
        }
    }
    var installing by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (spec.anyProject) {
            if (catalog.anyProjects.isEmpty()) {
                Text("Нет проектов со своим клоном — отметьте их в «Клоны репозиториев».", style = MaterialTheme.typography.bodySmall)
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in catalog.anyProjects) FilterChip(selected = p == project, onClick = { project = p }, label = { Text(p) })
                }
            }
        }
        Text(spec.line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        spec.expect?.let { Text("Ждать: $it.", style = MaterialTheme.typography.bodySmall) }
        when (val ch = checked) {
            null -> if (project != null) Text("Проверяю готовность…", style = MaterialTheme.typography.bodySmall)
            is Outcome.Failure -> Text(ch.errors.first().message.replaceFirstChar { it.uppercase() }, color = MaterialTheme.colorScheme.error)
            is Outcome.Success -> {
                val v = ch.value
                Text("Каталог: ${v.dir}", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                if (v.tree != null) Text(CommandActions.treeLine(v.tree), style = MaterialTheme.typography.bodySmall)
                for (st in v.steps) {
                    Text((if (st.ok) "✓ " else "✗ ") + st.title, style = MaterialTheme.typography.bodySmall, color = if (st.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                    if (!st.ok) st.hint?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 16.dp)) }
                }
                val key = CommandSession.key(spec.id, v.spot.project)
                val run = CommandSession.runs[key]
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    if (v.missing.isNotEmpty()) {
                        OutlinedButton(onClick = {
                            installing = true
                            installed = null
                            loader.commandInstall(v.missing) { r ->
                                installing = false
                                installed = when (r) {
                                    is Outcome.Success -> "Пакеты поставлены: ${v.missing.joinToString(", ")}."
                                    is Outcome.Failure -> "Не поставлены: ${r.errors.first().message}"
                                }
                                round++
                            }
                        }, enabled = !installing) { Text(if (installing) "Ставлю…" else "Поставить пакеты") }
                    }
                    if (run?.running == true) {
                        OutlinedButton(onClick = { CommandSession.stop(key) }) { Text("Остановить") }
                    } else {
                        Button(onClick = { if (spec.level == 1) confirming = true else loader.commandStart(spec, v) }, enabled = v.ready) {
                            Text(if (spec.level == 1) "Запустить…" else "Запустить")
                        }
                    }
                    TextButton(onClick = { round++ }, enabled = run?.running != true) { Text("Проверить снова") }
                }
                installed?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (run != null) {
                    if (run.running) Text("Идёт…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    run.result?.let { Text(it, color = if (run.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                    if (run.lines.isNotEmpty()) {
                        val scroll = rememberScrollState()
                        // Вывод — к последней строке по ходу, как в терминале.
                        LaunchedEffect(run.lines.size) { scroll.scrollTo(scroll.maxValue) }
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(
                                run.lines.joinToString("\n"),
                                Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(scroll),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                }
                if (confirming) {
                    AlertDialog(
                        onDismissRequest = { confirming = false },
                        title = { Text("Запустить «${spec.title}»?") },
                        text = { Text(CommandActions.preview(spec, v.spot, v.tree).joinToString("\n")) },
                        confirmButton = {
                            TextButton(onClick = {
                                confirming = false
                                loader.commandStart(spec, v)
                            }) { Text("Запустить") }
                        },
                        dismissButton = { TextButton(onClick = { confirming = false }) { Text("Отмена") } },
                    )
                }
            }
        }
    }
}

/**
 * Имя профиля Claude с цветом — кружком у имени (D-83; ТЗ, F-17): не фон и не текст; набор
 * цветов — свой, вне смысловых (`ProfileColors`). Без цвета — только имя.
 */
@Composable
internal fun ProfileName(name: String, color: String?) {
    val c = com.dpsmpx.dpai.ui.ProfileColors.of(color)
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (c != null) {
            val dark = LocalStudioLook.current.dark(isSystemInDarkTheme())
            androidx.compose.foundation.layout.Box(
                // Кружок — не элемент для TalkBack: имя рядом его называет.
                Modifier.size(10.dp).background(Color(c.of(dark)), androidx.compose.foundation.shape.CircleShape)
                    .then(Modifier.clearAndSetSemantics { }),
            )
        }
        Text(name)
    }
}

/** Строка журнала для «Поделиться»: время, уровень, действие, цель, итог, ссылка. */
private fun journalLine(r: ActionEntry): String =
    listOf(Screens.time(r.at), "ур. ${r.level}", r.kind, r.target, r.status.word, r.detail, r.link.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")

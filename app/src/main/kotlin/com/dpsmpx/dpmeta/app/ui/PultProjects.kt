package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.StudioLayout
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.app.R
import com.dpsmpx.dpmeta.app.screens.IdeOpen
import com.dpsmpx.dpmeta.app.screens.ProjectDirectory
import com.dpsmpx.dpmeta.app.screens.PublishActions
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.app.screens.Screens.DevTab
import com.dpsmpx.dpmeta.app.screens.Stats
import com.dpsmpx.dpmeta.github.GitHub
import com.dpsmpx.dpmeta.metrics.Feed
import com.dpsmpx.dpmeta.metrics.FeedEvent

/**
 * «Опубликовать на GitHub» (D-150): окно уровня 1 — что уйдёт и куда; «Опубликовать» —
 * подтверждение. Без токена — переход к нему. Неудачная отправка ветки — «Повторить»:
 * созданный репозиторий не создаётся второй раз.
 */
@Composable
internal fun PublishDialog(project: Screens.LocalProject, hasToken: Boolean, loader: Loader, onToken: () -> Unit, onClose: () -> Unit) {
    var name by rememberSaveable(project.id) { mutableStateOf(project.name) }
    var owner by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<PublishActions.Published?>(null) }
    LaunchedEffect(project.id, hasToken) {
        if (hasToken) loader.viewer { r -> when (r) { is Outcome.Success -> owner = r.value; is Outcome.Failure -> error = r.errors.first().message } }
    }
    val invalid = PublishActions.invalid(name)
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Опубликовать на GitHub") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val done = result
                when {
                    !hasToken -> Text("Нужен токен GitHub с правом создавать репозитории (Administration: write) и записывать содержимое (Contents: write).")
                    done != null -> {
                        Text(done.note)
                        done.link?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    else -> {
                        OutlinedTextField(name, { name = it.take(110); error = null }, label = { Text("Имя репозитория") }, singleLine = true,
                            isError = invalid != null, supportingText = { Text(invalid ?: "закрытый, у владельца токена") }, modifier = Modifier.fillMaxWidth())
                        for (line in PublishActions.preview(project, owner, name)) Text(line, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                !hasToken -> TextButton(onClick = onToken) { Text("К токену") }
                result != null -> TextButton(onClick = onClose) { Text("Готово") }
                else -> TextButton(enabled = !busy && invalid == null && owner != null, onClick = {
                    busy = true
                    error = null
                    loader.publish(project, name.trim()) { r ->
                        busy = false
                        when (r) {
                            is Outcome.Success -> result = r.value
                            is Outcome.Failure -> error = r.errors.first().message
                        }
                    }
                }) { Text(if (error != null) "Повторить" else "Опубликовать") }
            }
        },
        dismissButton = { if (result == null) TextButton(enabled = !busy, onClick = onClose) { Text("Отмена") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DevTabs(selected: DevTab, onSelect: (DevTab) -> Unit) {
    PrimaryTabRow(selectedTabIndex = selected.ordinal, containerColor = androidx.compose.ui.graphics.Color.Transparent, divider = {}) {
        for (t in DevTab.entries) Tab(selected = t == selected, onClick = { onSelect(t) }, modifier = Modifier.heightIn(min = StudioLayout.touchTarget)) {
            Text(t.title, Modifier.padding(horizontal = StudioLayout.extraSmall),
                style = MaterialTheme.typography.labelLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

/**
 * Сводка (UX-6; ТЗ, F-04, §9): одна сетка плиток — у каждой свой экран,
 * строка «AI» (D-76), последние события и вся лента. «Обновить» — в
 * заголовке и жестом «потянуть»; итог — снэкбаром.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Summary(
    s: Screens.Summary,
    view: PultView,
    onSync: () -> Unit,
    onAi: ((requests: Boolean) -> Unit)?,
    onTile: (Screens.Goes) -> Unit,
    onProject: (String) -> Unit,
    onFeed: () -> Unit,
) = PullToRefreshBox(isRefreshing = view.busy, onRefresh = { if (view.hasToken) onSync() }, modifier = Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
        val history = remember(view.history, view.state?.asOf) { view.state?.let { Stats.tiles(view.history, it.asOf) }.orEmpty().associateBy { it.metric.id } }
        SummaryTiles(Screens.tiles(s), history, onTile)
        view.ai?.let { c ->
            Card(Modifier.fillMaxWidth().clickable(enabled = onAi != null) { onAi?.invoke(Screens.aiToRequests(c)) }) {
                Text(Screens.aiLine(c) + " ▸", Modifier.padding(Tokens.gap))
            }
        }
        // Студия по рабочим проектам (D-176): задачи, запросы, сборки за сутки, расход — к «AI».
        view.studio?.let { list ->
            Card(Modifier.fillMaxWidth().clickable(enabled = onAi != null) { onAi?.invoke(false) }) {
                Text(Screens.studioLine(list) + " ▸", Modifier.padding(Tokens.gap))
            }
        }
        val recent = remember(view.feed) { Screens.feed(view.feed).take(SUMMARY_EVENTS) }
        Text("Последние события", style = MaterialTheme.typography.titleSmall)
        if (recent.isEmpty()) Text("Событий нет: они появляются со второй синхронизации.", style = MaterialTheme.typography.bodySmall)
        for (r in recent) {
            Column(Modifier.fillMaxWidth().clickable(enabled = r.project.isNotEmpty() || onAi != null, onClickLabel = if (r.project.isEmpty()) "открыть ИИ" else "карточка проекта") { if (r.project.isEmpty()) onAi?.invoke(false) else onProject(r.project) }.padding(vertical = 4.dp)) {
                Text(r.time + " · " + (if (r.project.isEmpty()) "" else "${r.project} · ") + r.kind, style = MaterialTheme.typography.bodySmall)
                Text(r.text, maxLines = 2)
            }
        }
        TextButton(onClick = onFeed) { Text("Вся лента ▸") }
    }
}

/** Сколько последних событий на сводке; остальные — «Вся лента ▸». */
private const val SUMMARY_EVENTS = 3

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ProjectList(
    entries: List<ProjectDirectory.Entry>,
    view: PultView,
    selectedKey: String?,
    onNew: (() -> Unit)?,
    onProjects: () -> Unit,
    onOpen: (ProjectDirectory.Entry) -> Unit,
    onConnectGitHub: () -> Unit,
) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                onNew?.let { TextButton(onClick = it) { Text(androidx.compose.ui.res.stringResource(R.string.pult_project_create)) } }
                if (view.hasToken) ProjectsButton(view, onProjects)
                else TextButton(onClick = onConnectGitHub) {
                    Text(androidx.compose.ui.res.stringResource(R.string.pult_project_connect_github))
                }
            }
            if (entries.isEmpty()) Text(androidx.compose.ui.res.stringResource(R.string.pult_projects_empty), style = MaterialTheme.typography.bodySmall)
        }
        items(entries, key = { it.key }) { row ->
            val selectedRow = row.key == selectedKey
            Card(
                Modifier.fillMaxWidth().semantics { selected = selectedRow }.clickable { onOpen(row) },
                colors = if (selectedRow) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else CardDefaults.cardColors(),
            ) {
                Column(Modifier.padding(Tokens.gap)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(row.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f),
                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        row.summary?.errors?.takeIf { it > 0 }?.let {
                            Text(androidx.compose.ui.res.stringResource(R.string.pult_project_source_errors, it),
                                Modifier.padding(start = StudioLayout.extraSmall), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                    val places = row.workspaces.map { it.place }.distinct() + listOfNotNull(row.repo?.toString())
                    if (places.isNotEmpty()) Text(places.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    row.summary?.let { summary ->
                        Text("${summary.working} · ${Screens.projectLine(summary)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CardScreen(
    entry: ProjectDirectory.Entry,
    snapshot: Screens.Card?,
    studio: List<Screens.StudioWork>?,
    loader: Loader,
    onBack: () -> Unit,
    open: (Nav) -> Unit,
    onOpenProject: (String) -> Unit,
    onPublish: (Screens.LocalProject) -> Unit,
) {
    val header: @Composable () -> Unit = {
        ProjectCardHeader(entry, onBack, onOpenProject, onPublish, open)
    }
    if (snapshot == null) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { header() }
            entry.remoteName?.let { name ->
                item {
                    Text(androidx.compose.ui.res.stringResource(R.string.pult_project_no_snapshot), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { open(Nav.Dir(name, "")) }) { Text(androidx.compose.ui.res.stringResource(R.string.pult_project_files)) }
                }
            }
        }
        return
    }
    var pathsVersion by remember(snapshot.name) { mutableStateOf(0) }
    val user = remember(snapshot.name, pathsVersion) { loader.projectPaths(snapshot.name) }
    val localRoots = entry.workspaces.filter { it.inApp }.map { it.root.trimEnd('/') }
    val root = remember(snapshot.name) { loader.guestRoot(snapshot.name) }
    val work = studio?.firstOrNull { it.root.trimEnd('/') in localRoots }
    val studioSection = Screens.studioSection(work, studio != null && root != null)
    CardList(snapshot, user, studioSection, loader, open, header) { pathsVersion++ }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ProjectCardHeader(
    entry: ProjectDirectory.Entry,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onPublish: (Screens.LocalProject) -> Unit,
    open: (Nav) -> Unit,
) {
    val links = androidx.compose.ui.platform.LocalUriHandler.current
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onBack) { Text(androidx.compose.ui.res.stringResource(R.string.pult_sync_report_back)) }
        Text(entry.name, style = MaterialTheme.typography.titleLarge)
        entry.repo?.let { repo ->
            Text(repo.toString(), style = MaterialTheme.typography.bodySmall)
        }
        for (workspace in entry.workspaces) {
            Text("${workspace.place} · ${workspace.root}", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { onOpen(workspace.id) }) { Text(androidx.compose.ui.res.stringResource(R.string.pult_project_open_ide)) }
                TextButton(onClick = { onPublish(workspace) }) { Text(androidx.compose.ui.res.stringResource(R.string.pult_project_publish)) }
            }
        }
        if (entry.repo != null || entry.remoteName != null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                entry.repo?.let { repo ->
                    TextButton(onClick = {
                        runCatching { links.openUri("https://github.com/$repo") }.onFailure {
                            android.widget.Toast.makeText(context, R.string.pult_project_unavailable, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }) { Text(androidx.compose.ui.res.stringResource(R.string.pult_project_github)) }
                }
                entry.remoteName?.let { name ->
                    TextButton(onClick = { open(Nav.SyncReport(name)) }) { Text(androidx.compose.ui.res.stringResource(R.string.pult_sync_report_title)) }
                }
            }
        }
    }
}

/** Среди дополнительных документов одинаковые имена различаем полным путём. */
internal fun extraDocuments(paths: List<String>, files: List<Pair<String, String>>): List<Pair<String, String>> {
    if (paths.isEmpty()) return emptyList()
    val shown = files.mapTo(hashSetOf()) { it.second }
    val extra = paths.filterNot { it in shown }
    val counts = extra.groupingBy { it.substringAfterLast('/') }.eachCount()
    return extra.map { path ->
        val name = path.substringAfterLast('/')
        (if (counts.getValue(name) > 1) path else name) to path
    }
}

/**
 * Карточка проекта (UX-8; F-06, F-07): сверху — «Внимание», если есть что
 * сказать; документы — чипами; разделы — свёрнутыми строками с итогом;
 * решение — касанием открывает журнал на своём якоре.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CardList(
    c: Screens.Card,
    user: com.dpsmpx.dpmeta.model.UserProject?,
    studio: Screens.CardSection?,
    loader: Loader,
    open: (Nav) -> Unit,
    header: @Composable () -> Unit,
    onPathsSaved: () -> Unit,
) {
    val view = remember(c) { Screens.cardView(c) }
    val opened = rememberSaveable(c.name, saver = listSaver(save = { it.toList() }, restore = { it.toMutableStateList() })) { mutableStateListOf<String>() }
    var issueOpen by rememberSaveable(c.name) { mutableStateOf(false) }
    var pathsOpen by rememberSaveable(c.name) { mutableStateOf(false) }
    // Документ — в редакторе IDE, если проект рабочий; иначе спросить или читать в пульте (D-177).
    var ideVersion by remember(c.name) { mutableStateOf(0) }
    var access by remember(c.name) { mutableStateOf<IdeOpen.Access>(IdeOpen.Access.Unavailable) }
    LaunchedEffect(c.name, ideVersion) { loader.ideAccess(c.name) { access = it } }
    var askPath by rememberSaveable(c.name) { mutableStateOf<String?>(null) }
    var ideNote by remember(c.name) { mutableStateOf<String?>(null) }
    val openDoc: (String) -> Unit = { path ->
        when (IdeOpen.tap(access)) {
            IdeOpen.Tap.IDE -> loader.openInIde(c.name, path, adopt = false) { r ->
                if (r is Outcome.Failure) {
                    ideNote = "IDE: ${r.errors.first().message}"
                    open(Nav.Doc(c.name, path, null))
                }
            }
            IdeOpen.Tap.ASK -> askPath = path
            IdeOpen.Tap.READ -> open(Nav.Doc(c.name, path, null))
        }
    }
    askPath?.let { path ->
        IdeAskDialog(c.name, path, access, loader, onRead = { open(Nav.Doc(c.name, path, null)) }) { note ->
            askPath = null
            ideNote = note
            ideVersion++
        }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { header() }
        item { Text(c.working, style = MaterialTheme.typography.bodySmall) }
        if (view.attention.isNotEmpty()) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Tokens.gap), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Внимание", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                        for (a in view.attention) Text(a, color = MaterialTheme.colorScheme.error)
                        // Ошибки источников — здесь, а не в конце карточки: конфликт клона виден сразу (D-65).
                        for (e in c.errors) Text("  $e", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((title, path) in c.files) AssistChip(onClick = { openDoc(path) }, label = { Text(title) })
                // Ключевые документы пользователя (D-176) — после найденных синхронизацией, без повторов.
                val docs = remember(user?.docs, c.files) { extraDocuments(user?.docs.orEmpty(), c.files) }
                for ((title, path) in docs) AssistChip(onClick = { openDoc(path) }, label = { Text(title) })
                if (user != null) AssistChip(onClick = { pathsOpen = true }, label = { Text("Документы и чек-листы…") })
                AssistChip(onClick = { open(Nav.Dir(c.name, "")) }, label = { Text("Все файлы") })
                AssistChip(onClick = { issueOpen = true }, label = { Text("Новый issue…") })
                AssistChip(onClick = { open(Nav.Brief(c.name, null)) }, label = { Text("Поручить Claude…") })
            }
            ideNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (issueOpen) IssueDialog(c.name, loader) { issueOpen = false }
            if (pathsOpen && user != null) {
                PathsDialog(c.name, user, loader, onClose = { pathsOpen = false }) {
                    pathsOpen = false
                    onPathsSaved()
                }
            }
        }
        for (sec in listOfNotNull(studio) + view.sections) {
            val key = sec.kind.name
            val expanded = key in opened
            val expandable = sec.lines.isNotEmpty()
            item(key = key) {
                Text(
                    sec.title + when {
                        !expandable -> ""
                        expanded -> " ▾"
                        else -> " ▸"
                    },
                    Modifier.fillMaxWidth().clickable(enabled = expandable) {
                        if (expanded) {
                            opened.remove(key)
                        } else {
                            opened.add(key)
                        }
                    }.padding(vertical = 8.dp),
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (expanded) {
                if (sec.kind == Screens.CardSection.Kind.PULLS) {
                    // PR — касанием к его экрану с действиями (F-12); строки проверок — как прежде.
                    items(c.pulls) { pr ->
                        Text(
                            "  #${pr.number} ${pr.title}" + (if (pr.draft) " (черновик)" else "") + " — ${pr.head}, ${pr.updated}" + (pr.ci?.let { " · CI: ${it.word}" } ?: "") + " ▸",
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = "PR и действия") { open(Nav.Pull(c.name, pr.number.toInt())) }.padding(vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    items(sec.lines.drop(c.pulls.size)) { Text("  $it", style = MaterialTheme.typography.bodySmall) }
                } else if (sec.kind == Screens.CardSection.Kind.CHECKLISTS) {
                    // Файл чек-листа — касанием открывается; открытые пункты — под ним (D-176).
                    for ((i, f) in c.checklists.orEmpty().withIndex()) {
                        item(key = "checklist-$i") {
                            Text(
                                "  ${f.path} — " + (if (f.missing) "файла нет" else "${f.done}/${f.total} ▸"),
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !f.missing, onClickLabel = "открыть файл") { openDoc(f.path) }.padding(vertical = 4.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (f.missing) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified,
                            )
                        }
                        items(f.open) { (text, _) -> Text("      ☐ $text", style = MaterialTheme.typography.bodySmall) }
                    }
                } else if (sec.kind == Screens.CardSection.Kind.BRANCHES) {
                    // Ветка — касанием к её экрану: влита ли, удалить (F-14).
                    items(c.branches) { b ->
                        Text(
                            "  ${b.name} — ${b.updated}" + (if (b.recent) " · свежая" else "") + " ▸",
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = "ветка и действия") { open(Nav.Branch(c.name, b.name)) }.padding(vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else {
                    items(sec.lines) { Text("  $it", style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

/**
 * Лента (UX-16): «Вид ▾» и «Проект ▾» в одном ряду, выбранное видно; без
 * совпадений — «Нет событий по фильтру · Сбросить»; вид — меткой; касание
 * события — карточка проекта.
 */
@Composable
internal fun FeedScreen(events: List<FeedEvent>, projects: List<String>, onBack: () -> Unit, onAi: (() -> Unit)? = null, onProject: (String) -> Unit) {
    var project by rememberSaveable { mutableStateOf<String?>(null) }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    val rows = Screens.feed(events, project, kind)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
        Text("Лента", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Choice("Вид", kind?.let { Feed.KINDS[it] ?: it } ?: "все", listOf<Pair<String?, String>>(null to "все виды") + Feed.KINDS.map { (c, t) -> c to t }) { kind = it }
            Choice("Проект", project ?: "все", listOf<Pair<String?, String>>(null to "все проекты") + projects.map { it to it }) { project = it }
        }
        if (rows.isEmpty()) {
            if (project != null || kind != null) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("Нет событий по фильтру", Modifier.weight(1f))
                    TextButton(onClick = { project = null; kind = null }) { Text("Сбросить") }
                }
            } else {
                Text("Событий нет: они появляются со второй синхронизации.")
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val keys = contentKeys(rows) { "${it.time}|${it.project}|${it.kind}|${it.text.hashCode()}" }
            items(rows.size, key = { "feed:${keys[it]}" }) { i ->
                val r = rows[i]
                Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = r.project.isNotEmpty() || onAi != null, onClickLabel = if (r.project.isEmpty()) "открыть ИИ" else "карточка проекта") { if (r.project.isEmpty()) onAi?.invoke() else onProject(r.project) }.padding(vertical = 4.dp)) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(r.time + if (r.project.isEmpty()) "" else " · ${r.project}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(r.kind, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(r.text)
                }
            }
        }
    }
}

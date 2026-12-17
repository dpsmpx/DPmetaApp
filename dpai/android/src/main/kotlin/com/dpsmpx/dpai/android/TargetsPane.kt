package com.dpsmpx.dpai.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.ui.CheckLine
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.TargetScreens
import com.dpsmpx.dpai.ui.Tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Targets приложения (D-35): список targets первым (AI:A-3) — строка
 * «Targets (N) · Терминалы (N) · Добавить», вход в «Linux в приложении» и
 * карточки targets; новый target — с подтверждением отпечатка ключа хоста
 * (T2). Настройка (ключ, контур, копии, `dpai`, диск) — в «Настройках AI».
 * Всё сетевое — вне главного потока.
 */
@Composable
fun TargetsPane(controller: Controller, model: DemoModel) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var targets by remember { mutableStateOf(controller.targets()) }
    val checks = remember { mutableStateMapOf<String, List<CheckLine>>() }
    var form by remember { mutableStateOf(false) }
    // Только что добавленный target — проверить сразу (AI:A-22), без отдельного нажатия.
    var checkNew by remember { mutableStateOf<String?>(null) }
    var projects by remember { mutableStateOf(controller.projects()) }
    var projectFor by remember { mutableStateOf<TargetEntry?>(null) }
    var guide by rememberSaveable { mutableStateOf(false) }
    var linux by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<TargetEntry?>(null) }
    var renaming by remember { mutableStateOf<TargetEntry?>(null) }
    renaming?.let { r ->
        RenameDialog(r) { name ->
            if (name == null) {
                renaming = null
            } else {
                scope.launch {
                    when (val w = withContext(Dispatchers.IO) { controller.rename(r, name) }) {
                        is Outcome.Failure -> checks[r.id.value] = listOf(CheckLine("имя", w.diagnostics.first().message, Tone.ERROR))
                        is Outcome.Success -> targets = controller.targets()
                    }
                    renaming = null
                }
            }
        }
    }
    // Кто чем занят (D-56) — раз в 5 с, пока экран открыт.
    var work by remember { mutableStateOf(emptyMap<com.dpsmpx.dpai.core.ids.ExecutionTargetId, List<String>>()) }
    Poll(periodMs = 5_000) { work = withContext(Dispatchers.IO) { model.work() } }
    if (guide) {
        val close = {
            guide = false
            targets = controller.targets()
            projects = controller.projects()
        }
        // Системный «назад» из инструкции — к Targets, а не из «AI» (AI:A-2).
        androidx.activity.compose.BackHandler(onBack = close)
        SetupPane(controller, model, close)
        return
    }
    if (linux) {
        val close = {
            linux = false
            targets = controller.targets()
        }
        androidx.activity.compose.BackHandler(onBack = close)
        LinuxScreen(onBack = close, controller = controller, model = model)
        return
    }

    LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "head") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Targets (${targets.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                // Открытые вкладки терминала живут, пока жив процесс (D-71): вернуться к ним.
                val terminals = TerminalHub.count.intValue
                if (terminals > 0) TextButton(onClick = { TerminalActivity.start(context, null) }) { Text("Терминалы ($terminals)") }
                Button(onClick = { form = true }) { Text("Добавить") }
            }
        }
        // Пустой список ведёт к инструкции или Linux приложения (AI:A-17, D-202).
        if (targets.isEmpty()) {
            item(key = "empty") {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = { ApiQuickStartRequests.request() }) { Text(androidx.compose.ui.res.stringResource(R.string.api_work_title)) }
                        Text("Настройте Linux в приложении или подключите ПК по SSH — шаги есть в инструкции.", style = MaterialTheme.typography.bodySmall)
                        Row {
                            Button(onClick = { guide = true }) { Text("Инструкция") }
                            TextButton(onClick = { linux = true }) { Text("Linux в приложении") }
                        }
                    }
                }
            }
        }
        // Вход в среду (AI:A-3, терминал §4, п. 9): её экран — отдельно, здесь — одна строка.
        if (targets.isNotEmpty()) item(key = "linux") { LinuxEntry { linux = true } }
        items(targets, key = { it.id.value }) { t ->
            TargetCard(
                t, model, controller, work[t.id].orEmpty(), checks[t.id.value],
                onChecks = { checks[t.id.value] = it },
                onProject = { projectFor = t },
                onRename = { renaming = t },
                onRemove = { removing = t },
                checkNow = checkNew == t.id.value,
                onChecked = { checkNew = null },
            )
        }
        item(key = "project") { ProjectsCard(controller, model, targets, projects) { projects = controller.projects() } }
    }

    removing?.let { t ->
        RemoveDialog(t, model, onCancel = { removing = null }) {
            removing = null
            scope.launch {
                withContext(Dispatchers.IO) { controller.remove(t) }
                targets = controller.targets()
            }
        }
    }

    projectFor?.let { t ->
        ProjectDialog(controller, t, targets.filter { it.configDir != null }) { saved ->
            projectFor = null
            if (saved != null) projects = controller.projects()
        }
    }

    if (form) {
        AddTargetDialog(controller, onDone = { added ->
            form = false
            targets = controller.targets()
            checkNew = added?.id?.value
        })
    }
}

/**
 * Карточка target (AI:A-3; терминал §4, п. 7, A-16): на виду — «Проверить» и
 * «Терминал ▾» (оболочка, исполнитель в терминале, вход Codex или Gemini);
 * в ⋮ — «Проверить вход», «Проект», «Имя», «Удалить». Переключатели, слоты,
 * лимиты — в раскрытии «Настройки target ▸». Адрес и каталог —
 * одной строкой.
 */
@Composable
private fun TargetCard(
    t: TargetEntry,
    model: DemoModel,
    controller: Controller,
    busy: List<String>,
    lines: List<CheckLine>?,
    onChecks: (List<CheckLine>) -> Unit,
    onProject: () -> Unit,
    onRename: () -> Unit,
    onRemove: () -> Unit,
    checkNow: Boolean = false,
    onChecked: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var settings by rememberSaveable(t.id.value) { mutableStateOf(false) }
    var sharedVerify by remember { mutableStateOf(false) }
    var runnerTrust by remember { mutableStateOf(false) }
    var buildChecking by remember { mutableStateOf(false) }
    var terminalMenu by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    val posixSlot = t.configDir != null && t.platform == com.dpsmpx.dpai.execution.target.TargetPlatform.POSIX
    // Проба ждёт такта с SSH — секунды: отклик сразу, повтор не встаёт в очередь, итог — словами (A-6).
    val login = "вход ${t.executor.title}"
    val probing = lines?.firstOrNull()?.name == login && lines.firstOrNull()?.detail == PROBING
    fun check() {
        onChecks(listOf(CheckLine("проверка", "идёт…", Tone.NEUTRAL)))
        scope.launch {
            onChecks(
                withContext(Dispatchers.IO) {
                    targetDoctor(context, controller, t)
                },
            )
        }
    }
    fun probe() {
        onChecks(listOf(CheckLine(login, PROBING, Tone.NEUTRAL)))
        scope.launch {
            onChecks(withContext(Dispatchers.IO) { targetLoginDiagnostics(model, t, login) })
        }
    }
    fun checkBuild() {
        if (buildChecking) return
        buildChecking = true
        onChecks(listOf(CheckLine("APK-среда", "проверяю Java, компилятор, Git, AAPT2 и Android SDK через SSH…", Tone.NEUTRAL)))
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { controller.sshBuildDoctor(t) }
                onChecks(TargetScreens.buildDoctor(result))
            } finally { buildChecking = false }
        }
    }
    LaunchedEffect(checkNow) {
        if (checkNow) {
            onChecked()
            check()
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(t.label, style = MaterialTheme.typography.titleSmall)
            val place = if (t.inApp) "Alpine в приложении" else "${t.user}@${t.host}:${t.port}"
            val slot = t.configDir?.let { "${t.executor.title} · $it" } ?: "без слота — только проверка агента"
            Text("$place · ${Words.targetType(t.type.name)} · $slot", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            // Чем занят слот (D-56): идущие задачи с проектом; нет — свободен.
            if (t.configDir != null) Text(if (busy.isEmpty()) "Сейчас: свободен" else "Сейчас: " + busy.joinToString("; "), style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = ::check) { Text("Проверить") }
                if (!t.inApp && t.platform == com.dpsmpx.dpai.execution.target.TargetPlatform.POSIX)
                    TextButton(enabled = !buildChecking, onClick = ::checkBuild) { Text(if (buildChecking) "APK-среда…" else "APK-среда") }
                // Свой терминал (D-71): оболочка target или интерактивный исполнитель слота (вход, /usage).
                Box {
                    TextButton(onClick = { if (posixSlot) terminalMenu = true else TerminalActivity.start(context, t.id.value) }) { Text(if (posixSlot) "Терминал ▾" else "Терминал") }
                    androidx.compose.material3.DropdownMenu(expanded = terminalMenu, onDismissRequest = { terminalMenu = false }) {
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Оболочка") }, onClick = { terminalMenu = false; TerminalActivity.start(context, t.id.value) })
                        androidx.compose.material3.DropdownMenuItem(text = { Text("${t.executor.title} в терминале") }, onClick = { terminalMenu = false; TerminalActivity.start(context, t.id.value, claude = true) })
                        // Вход Codex и Gemini — своей командой (D-100): код устройства или ссылка без браузера здесь.
                        if (t.executor != com.dpsmpx.dpai.core.ids.Executor.CLAUDE) {
                            androidx.compose.material3.DropdownMenuItem(text = { Text("Войти в ${t.executor.title}") }, onClick = { terminalMenu = false; TerminalActivity.start(context, t.id.value, login = true) })
                        }
                    }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                Box {
                    androidx.compose.material3.IconButton(onClick = { more = true }, modifier = Modifier.semantics { contentDescription = "Ещё действия: ${t.label}" }) { Text("⋮", style = MaterialTheme.typography.titleMedium) }
                    androidx.compose.material3.DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                        // «Проверить вход» — проверяет, а не входит; входят «Терминал ▾» (AI:A-11, терминал:A-16).
                        if (t.configDir != null) {
                            androidx.compose.material3.DropdownMenuItem(enabled = !probing, text = { Text(if (probing) "Проверяю вход…" else "Проверить вход") }, onClick = { more = false; probe() })
                        }
                        // Проект — у любого target: ход Claude может идти на другом, со своим входом (D-50); и «в приложении» (D-75, шаг 5).
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Проект…") }, onClick = { more = false; onProject() })
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Имя…") }, onClick = { more = false; onRename() })
                        androidx.compose.material3.DropdownMenuItem(text = { Text("Удалить…", color = MaterialTheme.colorScheme.error) }, onClick = { more = false; onRemove() })
                    }
                }
            }
            lines?.forEach { c -> TargetCheckRow(c) }
            val posix = t.platform == com.dpsmpx.dpai.execution.target.TargetPlatform.POSIX
            if (t.configDir != null || posix || !t.inApp) {
                Text(
                    if (settings) "Настройки target ▾" else "Настройки target ▸",
                    Modifier.fillMaxWidth().clickable { settings = !settings }.padding(vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
                if (settings) {
                    if (!t.inApp) TextButton(onClick = { sharedVerify = true }) { Text("Общие инструменты DP-Verify…") }
                    if (!t.inApp && posix) TextButton(onClick = { runnerTrust = true }) { Text("Доверие контроллеру CLI…") }
                    if (t.configDir != null) {
                        TargetSwitches(model, t)
                        UsageAutoSwitch(model, t)
                        SessionsRow(controller, t)
                    }
                    if (posix) TmuxSwitch(controller, t)
                }
            }
        }
    }
    if (sharedVerify) RemoteSharedVerifyDialog(controller, t) { sharedVerify = false }
    if (runnerTrust) ControllerTrustDialog(controller, t) { runnerTrust = false }
}

/** Строка входа в «Linux в приложении» (AI:A-3): среда — своим экраном. */
@Composable
private fun LinuxEntry(onOpen: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    // null — ещё читается (AI:A-16): метка установки — файл на диске.
    val installed = rememberRead(Unit, initial = null as Boolean?) { com.dpsmpx.dpai.android.linux.LinuxSetup.environment(context).installed() != null }
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Linux в приложении", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text((when (installed) { true -> "установлен"; false -> "не установлен"; null -> "…" }) + " ▸", style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * Рабочие проекты (D-50; `DPmetaApp:D-147`, D-179): где репозиторий, кто ходит, какая
 * проверка. Работают все одновременно, места на target общие; экраны показывают
 * выбранный — «Показывать». Убрать — окном (AI:A-4) и только без идущих сессий.
 */
@Composable
private fun ProjectsCard(controller: Controller, model: DemoModel, targets: List<TargetEntry>, projects: com.dpsmpx.dpai.ui.Projects, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<ProjectEntry?>(null) }
    var editingChecks by remember { mutableStateOf<ProjectEntry?>(null) }
    var editingEconomy by remember { mutableStateOf<ProjectEntry?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Рабочие проекты", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                // Новый проект мастером — без GitHub (DPmetaApp:D-150).
                TextButton(onClick = { NewProjectRequests.request() }) { Text("Новый…") }
            }
            if (projects.projects.isEmpty()) {
                Text("Нет: задачи идут в каталоге агента, без Git и проверки. Задайте у target с репозиторием: ⋮ → «Проект…».", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("Работают все сразу; места на target общие. Экраны показывают выбранный. Ещё проект — у target с репозиторием: ⋮ → «Проект…».", style = MaterialTheme.typography.bodySmall)
            }
            val current = projects.current
            for (p in projects.projects) {
                val place = targets.firstOrNull { it.id == p.target }?.label ?: "target удалён"
                val name = p.root.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifEmpty { p.root }
                Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(if (p == current) "● $name — показывается" else name, style = MaterialTheme.typography.titleSmall)
                    Text("$place: репозиторий ${p.root}; деревья ${p.worktreeRoot}; ветка ${p.integrationBranch}", style = MaterialTheme.typography.bodySmall)
                    p.claude?.let { c ->
                        val on = targets.firstOrNull { it.id == c.target }?.label ?: "target удалён"
                        Text("Claude — на $on (вход его слота), дерево — по SSH ключом ${c.identityFile}", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(p.checks.firstOrNull()?.let { "проверка: ${it.command.joinToString(" ")}" } ?: "без проверки", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { editingChecks = p }) {
                        Text(androidx.compose.ui.res.stringResource(R.string.verification_task_profile))
                    }
                    TextButton(onClick = { editingEconomy = p }) {
                        Text(androidx.compose.ui.res.stringResource(R.string.task_economy_title))
                    }
                    Row {
                        if (p != current) TextButton(onClick = {
                            scope.launch {
                                when (val r = withContext(Dispatchers.IO) { controller.selectProject(p.project) }) {
                                    is Outcome.Success -> { failed = null; onChanged() }
                                    is Outcome.Failure -> failed = "Не выбран: ${r.errors.first().message}"
                                }
                            }
                        }) { Text("Показывать") }
                        TextButton(onClick = { asking = p }) { Text("Убрать проект…") }
                    }
                }
            }
            failed?.let { DiagnosticText(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        }
    }
    editingChecks?.let { p ->
        VerificationProfileDialog(model, p, dismiss = { editingChecks = null }, saved = { editingChecks = null; onChanged() })
    }
    editingEconomy?.let { p ->
        TaskEconomyDialog(model, p, dismiss = { editingEconomy = null }, saved = { editingEconomy = null; onChanged() })
    }
    asking?.let { p ->
        ConfirmDialog(
            "Убрать проект?",
            "Проект уйдёт из рабочих: его задачи остановятся. Поля проекта — репозиторий, деревья, ветку, проверки — придётся вводить заново. С идущими сессиями убрать нельзя.",
            "Убрать",
            onConfirm = {
                asking = null
                scope.launch {
                    when (val r = withContext(Dispatchers.IO) { model.removeProject(p.project) }) {
                        is Outcome.Success -> { failed = null; onChanged() }
                        is Outcome.Failure -> failed = "Не убран: ${r.errors.first().message}"
                    }
                }
            },
            onDismiss = { asking = null },
        )
    }
}

/**
 * Контур (D-42, п. 6): общий предел одновременных сессий — сверх
 * предела каждого target; выше него новые задачи ждут.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ControlCard(model: DemoModel) {
    val scope = rememberCoroutineScope()
    var limit by remember { mutableStateOf(model.control()?.maxSessions) }
    var auto by remember { mutableStateOf(model.control()?.autoExecutorSwitch == true) }
    var live by remember { mutableStateOf(model.control() != null) }
    var note by remember { mutableStateOf<String?>(null) }
    Poll(periodMs = 3000) {
        val c = withContext(Dispatchers.IO) { model.control() }
        live = c != null
        limit = c?.maxSessions
        auto = c?.autoExecutorSwitch == true
    }
    if (!live) return
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Контур", style = MaterialTheme.typography.titleMedium)
            Text("Сессий одновременно: ${limit ?: "без общего предела"}", style = MaterialTheme.typography.bodySmall)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (v in listOf<Int?>(null, 1, 2, 4, 8)) {
                    androidx.compose.material3.FilterChip(selected = limit == v, onClick = {
                        scope.launch {
                            note = when (val r = withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.SetSessionLimit(v)) }) {
                                is com.dpsmpx.dpai.core.result.Outcome.Success -> null.also { limit = v }
                                is com.dpsmpx.dpai.core.result.Outcome.Failure -> "Не принято: ${r.diagnostics.first().message}"
                            }
                        }
                    }, label = { Text(v?.toString() ?: "∞") })
                }
            }
            // Переход у предела (D-165, изменяет D-100): по умолчанию — предложение у задачи, сама задача не уходит.
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.Switch(auto, { on ->
                    scope.launch {
                        note = when (val r = withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.SetExecutorSwitch(on)) }) {
                            is com.dpsmpx.dpai.core.result.Outcome.Success -> null.also { auto = on }
                            is com.dpsmpx.dpai.core.result.Outcome.Failure -> "Не принято: ${r.diagnostics.first().message}"
                        }
                    }
                })
                Text("Передавать задачи у предела другому ИИ автоматически", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
            Text(if (auto) "У предела всех слотов задача сама уходит к Codex или Gemini (по кругу), с контекстом." else "У предела задача ждёт; передать её другому подключённому ИИ можно кнопкой у задачи.", style = MaterialTheme.typography.labelSmall)
            note?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

/**
 * Target и его слоты (D-42, п. 5): выключенный target новых сессий не
 * получает (идущие доигрывают); выключенный слот не арендуется, после
 * включения — проба входа.
 */
@Composable
private fun TargetSwitches(model: DemoModel, t: TargetEntry) {
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(model.control()?.let { t.id !in it.disabledTargets }) }
    var slots by remember { mutableStateOf(model.slotsOf(t.id)) }
    // Намерения (D-57): переключатель показывает желаемое, пока контур занят, и не откатывается.
    var tick by remember { mutableStateOf(0) }
    Poll(t.id, periodMs = 3000) {
        enabled = withContext(Dispatchers.IO) { model.control()?.let { t.id !in it.disabledTargets } }
        slots = withContext(Dispatchers.IO) { model.slotsOf(t.id) }
        tick++
    }
    val on = enabled ?: return
    val wantTarget = remember(tick, on) { model.desired(com.dpsmpx.dpai.orchestrator.commands.Command.SetTargetEnabled(t.id, on)) as? com.dpsmpx.dpai.orchestrator.commands.Command.SetTargetEnabled }
    SwitchRow(wantTarget?.enabled ?: on, onChange = { v ->
        scope.launch {
            withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.SetTargetEnabled(t.id, v)) }
            tick++
        }
    }) {
        Text("Принимает новые задачи" + if (wantTarget != null) " · применится" else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
    for (slot in slots) {
        val want = remember(tick, slot) { model.desired(com.dpsmpx.dpai.orchestrator.commands.Command.SetSlotEnabled(slot.id, !slot.disabled)) as? com.dpsmpx.dpai.orchestrator.commands.Command.SetSlotEnabled }
        SwitchRow(want?.enabled ?: !slot.disabled, onChange = { v ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        model.command(com.dpsmpx.dpai.orchestrator.commands.Command.SetSlotEnabled(slot.id, v))
                        // Включённый слот — вход неизвестен: проба, а не «как было» (D-13).
                        if (v) model.probe(t.id)
                    }
                    tick++
                    slots = withContext(Dispatchers.IO) { model.slotsOf(t.id) }
                }
        }) {
            Text("слот ${slot.configDir.substringAfterLast('/')} · ${Words.account(slot.state.name)}" + if (want != null) " · применится" else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        }
        model.refusal(com.dpsmpx.dpai.orchestrator.commands.Command.SetSlotEnabled(slot.id, true))?.let { Text("Не применено: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
    }
}

/**
 * Командная строка (D-47): `dpai` с ПК
 * через локальный проброс порта управляет контуром через канал на 127.0.0.1; код
 * сопряжения — здесь, на две минуты.
 */
@Composable
internal fun CliCard() {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var code by remember { mutableStateOf<String?>(null) }
    var until by remember { mutableStateOf<Long?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val undo = LocalUndo.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Командная строка dpai", style = MaterialTheme.typography.titleMedium)
            var running by remember { mutableStateOf(ControlServer.running) }
            var problem by remember { mutableStateOf(ControlServer.problem) }
            var pairingStatus by remember { mutableStateOf(ControlServer.pairing(context).status()) }
            Poll(periodMs = 2000) {
                running = ControlServer.running
                problem = ControlServer.problem
                pairingStatus = ControlServer.pairing(context).status()
            }
            Text(
                when {
                    running -> "Канал: 127.0.0.1:${ControlServer.PORT} — открыт"
                    problem != null -> "Канал не открылся: $problem"
                    else -> "Канал закрыт: он работает вместе со службой контроллера"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (running) androidx.compose.ui.graphics.Color.Unspecified else MaterialTheme.colorScheme.error,
            )
            if (!running) TextButton(onClick = { ControlServer.start(context) }) { Text("Открыть канал") }
            code?.let { c ->
                // Код — в своём окне с FLAG_SECURE (дубль D-86 аудита безопасности 1 ноября 2026): на главном
                // экране он попадал в превью «недавних» и в снимки; остальные экраны снимать можно (§5.8).
                AlertDialog(
                    onDismissRequest = { code = null },
                    properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
                    title = { Text("Код сопряжения dpai") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(c, style = MaterialTheme.typography.headlineMedium)
                            Text("На ПК: dpai control pair $c — код действует 2 минуты", style = MaterialTheme.typography.bodySmall)
                            if (pairingStatus.refusals > 0) {
                                Text("Отклонено попыток: ${pairingStatus.refusals}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (pairingStatus.retryAfterMillis > 0) {
                                Text("Повторите через ${(pairingStatus.retryAfterMillis + 999) / 1000} с; код сохраняется", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    },
                    confirmButton = { TextButton(onClick = { code = null }) { Text("Готово") } },
                )
            }
            Row {
                TextButton(onClick = {
                    val (c, u) = ControlServer.pairing(context).newCode()
                    code = c
                    until = u.epochMillis
                    note = null
                }) { Text("Показать код") }
                // Окном (AI:A-4): после отзыва каждый dpai нужно сопрячь заново.
                var asking by remember { mutableStateOf(false) }
                TextButton(onClick = { asking = true }) { Text("Отозвать токен…") }
                if (asking) {
                    ConfirmDialog(
                        "Отозвать токен командной строки?",
                        "Все сопряжённые dpai перестанут управлять приложением; каждый нужно будет сопрячь заново новым кодом.",
                        "Отозвать",
                        onConfirm = {
                            asking = false
                            ControlServer.pairing(context).revoke()
                            code = null
                            undo.tell("Токен отозван: dpai нужно сопрячь заново") { note = it }
                        },
                        onDismiss = { asking = false },
                    )
                }
            }
            note?.let { DiagnosticText(it, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

/** Автообновление лимитов слота: включили — `/usage` сразу, дальше раз в минуту в фоне ([UsageAuto]). */
@Composable
private fun UsageAutoSwitch(model: DemoModel, t: TargetEntry) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var on by remember { mutableStateOf(t.id in UsageAuto.enabled(context)) }
    SwitchRow(on, onChange = { v ->
        on = v
        UsageAuto.set(context, t.id, v)
        if (v) scope.launch { withContext(Dispatchers.IO) { model.refreshUsage(setOf(t.id)) } }
    }) {
        // У target — фон (службой, без открытой сводки); на сводке — когда обновлено (AI:A-26).
        Text("Обновлять лимиты в фоне", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * «Держать сессию в tmux» (D-111): вкладка терминала — в `tmux new -A` на
 * target; после обрыва связи или перезапуска приложения — та же сессия.
 * По умолчанию включено; `tmux` на target ставит человек.
 */
@Composable
private fun TmuxSwitch(controller: Controller, t: TargetEntry) {
    val scope = rememberCoroutineScope()
    var on by remember(t.id) { mutableStateOf(t.tmux) }
    var note by remember(t.id) { mutableStateOf<String?>(null) }
    // Запись — по одной: второе касание до конца первой записи не обгонит её на диске.
    var saving by remember(t.id) { mutableStateOf(false) }
    SwitchRow(on, onChange = { v ->
        if (saving) return@SwitchRow
        saving = true
        on = v
        scope.launch {
            when (val r = withContext(Dispatchers.IO) { controller.setTmux(t, v) }) {
                is Outcome.Success -> note = null
                is Outcome.Failure -> {
                    on = !v
                    note = "Не сохранено: ${r.diagnostics.first().message}"
                }
            }
            saving = false
        }
    }) {
        Column(Modifier.weight(1f)) {
            Text("Держать сессию в tmux", style = MaterialTheme.typography.bodySmall)
            Text("После обрыва связи вкладка вернётся в ту же сессию; нужен tmux на target", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    note?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
}

/**
 * Мест для сессий ИИ на target (`DPmetaApp:D-148`): 1…4, общие для рабочих проектов.
 * Уменьшение не останавливает идущие сессии — новые ждут.
 */
@Composable
private fun SessionsRow(controller: Controller, t: TargetEntry) {
    val scope = rememberCoroutineScope()
    var n by remember(t.id) { mutableStateOf(t.sessions) }
    var note by remember(t.id) { mutableStateOf<String?>(null) }
    var saving by remember(t.id) { mutableStateOf(false) }
    Text("Мест для сессий ИИ — общие для всех рабочих проектов", style = MaterialTheme.typography.bodySmall)
    Row {
        for (k in com.dpsmpx.dpai.ui.TargetForm.SESSIONS) {
            androidx.compose.material3.FilterChip(selected = n == k, enabled = !saving, onClick = {
                if (k == n) return@FilterChip
                val before = n
                saving = true
                n = k
                scope.launch {
                    when (val r = withContext(Dispatchers.IO) { controller.setSessions(t, k) }) {
                        is Outcome.Success -> note = if (k < before) "Идущие сессии доиграют; новые — когда занятых станет меньше $k" else null
                        is Outcome.Failure -> { n = before; note = "Не сохранено: ${r.diagnostics.first().message}" }
                    }
                    saving = false
                }
            }, label = { Text("$k") }, modifier = Modifier.padding(end = 4.dp))
        }
    }
    note?.let { DiagnosticText(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

private const val PROBING = "проверяю вход…"

package com.dpsmpx.dpmeta.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.StudioBar
import com.dpsmpx.dpai.chatui.StudioDrawerItem
import com.dpsmpx.dpai.chatui.StudioDrawerSheet
import com.dpsmpx.dpmeta.app.R
import com.dpsmpx.dpmeta.app.screens.ProjectDirectory
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.app.screens.Screens.DevTab
import com.dpsmpx.dpmeta.app.screens.Screens.Section
import com.dpsmpx.dpmeta.app.screens.Stats
import com.dpsmpx.dpmeta.github.GitHub
import kotlinx.coroutines.launch

/** Значки пунктов левой панели (D-73, D-112): свои векторные рисунки. */
private val Screens.Entry.icon: Int get() = when (this) {
    Screens.Entry.SUMMARY -> R.drawable.ic_pult_summary
    Screens.Entry.PROJECTS -> R.drawable.ic_pult_dev
    Screens.Entry.IDE -> R.drawable.ic_pult_ide
    Screens.Entry.AI -> R.drawable.ic_pult_ai
    Screens.Entry.SETTINGS -> R.drawable.ic_pult_more
    Screens.Entry.HELP -> R.drawable.ic_pult_help
}

/** Широкий экран (UX-24): от этой ширины — две панели «проекты | карточка». */
private val WIDE = 600.dp

/** Предел ширины содержимого: строки на планшете и в альбомной ориентации не растягиваются во всю ширину. */
private val CONTENT_MAX = 640.dp

/** Предел ширины двух панелей. */
private val TWO_PANE_MAX = 1100.dp

typealias AskProfileDialog = @Composable (onCreated: (profile: String, model: String) -> Unit, onDismiss: () -> Unit) -> Unit

/**
 * [onAi] — пункт «AI» левой панели (D-53, D-112): открывает окно подсистемы
 * (`true` — на «Запросах», D-76); [onIde] — пункт «IDE» (окно «AI» на «Файлах»);
 * `null` — пункта нет.
 */
@Composable
fun PultApp(
    view: PultView,
    loader: Loader,
    onSync: () -> Unit,
    onSaveToken: (String) -> Unit,
    onForgetToken: () -> Unit,
    onAi: ((requests: Boolean) -> Unit)? = null,
    onIde: (() -> Unit)? = null,
    /**
     * Документ настроек приложения (D-112) — от оболочки: в нём блок пульта — слотом.
     * `null` — настройки пульта своим экраном (сборка без оболочки).
     */
    settingsDocument: (@Composable (query: String, projects: @Composable () -> Unit, about: @Composable () -> Unit) -> Unit)? = null,
    askProfileDialog: AskProfileDialog? = null,
    /** Раздел с левой панели окна «AI» (D-112): перейти и сбросить [onGoTo]. */
    goTo: com.dpsmpx.dpai.ui.AppSection? = null,
    /** «Открыть PR» из уведомления (D-152): проект и номер — карточка PR; [onPullOpened] — сбросить. */
    openPull: Pair<String, Int>? = null,
    onPullOpened: () -> Unit = {},
    openWorkspaceCard: String? = null,
    onWorkspaceCardOpened: () -> Unit = {},
    /** «Ответ готов» из уведомления (F-58; D-161): открыть чат «Спросить Claude»; [onAskOpened] — сбросить. */
    openAsk: Boolean = false,
    onAskOpened: () -> Unit = {},
    openCommands: Boolean = false,
    onCommandsOpened: () -> Unit = {},
    onGoTo: () -> Unit = {},
    onExport: ((json: Boolean, period: Stats.Period, share: Boolean) -> Unit)? = null,
    /** «Клоны…» в настройках (D-70). */
    onClones: () -> Unit = {},
    /** «Проекты пульта…» (D-176). */
    onProjects: () -> Unit = {},
    /** Итог окна проектов: отмеченные по порядку или `null` — «Позже» / «Отмена». */
    onProjectsChosen: (List<String>?) -> Unit = {},
    /** «Отменить» клоны идущей синхронизации (UX-10). */
    onCancelSync: () -> Unit = {},
    /** Удалить не отмеченный клон (UX-11) — после вопроса. */
    onDeleteClone: (String) -> Unit = {},
    /** Пояс показа выбран (UX-22): минуты от UTC. */
    onZone: (Int) -> Unit = {},
    /** Интервал фонового обновления выбран (D-149): минуты, 0 — выключено. */
    onBackground: (Int) -> Unit = {},
    /** Итог окна клонов: отмеченные или `null` — «Позже» / «Отмена». */
    onClonesChosen: (Set<String>?) -> Unit = {},
    /** Мастер нового проекта (D-150); `null` — подсистемы «AI» нет. */
    onNewProject: (() -> Unit)? = null,
    /** Открыть рабочий проект в IDE (D-150). */
    onOpenProject: (String) -> Unit = {},
    /** Окно знакомства закрыто — больше само не открывается (D-150). */
    onIntroSeen: () -> Unit = {},
    /** Linux приложения в «Настройках AI»; `null` — подсистемы нет. */
    onLinux: (() -> Unit)? = null,
) {
    // Пункт и стеки — rememberSaveable: поворот, тема и шрифт больше не сбрасывают место (UX-3).
    val context = LocalContext.current.applicationContext
    val aiNotices by com.dpsmpx.dpmeta.app.data.PultAlerts.aiEvents.collectAsState()
    LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.dpsmpx.dpmeta.app.data.PultAlerts.refreshAi(context) } }
    val shownFeed = remember(view.feed, aiNotices) { (view.feed + com.dpsmpx.dpmeta.app.screens.AiNotices.feed(aiNotices)).sortedByDescending { it.at.epochMillis } }
    var tab by rememberSaveable { mutableStateOf(if (view.hasToken) Section.SUMMARY else Section.DEV) }
    var devTab by rememberSaveable { mutableStateOf(DevTab.PROJECTS) }
    var pullFilter by rememberSaveable { mutableStateOf(Screens.PullFilter.WAITING) }
    var pullProject by rememberSaveable { mutableStateOf<String?>(null) }
    val stacks = rememberSaveable(saver = StacksSaver) { mutableStateMapOf() }
    // Поиск документа настроек по ссылке из справки («Настройки → тема»); пункт панели открывает его пустым.
    var settingsQuery by rememberSaveable { mutableStateOf("") }
    var introOpen by rememberSaveable { mutableStateOf(false) }
    var publishing by remember { mutableStateOf<Screens.LocalProject?>(null) }
    LaunchedEffect(goTo) {
        val to = goTo ?: return@LaunchedEffect
        tab = when (to) {
            com.dpsmpx.dpai.ui.AppSection.SUMMARY -> Section.SUMMARY
            com.dpsmpx.dpai.ui.AppSection.PROJECTS -> Section.DEV
            com.dpsmpx.dpai.ui.AppSection.SETTINGS -> Section.MORE
            com.dpsmpx.dpai.ui.AppSection.HELP -> Section.HELP
        }
        onGoTo()
    }
    LaunchedEffect(openPull) {
        val (project, number) = openPull ?: return@LaunchedEffect
        tab = Section.DEV
        devTab = DevTab.PULLS
        stacks[Section.DEV] = listOf(Nav.Pull(project, number))
        onPullOpened()
    }
    LaunchedEffect(openWorkspaceCard) {
        val id = openWorkspaceCard ?: return@LaunchedEffect
        tab = Section.DEV
        devTab = DevTab.PROJECTS
        stacks[Section.DEV] = listOf(Nav.WorkspaceCard(id))
        onWorkspaceCardOpened()
    }
    LaunchedEffect(openAsk) {
        if (!openAsk) return@LaunchedEffect
        tab = Section.MORE
        stacks[Section.MORE] = listOf(Nav.Ask(null, null))
        onAskOpened()
    }
    LaunchedEffect(openCommands) {
        if (!openCommands) return@LaunchedEffect
        tab = Section.MORE
        stacks[Section.MORE] = listOf(Nav.Commands)
        onCommandsOpened()
    }
    val stack = stacks[tab].orEmpty()
    val open: (Nav) -> Unit = { stacks[tab] = stacks[tab].orEmpty() + it }
    val back: () -> Unit = { stacks[tab]?.takeIf { it.isNotEmpty() }?.let { stacks[tab] = it.dropLast(1) } }
    // Системный «назад» — шаг вверх по стеку пункта, а не выход из приложения (UX-2).
    BackHandler(enabled = stack.isNotEmpty(), onBack = back)
    // Итог синхронизации — снэкбаром один раз (UX-6): «Обновлено», ошибки и отказ — с переходом к причине.
    val snack = remember { SnackbarHostState() }
    // Номер итога живёт в окне, а не в сохранённом состоянии: новое окно (смерть процесса) начинает с 0 и
    // не показывает «Обновлено» без синхронизации (проверка PR #172).
    var shownSync by remember { mutableIntStateOf(view.syncEnded) }
    val reportAction = androidx.compose.ui.res.stringResource(R.string.pult_sync_report_short)
    LaunchedEffect(view.syncEnded) {
        if (view.syncEnded <= shownSync) return@LaunchedEffect
        shownSync = view.syncEnded
        val errors = view.state?.projects?.sumOf { it.errors.size } ?: 0
        val text = when {
            view.syncEnd == SyncEnd.FAILED -> "Синхронизация завершилась ошибкой"
            view.syncEnd == SyncEnd.REFUSED -> view.status.ifEmpty { "Не обновилось" }
            errors > 0 -> "Обновлено · ошибок источников $errors"
            else -> "Обновлено"
        }
        val r = snack.showSnackbar(text, actionLabel = reportAction, withDismissAction = true, duration = SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) open(Nav.SyncReport())
    }
    val drawer = androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Левая выдвижная панель (D-112): разделы пульта и входы в окно «AI»; «назад» сначала закрывает её.
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    androidx.compose.material3.ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            StudioDrawerSheet {
                // Порядок — Screens.panelItems: тот же, что сверяет тест панели.
                for (e in Screens.panelItems(ai = onAi != null)) {
                    val section = e.section
                    StudioDrawerItem(e.title, e.icon, section != null && tab == section) {
                        scope.launch { drawer.close() }
                        when {
                            section != null -> {
                                if (section == Section.MORE) settingsQuery = ""
                                if (tab == section) stacks[section] = emptyList() else tab = section
                            }
                            e == Screens.Entry.IDE -> onIde?.invoke()
                            else -> onAi?.invoke(false)
                        }
                    }
                }
            }
        },
    ) {
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            if (stack.lastOrNull() !is Nav.Ask) {
            // Вкладки раздела — в верхней панели вместо заголовка (D-113): места под список больше.
            val tabs: (@Composable () -> Unit)? = if (tab == Section.DEV) { { DevTabs(devTab) { devTab = it } } } else null
            Header(tab.title, view, onSync, onCancelSync, onMenu = { scope.launch { drawer.open() } }, tabs = tabs,
                onReport = if (stack.lastOrNull() is Nav.SyncReport) null else { { open(Nav.SyncReport()) } })
            }
        },
    ) { inner ->
        // Широкий экран (UX-24): содержимое — не шире CONTENT_MAX по центру, вырез сбоку — отступом;
        // от WIDE — список проектов и карточка двумя панелями.
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.padding(inner).fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
            contentAlignment = androidx.compose.ui.Alignment.TopCenter,
        ) {
        val s = view.state
        val top = stack.lastOrNull()
        val directory = remember(s, view.projectRepositories, view.local) {
            ProjectDirectory.assemble(view.projectRepositories, s?.let(Screens::projects).orEmpty().flatMap { it.rows }, view.local.orEmpty())
        }
        val project = when (top) {
            is Nav.Card -> directory.firstOrNull { it.remoteName == top.project }
            is Nav.WorkspaceCard -> directory.firstOrNull { row -> row.workspaces.any { it.id == top.id } }
            else -> null
        }
        fun route(row: ProjectDirectory.Entry): Nav =
            row.remoteName?.let { Nav.Card(it) } ?: Nav.WorkspaceCard(row.workspaces.single().id)
        val projectRoute = top is Nav.Card || top is Nav.WorkspaceCard
        val twoPane = maxWidth >= WIDE && tab == Section.DEV && devTab == DevTab.PROJECTS && (top == null || projectRoute)
        val showProject: @Composable () -> Unit = {
            if (project != null) {
                val snapshot = remember(s, project.remoteName, view.zone) {
                    project.remoteName?.let { name -> s?.let { Screens.card(it, name) } }
                }
                CardScreen(project, snapshot, view.studio, loader, back, open, onOpenProject) { publishing = it }
            } else if (projectRoute) {
                TextButton(onClick = back) { Text(androidx.compose.ui.res.stringResource(R.string.pult_sync_report_back)) }
                if (view.loading || (top is Nav.WorkspaceCard && view.local == null)) CircularProgressIndicator()
                else Text(androidx.compose.ui.res.stringResource(R.string.pult_project_unavailable), style = MaterialTheme.typography.bodySmall)
            }
        }
        val showDirectory: @Composable ((ProjectDirectory.Entry) -> Unit) -> Unit = { onProject ->
            ProjectList(directory, view, project?.key, onNewProject, onProjects, onProject) {
                settingsQuery = "токен"
                tab = Section.MORE
            }
        }
        Column(Modifier.widthIn(max = if (twoPane) TWO_PANE_MAX else CONTENT_MAX).fillMaxSize().padding(Tokens.gap)) {
            when {
                twoPane -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    Column(Modifier.weight(2f).fillMaxSize()) {
                        showDirectory { stacks[tab] = listOf(route(it)) }
                    }
                    Column(Modifier.weight(3f).fillMaxSize()) {
                        if (projectRoute) showProject()
                        else Text(androidx.compose.ui.res.stringResource(R.string.pult_project_choose), style = MaterialTheme.typography.bodySmall)
                    }
                }
                projectRoute -> showProject()
                top is Nav.Dir -> DirScreen(top, loader, back, open)
                top is Nav.Doc -> DocScreen(top, view.names, loader, back, open)
                top is Nav.Feed -> FeedScreen(shownFeed, s?.projects?.map { it.name }.orEmpty(), back, onAi = onAi?.let { action -> { action(false) } }) { open(Nav.Card(it)) }
                top is Nav.Pull -> {
                    val checks = remember(s, top) { s?.let { Screens.card(it, top.project) }?.pulls?.firstOrNull { it.number == top.number.toLong() }?.checks }
                    PullScreen(top.project, top.number, checks, loader, back)
                }
                top is Nav.Journal -> JournalScreen(loader, back)
                top is Nav.SyncReport -> SyncReportScreen(view, loader, back, top.project)
                top is Nav.Edit -> EditScreen(top.project, top.path, loader, back)
                top is Nav.Brief -> BriefScreen(top, loader, back)
                top is Nav.Ask -> {
                    val projects = remember(view.names) { view.names.values.distinct().sortedBy { it.lowercase() } }
                    AskScreen(top, s != null, projects, loader, askProfileDialog, back)
                }
                top is Nav.Commands -> CommandsScreen(loader, back)
                top is Nav.Branch -> {
                    val pulls = remember(s, top) { s?.let { Screens.card(it, top.project) }?.pulls?.filter { it.head == top.name }?.map { it.number }.orEmpty() }
                    BranchScreen(top.project, top.name, pulls, loader, back)
                }
                tab == Section.MORE -> {
                    val pultSettings: @Composable (Boolean) -> Unit = { scroll ->
                        Settings(view, onSync, onSaveToken, onForgetToken, onClones, onZone,
                            onProjects = onProjects, onJournal = { open(Nav.Journal) }, onAsk = { open(Nav.Ask(null, null)) },
                            onCommands = { open(Nav.Commands) }, onExport = onExport, scroll = scroll,
                            onFeed = { open(Nav.Feed) }, onBackground = onBackground)
                    }
                    if (settingsDocument != null) settingsDocument(settingsQuery, { pultSettings(false) }, { AboutPane(view) })
                    else pultSettings(true)
                }
                // Справка — и без токена и среза (D-112): с неё начинают.
                tab == Section.HELP -> HelpScreen { url ->
                    // Ссылки справки внутрь приложения: app:summary, app:projects, app:ide, app:ai, app:settings?q=…
                    when (HelpLinks.section(url)) {
                        HelpLinks.SUMMARY -> tab = Section.SUMMARY
                        HelpLinks.PROJECTS -> { tab = Section.DEV; devTab = DevTab.PROJECTS }
                        HelpLinks.IDE -> onIde?.invoke()
                        HelpLinks.AI -> onAi?.invoke(false)
                        HelpLinks.SETTINGS -> { settingsQuery = HelpLinks.query(url); tab = Section.MORE }
                        HelpLinks.INTRO -> introOpen = true
                        HelpLinks.NEW_PROJECT -> onNewProject?.invoke()
                    }
                }
                tab == Section.DEV && devTab == DevTab.PROJECTS -> showDirectory { open(route(it)) }
                s == null && view.loading -> Text("Читаю срез…", style = MaterialTheme.typography.bodySmall)
                // Пустое состояние ведёт дальше (UX-11): кнопкой, а не словами «где-то в настройках».
                // Без GitHub — проекты на устройстве (D-150): токен нужен только карточкам GitHub, клонам и PR.
                s == null -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    if (view.hasToken) {
                        Text("Среза GitHub ещё нет.")
                        Button(onClick = onSync, enabled = !view.busy) { Text("Обновить") }
                    } else {
                        Text(
                            if (view.local != null) "GitHub — по желанию: токен (только чтение) нужен для карточек репозиториев, клонов и PR."
                            else "Нужен токен GitHub — только для чтения.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedButton(onClick = { tab = Section.MORE }) { Text("Подключить GitHub") }
                    }
                }
                tab == Section.SUMMARY -> Summary(
                    remember(s, view.zone, view.me, view.ai) { Screens.summary(s, view.me, view.ai) }, view.copy(feed = shownFeed), onSync, onAi,
                    onTile = { g ->
                        when (g) {
                            Screens.Goes.PROJECTS -> { tab = Section.DEV; devTab = DevTab.PROJECTS }
                            // Плитка считает все открытые PR (`repo.pr.open`) — и список открывается на «Все».
                            Screens.Goes.PULLS -> { tab = Section.DEV; devTab = DevTab.PULLS; pullFilter = Screens.PullFilter.WAITING; pullProject = null }
                            Screens.Goes.WAITING -> { tab = Section.DEV; devTab = DevTab.WAITING }
                            Screens.Goes.SYNC -> tab = Section.MORE
                        }
                    },
                    onProject = { open(Nav.Card(it)) },
                ) { open(Nav.Feed) }
                tab == Section.DEV -> Column(Modifier.fillMaxSize()) {
                    when (devTab) {
                        DevTab.PROJECTS -> showDirectory { open(route(it)) }
                        DevTab.PULLS -> Pulls(remember(s) { Screens.pulls(s) }, s.asOf, pullFilter, pullProject, { pullFilter = it }, { pullProject = it }) { r -> open(Nav.Pull(r.project, r.number.toInt())) }
                        DevTab.WAITING -> WaitingList(remember(s, view.me, view.ai) { Screens.waiting(s, view.me, view.ai) }, view.me, loader, onAi, open)
                    }
                }
            }
        }
        }
    }
    }
    view.clonePrompt?.let { ClonesDialog(it, onClonesChosen, onDeleteClone, busy = view.busy) }
    view.projectsPrompt?.let { ProjectsDialog(it, onProjectsChosen) }
    publishing?.let { p ->
        PublishDialog(p, view.hasToken, loader, onToken = { publishing = null; settingsQuery = "токен"; tab = Section.MORE }) { publishing = null }
    }
    // Окно знакомства (D-150): само — при первом запуске, затем — из справки (app:intro).
    if (view.intro || introOpen) {
        val actions = buildMap<Intro.Action, () -> Unit> {
            onNewProject?.let { put(Intro.Action.NEW_PROJECT, it) }
            onLinux?.let { put(Intro.Action.LINUX, it) }
            put(Intro.Action.GITHUB) { settingsQuery = "токен"; tab = Section.MORE }
        }
        IntroDialog(actions) {
            introOpen = false
            if (view.intro) onIntroSeen()
        }
    }
}

/**
 * Заголовок каждого экрана пульта (D-73; ТЗ, §9): пункт, время среза или
 * «обновляется»; во время синхронизации — тонкая полоса хода под ним.
 */
@Composable
private fun Header(title: String, view: PultView, onSync: () -> Unit, onCancel: () -> Unit, onMenu: () -> Unit, tabs: (@Composable () -> Unit)? = null, onReport: (() -> Unit)? = null) {
    StudioBar {
        // Сверху — строка состояния, сбоку — вырез в альбомной ориентации (UX-24).
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                IconButton(onClick = onMenu) { Icon(painterResource(R.drawable.ic_pult_menu), contentDescription = "Разделы") }
                if (tabs != null) androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { tabs() }
                else Column(Modifier.weight(1f).padding(horizontal = Tokens.gap, vertical = 6.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    val asOf = view.state?.let { "срез ${Screens.time(it.asOf)}" }
                    Text(
                        when {
                            view.busy -> "Обновляется…" + (view.progress?.let { " · $it" } ?: asOf?.let { " · $it" } ?: "")
                            asOf != null -> asOf.replaceFirstChar { it.uppercase() }
                            else -> "Среза ещё нет"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                var actionsOpen by remember { mutableStateOf(false) }
                androidx.compose.foundation.layout.Box {
                    IconButton(onClick = { actionsOpen = true }) {
                        Icon(painterResource(R.drawable.ic_pult_more),
                            contentDescription = androidx.compose.ui.res.stringResource(R.string.pult_sync_report_title))
                    }
                    DropdownMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }) {
                        val cancellable = view.busy && (view.cancelling || view.progress?.startsWith("Клоны") == true)
                        DropdownMenuItem(
                            text = {
                                Text(androidx.compose.ui.res.stringResource(when {
                                    view.cancelling -> R.string.pult_sync_cancelling
                                    cancellable -> R.string.pult_sync_cancel
                                    else -> R.string.pult_sync_refresh
                                }))
                            },
                            leadingIcon = if (cancellable) null else ({
                                Icon(painterResource(R.drawable.ic_pult_refresh), contentDescription = null)
                            }),
                            enabled = if (cancellable) !view.cancelling else view.hasToken && !view.busy,
                            onClick = {
                                actionsOpen = false
                                if (cancellable) onCancel() else onSync()
                            },
                        )
                        onReport?.let { report ->
                            DropdownMenuItem(
                                text = { Text(androidx.compose.ui.res.stringResource(R.string.pult_sync_report_title)) },
                                onClick = { actionsOpen = false; report() },
                            )
                        }
                    }
                }
            }
            // Полоса — того же места и без синхронизации: заголовок не прыгает.
            if (view.busy) {
                // Счётчики клонов и источников приходят после их завершения; иначе объём неизвестен.
                val counts = remember(view.progress) { Regex("([0-9]+) из ([0-9]+)").find(view.progress.orEmpty())?.groupValues }
                val done = counts?.get(1)?.toIntOrNull()
                val total = counts?.get(2)?.toIntOrNull()
                if (done != null && total != null && total > 0 && done in 0..total) {
                    LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
            } else Spacer(Modifier.height(4.dp))
        }
    }
}

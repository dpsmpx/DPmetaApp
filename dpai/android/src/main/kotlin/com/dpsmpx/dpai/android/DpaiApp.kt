package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.chatui.StudioBar
import com.dpsmpx.dpai.chatui.StudioDrawerItem
import com.dpsmpx.dpai.chatui.StudioDrawerSheet
import androidx.compose.foundation.layout.widthIn
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.orchestrator.QueuedMessages
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import com.dpsmpx.dpai.ui.AI_SETTINGS_TITLE
import com.dpsmpx.dpai.ui.AiTab
import com.dpsmpx.dpai.ui.DashboardScreen
import com.dpsmpx.dpai.ui.RequestCard
import com.dpsmpx.dpai.ui.SessionScreen
import com.dpsmpx.dpai.ui.TaskBoard
import com.dpsmpx.dpai.ui.TaskCard
import com.dpsmpx.dpai.ui.Tone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Период шага демо и обновления экрана. */
private const val STEP_MS = 1000L

/** Экран сессии в переходе между экранами (вкладки — номера `AiTab`, от 0). */
private const val SESSION_SCREEN = -1

/** Номер экрана «Настроек AI» в переходах (D-112): не вкладка. */
private const val SETTINGS_SCREEN = -2

/** Как часто окно «AI» пересчитывает проверку приложения (DPmetaApp:D-123). */
private const val HEALTH_EVERY_MS = 60_000L

/** Период шага контроллера: каждый шаг — вызовы агентов по SSH. */
private const val LIVE_STEP_MS = 3000L

/** Пауза ввода перед поиском (ТЗ, §75): поиск — когда человек перестал печатать. */
private const val SEARCH_PAUSE_MS = 350L

/**
 * Приложение: сводка и доска задач, экран сессии по нажатию (ТЗ, §38–§41).
 * Шаг системы идёт вне главного потока; главный поток только рисует
 * готовый снимок — так 20+ сессий не тормозят кадр (критерий этапа 11).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DpaiApp(model: DemoModel, controller: Controller, incoming: Incoming = Incoming(), onIncoming: () -> Unit = {}) {
    var tab by rememberSaveable { mutableIntStateOf(AiTab.SUMMARY.ordinal) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedRequest by rememberSaveable { mutableStateOf<String?>(null) }
    var apiChatOpen by remember { mutableStateOf(false) }
    // «Настройки AI» — экран поверх вкладок (D-112): вход — значком в заголовке, выход — «←» и «Назад».
    var settings by rememberSaveable { mutableStateOf(false) }
    // Под-экран «Настроек AI» (инструкция, Linux, журнал) — здесь: «Журнал» у сбоя открывает именно журнал.
    var settingsSub by rememberSaveable { mutableStateOf<String?>(null) }
    var returnToSettingsDocument by rememberSaveable { mutableStateOf(false) }
    /** Открыть вкладку: экран сессии и «Настройки AI» закрываются. */
    fun openTab(t: AiTab) {
        tab = t.ordinal
        selectedId = null
        settings = false
        returnToSettingsDocument = false
    }
    // Последняя вкладка раздела AI — пункт «AI» левой панели возвращает к ней из IDE (DPmetaApp:D-112).
    var lastAi by rememberSaveable { mutableIntStateOf(AiTab.SUMMARY.ordinal) }
    if (tab != AiTab.FILES.ordinal && lastAi != tab) lastAi = tab
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    // Контроллер остановлен кнопкой «Остановить»: экран его не поднимает сам (D-39).
    var stopped by remember { mutableStateOf(false) }
    // Сбой контроллера (журнал не открылся, target недоступен при запуске): показать, а не упасть —
    // иначе приложение падало бы при каждом запуске и target нельзя было бы исправить.
    var failure by remember { mutableStateOf<String?>(null) }

    /** Журнал испорчен в середине (D-24): что именно — до решения человека контур не строится. */
    var corrupted by remember { mutableStateOf<String?>(null) }
    // Глобальный поиск (ТЗ, §75) и задача, открытая из него, — лист задачи поверх любой вкладки.
    var searching by rememberSaveable { mutableStateOf(false) }
    var foundTask by remember { mutableStateOf<com.dpsmpx.dpai.core.ids.TaskId?>(null) }
    val selected by rememberUpdatedState(selectedId)
    val scope = rememberCoroutineScope()

    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    val app = context.applicationContext as? DpaiApplication
    val appSettings = remember(app) { app?.sectionIntent(com.dpsmpx.dpai.ui.AppSection.SETTINGS) }
    fun openSettings() {
        if (appSettings != null) {
            context.startActivity(appSettings)
        } else {
            settings = true
            settingsSub = null
            selectedId = null
        }
    }
    fun backFromSettings() {
        if (settingsSub != null && appSettings == null) {
            settingsSub = null
        } else {
            settings = false
            settingsSub = null
            if (returnToSettingsDocument) activity?.finish()
            returnToSettingsDocument = false
        }
    }
    LaunchedEffect(settings, settingsSub, appSettings) {
        if (settings && settingsSub == null && appSettings != null) openSettings()
    }
    val quickStart by ApiQuickStartRequests.open.collectAsState()
    LaunchedEffect(Unit) { if (!ApiQuickStartRequests.seen(context) && incoming == Incoming()) ApiQuickStartRequests.request() }
    val notifier = remember { Notifier(context.applicationContext) }
    // Ключ — и выбранная сессия: её экран грузится сразу, а не через такт (раньше — до 3 с крутилки).
    // Только пока окно видно: свёрнутое приложение не шагает демо и не копит снимки (ревью 8 октября 2026, A-31);
    // контроллер в это время шагает в службе.
    val visible = rememberVisible()
    // Проверка приложения (DPmetaApp:D-123): безопасное — само, число проблем — для полосы; раз в минуту, пока окно видно.
    // Мастер настройки — сам при первом открытии, пока настройка не закончена и не нажато «Позже».
    var healthCount by remember { mutableIntStateOf(0) }
    var wizard by remember { mutableStateOf<com.dpsmpx.dpai.ui.HealthFacts?>(null) }
    var wizardChecked by remember { mutableStateOf(false) }
    LaunchedEffect(model, visible) {
        while (visible) {
            val facts = withContext(Dispatchers.IO) {
                runCatching {
                    HealthAuto.tick(context)
                    HealthProbe.collect(context, model)
                }.getOrNull()
            }
            if (facts != null) {
                healthCount = com.dpsmpx.dpai.ui.Health.items(facts).size
                if (!wizardChecked) {
                    wizardChecked = true
                    if (ApiQuickStartRequests.seen(context) && !ApiQuickStartRequests.open.value && !com.dpsmpx.dpai.ui.Health.setupDone(facts) && !SetupWizardPrefs.later(context)) wizard = facts
                }
            }
            kotlinx.coroutines.delay(HEALTH_EVERY_MS)
        }
    }
    LaunchedEffect(model, selectedId, visible) {
        while (visible) {
            val s = selected
            // Контроллер шагает в службе (D-36): экран только рисует; демо шагает здесь.
            val background = withContext(Dispatchers.IO) { model.hasLive() }
            if (background && !ControllerService.running) ControllerService.start(context)
            stopped = background && !ControllerService.running && withContext(Dispatchers.IO) { ControllerService.stoppedByUser(context) }
            val next = try {
                withContext(Dispatchers.IO) {
                    // Копия настроек — после изменения и раз в час (D-51); служба делает то же в своём такте.
                    runCatching { SettingsBackups.tick(context.applicationContext, Controller.get(context.filesDir)) }
                    runCatching { AppBackups.tick(context.applicationContext, BuildConfig.DPAI_VERSION) }
                    // Оформление оболочки читает правила и сохраняет историю (D-176): тоже вне UI.
                    (if (background) model.view(s) else model.step(s))?.also { fresh -> fresh.notifications.forEach(notifier::show) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: com.dpsmpx.dpai.storage.journal.JournalSegmentUnreadable) {
                failure = "старая часть журнала контроллера не читается (${e.message}): её записи подтверждены и молча не пропускаются — " +
                    "контроллер не запустится, пока файл не восстановлен (папка live в данных приложения)"
                null
            } catch (e: com.dpsmpx.dpai.ui.JournalNeedsConfirmation) {
                corrupted = e.message
                failure = "журнал контроллера испорчен — нужно ваше решение"
                null
            } catch (e: Exception) {
                // Словами (A-17); имя класса — в журнале приложения.
                failure = Redactor.STANDARD.redact(com.dpsmpx.dpai.core.text.Words.failure(e))
                null
            }
            if (next != null) {
                failure = null
                // Такт держит замок — снимок опубликован службой без экрана сессии: прежний экран остаётся,
                // а не сменяется крутилкой и обратно (экран «прыгал», проверка на Redmi Note 13).
                val keep = snapshot?.session?.takeIf { next.session == null && s != null && it.session.value == s }
                snapshot = if (keep != null) next.copy(session = keep) else next
                // Запросы демо и контроллера без службы — сверка здесь; со службой её делает служба (D-44).
                if (!ControllerService.running) withContext(Dispatchers.IO) { runCatching { RequestPresenter.sync(context.applicationContext, model, model.pending()) } }
            }
            delay(if (next?.live != false) LIVE_STEP_MS else STEP_MS)
        }
    }
    BackHandler(enabled = selectedId != null) { selectedId = null }
    BackHandler(enabled = selectedId == null && settings) { backFromSettings() }
    // Ссылка из уведомления (ТЗ, §76): сессия — её экран; задача — экран её последней сессии, иначе доска;
    // запрос — вкладка «Запросы». Разбор строгий (DeepLink.parse): чужое ничего не открывает.
    val snack = remember { androidx.compose.material3.SnackbarHostState() }
    val invalidLinkProject = stringResource(R.string.ui_link_project_invalid)
    var confirmUri by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(incoming) {
        incoming.link?.let { link ->
            val parsed = com.dpsmpx.dpai.notifications.DeepLink.parse(link).valueOrNull()
            val project = incoming.linkProject
            if (parsed != null && project != null) {
                val opened = withContext(Dispatchers.IO) {
                    val id = com.dpsmpx.dpai.core.ids.IdKinds.PROJECT.parse(project).valueOrNull()
                    if (id == null) Outcome.failure(DiagCode.VALUE_INVALID, invalidLinkProject) else model.selectProject(id)
                }
                if (opened is Outcome.Failure) {
                    scope.launch { snack.showSnackbar(opened.diagnostics.first().message) }
                    return@let
                }
            }
            when (parsed?.kind) {
                com.dpsmpx.dpai.notifications.DeepLink.Kind.SESSION -> {
                    settings = false
                    selectedId = parsed.id
                }
                com.dpsmpx.dpai.notifications.DeepLink.Kind.TASK -> {
                    val task = com.dpsmpx.dpai.core.ids.IdKinds.TASK.parse(parsed.id).valueOrNull()
                    val session = task?.let { withContext(Dispatchers.IO) { model.sessionOf(it) } }
                    if (session != null) selectedId = session.value else openTab(AiTab.TASKS)
                }
                com.dpsmpx.dpai.notifications.DeepLink.Kind.REQUEST -> {
                    focusedRequest = parsed.id
                    openTab(AiTab.REQUESTS)
                }
                else -> Unit
            }
        }
        incoming.apiChat?.let {
            selectedId = null
            settings = false
            ApiQuickStartRequests.chat.value = it
            openTab(AiTab.MODELS)
        }
        incoming.confirm?.let { confirmUri = it }
        // Пункт левой панели приложения (DPmetaApp:D-112): вкладка — сверху, без открытой сессии и настроек.
        incoming.tab?.let { name -> AiTab.entries.firstOrNull { it.name == name }?.let { t -> selectedId = null; settings = false; openTab(t) } }
        if (incoming.settings) {
            selectedId = null
            returnToSettingsDocument = incoming.returnToSettingsDocument
            if (incoming.settingsSub == null) openSettings()
            else { settings = true; settingsSub = incoming.settingsSub }
        }
        if (incoming.newProject) NewProjectRequests.request()
        if (incoming.fileProject != null && incoming.filePath != null) IdeState.fileRequest.value = IdeState.FileRequest(incoming.fileProject, incoming.filePath)
        if (incoming.workspace) IdeState.workspaceRequest.value = true
        if (incoming != Incoming()) onIncoming()
    }
    confirmUri?.let { uri -> ConfirmDialog(model, snapshot?.requests.orEmpty(), uri) { confirmUri = null } }
    // «Остановить» из уведомления службы (A-18): подтверждение — здесь, с тем, что встанет.
    var confirmStop by remember { mutableStateOf(false) }
    LaunchedEffect(incoming) { if (incoming.stop) confirmStop = true }
    wizard?.takeIf { !quickStart }?.let { f ->
        val jobs = remember { LongJobs.get(context) }
        val jobState by jobs.state.collectAsState()
        val busy = jobs.busyGuest(jobState)
        // Шаги мастера обновляются по мере работы: после установки — новый сбор фактов.
        LaunchedEffect(busy) {
            if (!busy) withContext(Dispatchers.IO) { runCatching { HealthProbe.collect(context, model) }.getOrNull() }?.let { wizard = it }
        }
        val nav = HealthNav(
            targets = { wizard = null; openTab(AiTab.TARGETS) },
            log = { wizard = null; selectedId = null; settings = true; settingsSub = SETTINGS_LOG },
            guide = { wizard = null; selectedId = null; settings = true; settingsSub = SETTINGS_GUIDE },
            settings = { wizard = null; openSettings() },
        )
        SetupWizardDialog(f, enabled = !busy, onAction = { a ->
            if (a == com.dpsmpx.dpai.ui.HealthAction.GIT_IDENTITY) {
                // Ввод имени и почты — на экране «Проверка».
                wizard = null; selectedId = null; settings = true; settingsSub = SETTINGS_CHECK
            } else runHealthAction(context, a, nav) {}
        }, onClose = {
            if (!com.dpsmpx.dpai.ui.Health.setupDone(f)) SetupWizardPrefs.setLater(context)
            wizard = null
        })
    }
    if (quickStart) ApiQuickStartWizard(
        onOpen = { ApiQuickStartRequests.chat.value = it.id.value; openTab(AiTab.MODELS) },
        onAdvanced = { openTab(AiTab.MODELS) },
        onFiles = { openTab(AiTab.FILES) },
    )
    // Мастер нового проекта (DPmetaApp:D-150): из «Файлов», рабочего проекта, Targets и пульта.
    val newProject by NewProjectRequests.open.collectAsState()
    if (newProject) {
        NewProjectWizard(
            onLinux = { NewProjectRequests.open.value = false; selectedId = null; settings = true; settingsSub = SETTINGS_LINUX },
            onOpen = {
                NewProjectRequests.open.value = false
                IdeState.workspaceRequest.value = true
                openTab(AiTab.FILES)
            },
            onClose = { NewProjectRequests.open.value = false },
        )
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Остановить контроллер?") },
            text = { Text("Такты, уведомления и запросы встанут, пока вы не запустите его снова; идущий ход доиграет.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    scope.launch(Dispatchers.IO) { ControllerService.stop(context) }
                }) { Text("Остановить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Отмена") } },
        )
    }
    // Найденное ведёт к сущности: сессия — её экран, задача — её лист, слоты и проекты — вкладка Targets.
    if (searching) {
        SearchDialog(model, onDone = { searching = false }) { link ->
            searching = false
            when (link.kind) {
                com.dpsmpx.dpai.notifications.DeepLink.Kind.SESSION -> selectedId = link.id
                com.dpsmpx.dpai.notifications.DeepLink.Kind.TASK -> foundTask = com.dpsmpx.dpai.core.ids.IdKinds.TASK.parse(link.id).valueOrNull()
                com.dpsmpx.dpai.notifications.DeepLink.Kind.REQUEST -> {
                    focusedRequest = link.id
                    openTab(AiTab.REQUESTS)
                }
                com.dpsmpx.dpai.notifications.DeepLink.Kind.EVENT -> Unit
                // Подписки и их окна — на сводке (LimitsCard); слоты и проект — на вкладке Targets.
                com.dpsmpx.dpai.notifications.DeepLink.Kind.SUBSCRIPTION -> openTab(AiTab.SUMMARY)
                else -> openTab(AiTab.TARGETS)
            }
        }
    }
    foundTask?.let { t -> TaskSheet(model, t, onSession = { s -> foundTask = null; selectedId = s }) { foundTask = null } }

    // Окно сессии: чат или временная шкала (D-59) — переключатель в заголовке, а не в окне (D-61).
    var sessionEvents by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var switchingSessionExecutor by remember(selectedId) { mutableStateOf(false) }
    // Лист задачи — кнопкой из чата (D-62): вывод модели — в чате, настройки и действия задачи — в листе.
    var taskSheet by remember { mutableStateOf<com.dpsmpx.dpai.core.ids.TaskId?>(null) }
    val sessionScreen = if (selectedId != null) snapshot?.session else null
    // Широкий экран (AI:A-24, DPmetaApp:D-77): лист задачи — панелью рядом с чатом; ⚙ прячет и показывает её.
    val windowWidth = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width
    val wide = with(androidx.compose.ui.platform.LocalDensity.current) { windowWidth.toDp() } >= TASK_PANEL_MIN
    var taskPanel by rememberSaveable { mutableStateOf(true) }
    val twoPane = wide && taskPanel && sessionScreen?.task != null
    // Окно листа поверх той же задачи, что уже в панели (поворот экрана), — не нужно.
    taskSheet?.takeIf { !(twoPane && it == sessionScreen.task) }?.let { t -> TaskSheet(model, t, onSession = { s -> taskSheet = null; selectedId = s }) { taskSheet = null } }
    val renameTask = sessionScreen?.task
    if (renaming && renameTask != null) {
        RenameSessionDialog(SessionNames.name(context, renameTask) ?: sessionScreen.title.orEmpty()) { name ->
            name?.let { SessionNames.set(context, renameTask, it) }
            renaming = false
        }
    }
    if (switchingSessionExecutor && sessionScreen != null) androidx.compose.runtime.key(sessionScreen.session, sessionScreen.project) {
        CliExecutorPicker(sessionScreen, model, controller,
            onApiChat = { chat ->
                switchingSessionExecutor = false
                ApiQuickStartRequests.chat.value = chat
                openTab(AiTab.MODELS)
            }, onDismiss = { switchingSessionExecutor = false })
    }
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating) NewTaskDialog(model) { creating = false }
    // Обратимое — сразу и со снэкбаром «Отменить» (AI:A-4): хост — у оболочки, действия — во вкладках.
    val tabStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    // Пульт под «AI» есть в приложении DPmetaApp (D-73); в отдельной сборке «AI» — нет.
    val pultBelow = remember { (context.applicationContext as? DpaiApplication)?.parentIntent() != null }
    val undo = remember(scope) { Undo(snack, scope) }
    val ideChrome = remember { IdeChrome() }
    val ideSettings by IdeState.state.collectAsState()
    val ideFullscreen = ideChrome.active && ideSettings.options.zen
    IdeWindow(ideFullscreen)
    val drawer = androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    androidx.compose.runtime.CompositionLocalProvider(LocalUndo provides undo, LocalIdeChrome provides ideChrome, LocalAppMenu provides { scope.launch { drawer.open() } }) {
      // Левая панель — та же, что у пульта (DPmetaApp:D-112): Сводка, Проекты, IDE, AI, Настройки.
      androidx.compose.material3.ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = !ideFullscreen,
        drawerContent = {
            StudioDrawerSheet {
                fun section(sec: com.dpsmpx.dpai.ui.AppSection) {
                    // Разделы пульта: окно пульта под «AI» выходит вперёд на нужном разделе, «AI» закрывается.
                    app?.sectionIntent(sec)?.let { i -> context.startActivity(i); activity?.finish() }
                }
                val ide = tab == AiTab.FILES.ordinal && !settings
                @Composable
                fun item(title: String, icon: Int, selected: Boolean, onClick: () -> Unit) =
                    StudioDrawerItem(title, icon, selected) { scope.launch { drawer.close() }; onClick() }
                if (pultBelow) item(com.dpsmpx.dpai.ui.AppSection.SUMMARY.title, R.drawable.ic_ai_summary, false) { section(com.dpsmpx.dpai.ui.AppSection.SUMMARY) }
                if (pultBelow) item(com.dpsmpx.dpai.ui.AppSection.PROJECTS.title, R.drawable.ic_ai_tasks, false) { section(com.dpsmpx.dpai.ui.AppSection.PROJECTS) }
                item("IDE", R.drawable.ic_ai_files, ide) { openTab(AiTab.FILES) }
                item("AI", R.drawable.ic_ai_requests, !ide && !settings) { openTab(AiTab.of(lastAi)) }
                if (pultBelow) {
                    item(com.dpsmpx.dpai.ui.AppSection.SETTINGS.title, R.drawable.ic_ai_settings, false) { section(com.dpsmpx.dpai.ui.AppSection.SETTINGS) }
                    item(com.dpsmpx.dpai.ui.AppSection.HELP.title, R.drawable.ic_ai_help, false) { section(com.dpsmpx.dpai.ui.AppSection.HELP) }
                } else {
                    item(AI_SETTINGS_TITLE, R.drawable.ic_ai_settings, settings, ::openSettings)
                }
            }
        },
      ) {
        Scaffold(
            contentWindowInsets = if (ideFullscreen) WindowInsets(0, 0, 0, 0) else androidx.compose.material3.ScaffoldDefaults.contentWindowInsets,
            snackbarHost = { androidx.compose.material3.SnackbarHost(snack) },
            // «Новая задача» — плавающей кнопкой на «Сводке» и «Задачах» (AI:A-6); в демо задач не ставят.
            floatingActionButton = {
                val onBoard = tab == AiTab.SUMMARY.ordinal || tab == AiTab.TASKS.ordinal
                if (snapshot?.live == true && selectedId == null && !settings && onBoard) {
                    androidx.compose.material3.ExtendedFloatingActionButton(onClick = { creating = true }, text = { Text("Новая задача") }, icon = { Text("+", style = MaterialTheme.typography.titleLarge) })
                }
            },
            topBar = top@ {
                if (selectedId != null || apiChatOpen || ideFullscreen || (settings && settingsSub != null) || (ideChrome.workspace && tab == AiTab.FILES.ordinal && !settings && selectedId == null)) return@top
                // Узкая строка (D-61): больше места чату; в окне сессии — кружок состояния и имя (нажатие — переименовать).
                StudioBar {
                    Row(
                        // Сверху — строка состояния, сбоку — вырез в альбомной ориентации (AI:A-24).
                        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).heightIn(min = 48.dp).padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (settings) {
                            TextButton(onClick = ::backFromSettings, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("←") }
                            Text(AI_SETTINGS_TITLE, Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        } else {
                            // Левая панель приложения (DPmetaApp:D-112) — вместо «← Пульт» и нижней панели вкладок.
                            androidx.compose.material3.IconButton(onClick = { scope.launch { drawer.open() } }) {
                                androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_ai_menu), contentDescription = "Разделы")
                            }
                            if (tab == AiTab.FILES.ordinal) {
                                Text("IDE", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            } else {
                                // Вкладки раздела AI — в верхней панели (DPmetaApp:D-113): подписи, у «Запросов» — число.
                                AiSectionTabs(AiTab.of(tab), snapshot?.requests?.size ?: 0, snapshot?.mode == "демо", Modifier.weight(1f)) { openTab(it) }
                            }
                            // Глобальный поиск (ТЗ, §75) — с любой вкладки.
                            TextButton(onClick = { searching = true }) { Text("Найти") }
                            // «Настройки AI» (D-112): журнал, позже — настройка из Targets (AI:A-3).
                            val settingsTitle = if (appSettings == null) AI_SETTINGS_TITLE else androidx.compose.ui.res.stringResource(R.string.ui_settings_title)
                            Labeled(settingsTitle) {
                                androidx.compose.material3.IconButton(onClick = ::openSettings) {
                                    androidx.compose.material3.Icon(
                                        androidx.compose.ui.res.painterResource(R.drawable.ic_ai_settings),
                                        contentDescription = settingsTitle,
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) { padding ->
            val s = snapshot
            // Клавиатура (D-64): содержимое — над ней; отступ панели вкладок уже учтён (consumeWindowInsets), не вдвое.
            // Широкий экран (AI:A-24): содержимое — не шире CONTENT_MAX по центру, вырез сбоку — отступом.
            Column(
                Modifier.padding(padding).consumeWindowInsets(padding).imePadding()
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                    .fillMaxSize().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = if (ideFullscreen) androidx.compose.ui.unit.Dp.Infinity else if (twoPane) TWO_PANE_MAX else if (tab == AiTab.FILES.ordinal && !settings && selectedId == null) androidx.compose.ui.unit.Dp.Infinity else CONTENT_MAX).fillMaxWidth(),
            ) {
                if (!ideFullscreen) {
                corrupted?.let { what ->
                    // D-24: карантин хвоста — только явным решением; необратимое — окном (AI:A-4).
                    var asking by remember { mutableStateOf(false) }
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(
                            "Журнал контроллера испорчен: $what. Записи после испорченной — решения, ответы, итоги задач — " +
                                "можно отрезать в карантин (файл сохранится рядом), тогда контроллер откатится к последней целой записи. " +
                                "Без этого контроллер не запустится; журнал — файл live/live.journal в данных приложения.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { asking = true }) { Text("Отрезать хвост в карантин…", color = MaterialTheme.colorScheme.error) }
                        if (asking) {
                            ConfirmDialog(
                                "Отрезать хвост журнала?",
                                "Записи после испорченной — решения, ответы, итоги задач — уйдут в файл карантина рядом с журналом, " +
                                    "а контроллер откатится к последней целой записи. В работу они не вернутся.",
                                "Отрезать",
                                onConfirm = {
                                    asking = false
                                    scope.launch(Dispatchers.IO) { controller.confirmJournalQuarantine() }
                                    corrupted = null
                                    failure = null
                                },
                                onDismiss = { asking = false },
                            )
                        }
                    }
                }
                failure?.takeIf { corrupted == null }?.let {
                    // Пустое состояние ведёт дальше (AI:A-17): к targets и к журналу.
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        DiagnosticText("Контроллер не работает: $it.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        Row {
                            TextButton(onClick = { openTab(AiTab.TARGETS) }) { Text("Открыть Targets") }
                            TextButton(onClick = { selectedId = null; settings = true; settingsSub = SETTINGS_LOG }) { Text("Журнал") }
                        }
                    }
                }
                // Демо (AI:A-17): данные ненастоящие — сказано над каждой вкладкой, с путём к настоящей работе.
                if (snapshot?.live == false && corrupted == null) {
                    androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Демо: данные ненастоящие. Чтобы работать — добавьте target или Linux в приложении.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            if (tab != AiTab.TARGETS.ordinal || settings || selectedId != null) TextButton(onClick = { openTab(AiTab.TARGETS) }) { Text("Начать") }
                        }
                    }
                }
                // Полоса проверки (DPmetaApp:D-123): пока есть проблемы — над вкладками, с переходом к «Проверке».
                if (healthCount > 0 && !(settings && settingsSub == SETTINGS_CHECK)) {
                    androidx.compose.material3.Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(androidx.compose.ui.res.pluralStringResource(R.plurals.ui_health_issues, healthCount, healthCount),
                                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { selectedId = null; settings = true; settingsSub = SETTINGS_CHECK }) { Text(androidx.compose.ui.res.stringResource(R.string.ui_health_open)) }
                        }
                    }
                }
                if (stopped) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Контроллер остановлен: такты не идут, уведомлений нет.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { scope.launch(Dispatchers.IO) { ControllerService.resume(context) }; stopped = false }) { Text("Запустить") }
                    }
                }
                }
                // Смена вкладки или экрана — плавно, без скачка содержимого; кадр перехода рисует свой экран.
                // Состояние вкладки (место в «Файлах», открытый разговор, прокрутка) — своё у каждой и переживает
                // смену вкладки (AI:A-2, AI:A-21): rememberSaveable внутри держит хранитель по номеру экрана.
                val target = when {
                    selectedId != null -> SESSION_SCREEN
                    settings -> SETTINGS_SCREEN
                    else -> tab
                }
                Crossfade(targetState = target, label = "screen", modifier = Modifier.weight(1f).fillMaxWidth()) { screen ->
                    tabStates.SaveableStateProvider(screen) {
                        Box(Modifier.fillMaxSize()) {
                            when {
                                screen == SETTINGS_SCREEN -> {
                                    if (settingsSub != null || appSettings == null) {
                                        AiSettingsPane(controller, model, settingsSub, onTargets = { openTab(AiTab.TARGETS) }) { sub ->
                                            if (sub == null) backFromSettings() else settingsSub = sub
                                        }
                                    }
                                }
                                screen == AiTab.TARGETS.ordinal -> TargetsPane(controller, model)
                                screen == AiTab.REQUESTS.ordinal -> RequestsPane(model, s, focusedRequest) { focusedRequest = null }
                                screen == AiTab.MODELS.ordinal -> ModelsPane(controller, model, onChatVisible = { apiChatOpen = it }) { chat ->
                                    scope.launch {
                                        val result = if (chat.project != null && controller.project()?.project != chat.project)
                                            withContext(Dispatchers.IO) { model.selectProject(chat.project) }
                                        else Outcome.success(Unit)
                                        when (result) {
                                            is Outcome.Success -> selectedId = chat.session.value
                                            is Outcome.Failure -> snack.showSnackbar("Чат не открыт: ${result.diagnostics.first().message}")
                                        }
                                    }
                                }
                                screen == AiTab.FILES.ordinal -> FilesPane(onLinux = { openTab(AiTab.TARGETS) }, model = model, onSession = { selectedId = it })
                                s == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                                screen == SESSION_SCREEN -> {
                                    val t = s.session?.task
                                    if (wide && taskPanel && t != null) {
                                        Row(Modifier.fillMaxSize()) {
                                            Box(Modifier.weight(3f).fillMaxHeight()) { SessionPane(s.session, model, sessionEvents, s.requests,
                                                onBack = { selectedId = null }, onRename = { renaming = true },
                                                onExecutor = { switchingSessionExecutor = true }, onTask = { if (wide) taskPanel = !taskPanel else taskSheet = t },
                                                onEvents = { sessionEvents = !sessionEvents }) }
                                            androidx.compose.material3.VerticalDivider()
                                            // Своё состояние у листа каждой задачи: другая сессия из уведомления — не со строкой итога прежней.
                                            androidx.compose.runtime.key(t) {
                                                TaskSheet(model, t, onSession = { selectedId = it }, embedded = true, shownSession = selectedId, modifier = Modifier.weight(2f)) { taskPanel = false }
                                            }
                                        }
                                    } else {
                                        SessionPane(s.session, model, sessionEvents, s.requests,
                                                onBack = { selectedId = null }, onRename = { renaming = true },
                                                onExecutor = { switchingSessionExecutor = true }, onTask = { if (wide) taskPanel = !taskPanel else taskSheet = t },
                                                onEvents = { sessionEvents = !sessionEvents })
                                    }
                                }
                                screen == AiTab.SUMMARY.ordinal -> Column(Modifier.fillMaxSize()) {
                                    QuickRow(s.quick, model)
                                    Box(Modifier.weight(1f)) { DashboardPane(s.dashboard, s.quick, model, onTargets = { openTab(AiTab.TARGETS) }) { foundTask = it } }
                                }
                                else -> BoardPane(s.board, model, s.archived) { selectedId = it }
                            }
                        }
                    }
                }
            }
        }
      }
    }
}

/**
 * Вкладки раздела AI в верхней панели (`DPmetaApp:D-113`): подписи-«пилюли» вместо
 * значков нижней панели; ряд листается, если не помещается. У «Запросов» — число
 * ждущих, для TalkBack — в описании вкладки.
 */
@Composable
private fun AiSectionTabs(current: AiTab, waiting: Int, demo: Boolean, modifier: Modifier = Modifier, onPick: (AiTab) -> Unit) {
    Row(
        modifier.then(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (t in com.dpsmpx.dpai.ui.AI_SECTION_TABS) {
            val selected = t == current
            androidx.compose.material3.FilterChip(
                selected = selected,
                onClick = { onPick(t) },
                label = { Text(t.title + if (demo && selected) " · демо" else "", maxLines = 1) },
                trailingIcon = if (t == AiTab.REQUESTS && waiting > 0) ({ Badge(Modifier.clearAndSetSemantics { }) { Text("$waiting") } }) else null,
                modifier = Modifier.semantics { contentDescription = t.spoken(waiting); this.role = Role.Tab },
            )
        }
    }
}


/**
 * Цвет состояния — один на все экраны «AI» и пульт (DPmetaApp:D-74, AI:A-12):
 * «готово», «предупреждение» и «ошибка» — смысловые цвета `AppPalette` с
 * контрастом не ниже 4,5 : 1 на обеих темах, а не оттенок обоев.
 */
@Composable
internal fun toneColor(t: Tone): Color {
    val dark = appDark()
    fun of(role: com.dpsmpx.dpai.ui.AppPalette.Role) = Color(com.dpsmpx.dpai.ui.AppPalette.semantic(role, dark))
    return when (t) {
        Tone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        // «В работе» — смысловой синий, а не акцент обоев (D-74): не тревога и не «готово».
        Tone.ACTIVE -> of(com.dpsmpx.dpai.ui.AppPalette.Role.NEUTRAL)
        Tone.WARNING -> of(com.dpsmpx.dpai.ui.AppPalette.Role.WARNING)
        Tone.ERROR -> of(com.dpsmpx.dpai.ui.AppPalette.Role.ERROR)
        Tone.DONE -> of(com.dpsmpx.dpai.ui.AppPalette.Role.DONE)
    }
}

@Composable
private fun DashboardPane(screen: DashboardScreen, quick: com.dpsmpx.dpai.ui.QuickActions, model: DemoModel, onTargets: () -> Unit, onTask: (com.dpsmpx.dpai.core.ids.TaskId) -> Unit) {
    // Загрузка окон — из `/usage` раз в минуту, пока сводка видна (D-48).
    if (screen.limits.isNotEmpty() && rememberVisible()) {
        LaunchedEffect(Unit) {
            while (true) {
                withContext(Dispatchers.IO) { model.refreshUsage() }
                kotlinx.coroutines.delay(60_000)
            }
        }
    }
    var usageOpen by rememberSaveable { mutableStateOf(false) }
    // Сводка — подписки (D-65): лимиты сверху, затем состояние, «Ждёт вас» одним списком и ненулевые счётчики (AI:A-6);
    // задачи и их сессии — во вкладке «Задачи», оттуда — сразу чат (D-62).
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = FAB_ROOM), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (screen.limits.isEmpty()) {
            item {
                // Пустое состояние — с действием (AI:A-17): войти в слот на Targets.
                Column {
                    Text("Подписок пока нет: они появятся после первой пробы входа слотов.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onTargets) { Text("Войти в слот ▸") }
                }
            }
        }
        items(screen.limits, key = { "limits:${it.subscription.value}" }) { LimitsCard(it, model) }
        item {
            Text("Состояние: ${screen.health}", color = toneColor(screen.healthTone), fontWeight = FontWeight.Bold)
            screen.reasons.forEach { Text("· $it", style = MaterialTheme.typography.bodySmall) }
        }
        // «Ждут человека» и «Внимание» — один список (AI:A-6): задача — касанием к её листу.
        if (quick.waiting.isNotEmpty() || screen.attention.isNotEmpty()) {
            item { Text("Ждёт вас", style = MaterialTheme.typography.titleMedium) }
            items(quick.waiting, key = { "w:${it.id.value}" }) { c ->
                Column(Modifier.fillMaxWidth().clickable { onTask(c.id) }.padding(vertical = 4.dp)) {
                    Text(c.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(Words.task(c.state) + (if (c.held) " · пауза" else "") + " ▸", style = MaterialTheme.typography.labelSmall, color = toneColor(Tone.WARNING))
                }
            }
            val keys = contentKeys(screen.attention) { it }
            items(screen.attention.size, key = { "attention:${keys[it]}" }) { Text("· ${screen.attention[it]}", color = toneColor(Tone.WARNING), style = MaterialTheme.typography.bodySmall) }
        }
        if (screen.shownCounters.isNotEmpty()) item { Counters(screen.shownCounters) }
        if (screen.usage.isNotEmpty()) {
            item { TextButton(onClick = { usageOpen = !usageOpen }) { Text(if (usageOpen) "Расход ▾" else "Расход ▸") } }
            if (usageOpen) item { Counters(screen.usage) }
        }
        // Подсказки локальной модели (D-105): карточкой, только если модель выбрана (AI:A-6).
        item { LocalHintsCard(screen) }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Counters(counters: List<com.dpsmpx.dpai.ui.Counter>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        counters.forEach { c ->
            Card {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(c.value, style = MaterialTheme.typography.titleLarge, color = toneColor(c.tone))
                    Text(c.label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

@Composable
private fun SessionPane(screen: SessionScreen?, model: DemoModel, events: Boolean, requests: List<RequestCard> = emptyList(),
                        onBack: () -> Unit, onRename: () -> Unit, onExecutor: () -> Unit, onTask: () -> Unit, onEvents: () -> Unit) {
    if (screen == null) {
        Column(Modifier.fillMaxSize()) {
            com.dpsmpx.dpai.chatui.ChatHeader("Чат", onBack = onBack)
            Box(Modifier.weight(1f).fillMaxWidth()) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
        }
        return
    }
    // Чат сессии (D-59): все сообщения задачи в одной ленте, ввод внизу, управление ходом; имя и состояние — в заголовке (D-61).
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    val ids = remember { com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM, com.dpsmpx.dpai.core.clock.RandomSource.secure()) }
    var answering by remember(screen.session) { mutableStateOf(false) }
    var pollProblem by remember(screen.session) { mutableStateOf<String?>(null) }
    val shown = if (events) screen.timeline.size else screen.chat.size

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    val inputMax = maxHeight - 56.dp
    Column(Modifier.fillMaxSize()) {
        com.dpsmpx.dpai.chatui.ChatHeader(
            title = SessionNames.name(androidx.compose.ui.platform.LocalContext.current, screen.task) ?: screen.title ?: "Чат",
            subtitle = screen.executor.title, onBack = onBack, onTitle = onRename.takeIf { screen.task != null },
            status = { StatusDot(screen.status) },
            conversation = screen.session.value,
            controls = { close ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (screen.task != null) {
                        TextButton(onClick = { close(); onExecutor() }) { Text("Исполнитель / контекст") }
                        TextButton(onClick = { close(); onTask() }) { Text("Лист задачи") }
                    }
                    TextButton(onClick = { close(); onEvents() }) { Text(if (events) "Чат" else "События") }
                }
                SessionExtras(screen, model)
                Text(androidx.compose.ui.res.stringResource(com.dpsmpx.dpai.chatui.R.string.chat_access_cli),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
            },
        )

        // Ждущий запрос задачи — закреплён над лентой (AI:A-7): все варианты сразу, без поиска вкладки «Запросы».
        val waiting = requests.filter { it.task != null && it.task == screen.task }
        if (waiting.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp)) {
                for (r in waiting) RequestItem(model, r)
            }
        }
        OutputFollow(list, Triple(screen.session, shown, events), shown)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Расход и строка состояния — мелко в начале ленты, а не над ней (D-61).
            item {
                // Сессия ревью (D-73) — с ролью: она только читает, её не продолжают запросом.
                screen.line?.let { l -> Text(listOfNotNull(l.review, l.state, l.next).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (events) screen.usage?.let { Text("Расход: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (events) {
                // Ключи по содержимому (AI:A-25): обрезка начала ленты не перерисовывает её целиком.
                val keys = contentKeys(screen.timeline) { "${it.time}|${it.text.hashCode()}" }
                items(screen.timeline.size, key = { "t:${keys[it]}" }) { i ->
                    val e = screen.timeline[i]
                    Row {
                        Text(e.time, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(64.dp))
                        Text(e.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            } else {
                if (screen.chat.isEmpty()) item { Text("Сообщений пока нет: лента пишется с этой версии приложения.", style = MaterialTheme.typography.bodySmall) }
                val keys = contentKeys(screen.chat) { "${it.time}|${it.mine}|${it.event}|${it.thinking}|${it.assistantSession?.value}|${it.text.hashCode()}|${it.work.hashCode()}|${it.poll?.id?.value}" }
                items(screen.chat.size, key = { "c:${keys[it]}" }) { i ->
                    val line = screen.chat[i]
                    val poll = line.poll
                    val onAnswer: ((Int?, String) -> Unit)? = if (poll != null && poll.id == screen.openPoll) {
                        { option, text ->
                            if (!answering) {
                                answering = true
                                pollProblem = null
                                val key = ids.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
                                scope.launch {
                                    try {
                                        val later = CompletableDeferred<Outcome<Any?>>()
                                        val immediate = withContext(Dispatchers.IO) {
                                            model.command(Command.AnswerChatPoll(screen.session, poll.id, option, text.takeIf { option == null }, key),
                                                onLater = { later.complete(it) })
                                        }
                                        val result = if (Answers.queued(immediate)) later.await() else immediate
                                        pollProblem = (result as? Outcome.Failure)?.errors?.firstOrNull()?.message
                                    } finally { answering = false }
                                }
                            }
                        }
                    } else null
                    com.dpsmpx.dpai.chatui.ChatMessageView(line, author = poll?.executor?.title ?: screen.executor.title.takeIf { line.here },
                        poll = poll?.let {
                            { com.dpsmpx.dpai.chatui.ChatPollCard(it.id.value, it.question.text, it.question.options,
                                if (it.question.allowText) com.dpsmpx.dpai.core.chat.PollQuestion.MAX_ANSWER else 0,
                                it.answer, answering, onAnswer) }
                        },
                        artifacts = { rendered ->
                            val task = screen.task
                            val session = line.assistantSession
                            if (task != null && session != null) ChatArtifactCards(ChatArtifactFiles.Cli(model, session, task), rendered)
                        },
                    )
                }
            }
            // Ход идёт (D-59): одной строкой — медленно крутящийся кружок и «работает N мин»; без инструментов и команд.
            if (screen.live != null || screen.workingFor != null) {
                item { WorkingLine(screen.workingFor) }
            }
        }
        HorizontalDivider()
        pollProblem?.let { DiagnosticText(it, Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        if (!events) com.dpsmpx.dpai.chatui.ChatTotalUsage(screen.chatTokens)
        ChatInput(screen, model, inputMax)
    }
    }
}

/**
 * Мелкие кнопки в начале ленты (D-61 — место чату): что видел Claude в
 * последнем ходе (окно «Контекст», ТЗ, §74) и «Перенести» (D-77): ход
 * останавливается с handoff, следующая сессия — на другом слоте.
 */
@Composable
private fun SessionExtras(screen: SessionScreen, model: DemoModel) {
    val scope = rememberCoroutineScope()
    val keys = remember { com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM, com.dpsmpx.dpai.core.clock.RandomSource.secure()) }
    var context by remember(screen.session) { mutableStateOf(false) }
    var status by remember(screen.session) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val reassign = com.dpsmpx.dpai.ui.SessionAction.REASSIGN in screen.actions
    screen.task?.let { t -> if (context) ContextDialog(model, t) { context = false } }
    if (screen.task == null && !reassign) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (screen.task != null) TextButton(onClick = { context = true }) { Text("Контекст", style = MaterialTheme.typography.labelSmall) }
        if (reassign) {
            // Прерывает идущий ход (D-77) — с подтверждением (аудит удобства, A-13).
            var confirm by remember(screen.session) { mutableStateOf(false) }
            TextButton(enabled = !busy, onClick = { confirm = true }) { Text(com.dpsmpx.dpai.ui.SessionAction.REASSIGN.label, style = MaterialTheme.typography.labelSmall) }
            if (confirm) {
                AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text("Прервать ход и перенести?") },
                    text = { Text("Идущий ход остановится с передачей контекста; следующая сессия задачи пойдёт на другом слоте. Выбрать слот следующего хода без прерывания — в листе задачи («⚙»).") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirm = false
                            busy = true
                            val key = keys.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
                            scope.launch {
                                status = when (val r = withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.Reassign(screen.session, key)) }) {
                                    is Outcome.Success -> null
                                    is Outcome.Failure -> "Не принято: ${r.diagnostics.first().message}"
                                }
                                busy = false
                            }
                        }) { Text("Прервать и перенести", color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } },
                )
            }
        }
    }
    status?.let { DiagnosticText(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
}

/** «работает N мин» с медленно крутящимся кружком — ровно одна строка. */
@Composable
private fun WorkingLine(duration: String?) {
    val spin = androidx.compose.animation.core.rememberInfiniteTransition(label = "spin")
    val angle by spin.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(2400, easing = androidx.compose.animation.core.LinearEasing)),
        label = "angle",
    )
    Row(Modifier.fillMaxWidth().heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CircularProgressIndicator(
            progress = { 0.3f }, modifier = Modifier.size(12.dp).graphicsLayer { rotationZ = angle }, strokeWidth = 2.dp,
        )
        Text("работает" + (duration?.let { " $it" } ?: ""), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Состояние сессии кружком (D-61): идёт — пульсирует цветом акцента,
 * готово — зелёный, ошибка — красный, ждёт — серый.
 */
@Composable
private fun StatusDot(status: com.dpsmpx.dpai.ui.SessionStatus) {
    val base = when (status) {
        com.dpsmpx.dpai.ui.SessionStatus.RUNNING -> MaterialTheme.colorScheme.primary
        com.dpsmpx.dpai.ui.SessionStatus.DONE -> toneColor(Tone.DONE)
        com.dpsmpx.dpai.ui.SessionStatus.ERROR -> MaterialTheme.colorScheme.error
        com.dpsmpx.dpai.ui.SessionStatus.IDLE -> MaterialTheme.colorScheme.outline
    }
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "dot")
    val scale by pulse.animateFloat(
        initialValue = 0.7f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(700), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "scale",
    )
    val k = if (status == com.dpsmpx.dpai.ui.SessionStatus.RUNNING) scale else 1f
    // Состояние — и словом для TalkBack, а не только цветом (AI:A-5).
    val word = when (status) {
        com.dpsmpx.dpai.ui.SessionStatus.RUNNING -> "идёт"
        com.dpsmpx.dpai.ui.SessionStatus.DONE -> "готово"
        com.dpsmpx.dpai.ui.SessionStatus.ERROR -> "ошибка"
        com.dpsmpx.dpai.ui.SessionStatus.IDLE -> "ждёт"
    }
    Box(Modifier.size(14.dp).semantics { stateDescription = word }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(12.dp * k).background(base.copy(alpha = if (status == com.dpsmpx.dpai.ui.SessionStatus.RUNNING) 0.5f + 0.5f * k else 1f), androidx.compose.foundation.shape.CircleShape))
    }
}

/** Имя сессии (D-61): пусто — снова название задачи. */
@Composable
private fun RenameSessionDialog(current: String, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(current) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Имя сессии") },
        text = { OutlinedTextField(name, { name = it.take(80) }, singleLine = true, label = { Text("Имя (пусто — название задачи)") }) },
        confirmButton = { TextButton(onClick = { onDone(name) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Отмена") } },
    )
}

/**
 * Ввод внизу чата (D-59, D-60): сообщение в сессию — сразу, если ход не
 * идёт; во время хода — в очередь задачи: ход, рассуждения и фоновые
 * процессы сессии не прерываются, сообщение уходит в ту же сессию после
 * хода. Остановка, свежая сессия, модель и усилие — здесь же.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ChatInput(screen: SessionScreen, model: DemoModel, maxHeight: androidx.compose.ui.unit.Dp) {
    val scope = rememberCoroutineScope()
    val keys = remember { com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM, com.dpsmpx.dpai.core.clock.RandomSource.secure()) }
    // Черновик — по сессии и вне окна: смена вкладки или сессии его не теряет (AI:A-13).
    val draftKey = Drafts.chat(screen.session.value)
    val restored by Drafts.chatRestored.collectAsState()
    var text by remember(draftKey, restored) { mutableStateOf(Drafts.get(draftKey).orEmpty()) }
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val attachments = rememberChatAttachments(screen.session.value, com.dpsmpx.dpai.notifications.UserRequest.MAX_TEXT,
        screen.task?.let { task -> { ChatProjectFiles.session(app, model, screen.session, task) } }, allowProjectReferences = true,
        session = screen, agentModel = model.takeUnless { com.dpsmpx.dpai.ui.SessionAction.STOP in screen.actions },
        copyDevice = screen.task?.let { task -> { place, file, existing, cancelled ->
            place.importDevice(app, model, screen.session, task, file, existing, cancelled)
        } })
    var modelName by remember(screen.session) { mutableStateOf("") }
    var effort by remember(screen.session) { mutableStateOf("") }
    var params by remember(screen.session) { mutableStateOf(false) }
    var showQueue by remember(screen.session) { mutableStateOf(false) }
    var showQueueArchives by remember(screen.session) { mutableStateOf(false) }
    if (showQueueArchives) screen.task?.let { task ->
        QueueArchivesDialog(screen.session, task, model) { showQueueArchives = false }
    }
    var confirmQueueRecovery by remember(screen.session) { mutableStateOf<String?>(null) }
    var status by remember(screen.session) { mutableStateOf<String?>(null) }
    var busy by remember(screen.session) { mutableStateOf(false) }
    val canSend = com.dpsmpx.dpai.ui.SessionAction.SEND in screen.actions
    val running = com.dpsmpx.dpai.ui.SessionAction.STOP in screen.actions
    val fresh = com.dpsmpx.dpai.ui.SessionAction.FRESH in screen.actions
    val afterCurrent = canSend && !fresh
    fun send(c: (String) -> Outcome<Command>, onCommit: () -> Unit = {}, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        attachments.error = null
        val key = keys.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
        scope.launch {
            try {
                val later = CompletableDeferred<Outcome<Any?>>()
                val accepted = withContext(Dispatchers.IO) {
                    c(key).then { command ->
                        model.command(command, onLater = { result ->
                            if (result.isSuccess) onCommit()
                            later.complete(result)
                        }).also { result -> if (result.isSuccess) onCommit() }
                    }
                }
                val result = if (Answers.queued(accepted)) {
                    status = accepted.diagnostics.first().message
                    later.await()
                } else accepted
                status = when (result) {
                    is Outcome.Success -> null.also { after() }
                    is Outcome.Failure -> "Не принято: ${result.diagnostics.first().message}"
                }
            } finally { busy = false }
        }
    }
    fun submit(fresh: Boolean) {
        if (screen.queueUnavailable) return
        val draft = text
        val name = modelName.ifEmpty { null }
        val depth = effort.ifEmpty { null }
        send({ key -> when (val message = attachments.cliSubmission(draft) { place, entries ->
            verifyChatReferences(app, place, entries)
        }) {
            is Outcome.Failure -> message
            is Outcome.Success -> Outcome.success(Command.SendToSession(
                screen.session, message.value.text.takeIf { it.isNotBlank() }, name, depth, fresh = fresh, key = key,
                afterCurrent = !fresh && afterCurrent, fileBinding = message.value.binding))
        } }) { text = ""; Drafts.set(draftKey, null); attachments.clear() }
    }
    val recovery = screen.queueRecovery
    if (showQueue && confirmQueueRecovery == null) {
        val revision = remember(screen.queued) { QueuedMessages.revision(screen.queued) }
        val canRestore = text.isBlank() && attachments.files.isEmpty() && !attachments.reading
        AlertDialog(
            onDismissRequest = { showQueue = false },
            title = { Text(stringResource(R.string.cli_queue_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    status?.let { DiagnosticText(it, style = MaterialTheme.typography.labelSmall) }
                    if (screen.queueUnavailable) {
                        Text(stringResource(R.string.cli_queue_unavailable), color = MaterialTheme.colorScheme.error)
                        if (recovery != null) {
                            if (recovery.rawOnly) {
                                Text(stringResource(R.string.cli_queue_recovery_raw))
                                Text(stringResource(R.string.cli_queue_recovery_raw_sizes,
                                    recovery.rawSizes.getOrNull(0)?.toString() ?: "—",
                                    recovery.rawSizes.getOrNull(1)?.toString() ?: "—",
                                    recovery.rawSizes.getOrNull(2)?.toString() ?: "—"),
                                    style = MaterialTheme.typography.labelSmall)
                            } else Text(pluralStringResource(R.plurals.cli_queue_recovery_summary, recovery.messages.size, recovery.messages.size))
                            LazyColumn(Modifier.heightIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(recovery.messages.size) { index ->
                                    val message = recovery.messages[index]
                                    Column {
                                        Text(Redactor.STANDARD.redact(message.text))
                                        message.fileBinding?.let { binding ->
                                            Text(stringResource(R.string.cli_queue_recovery_links, binding.paths.size),
                                                style = MaterialTheme.typography.labelSmall)
                                        }
                                        if (canRestore && message.fileBinding == null) {
                                            TextButton(enabled = !busy, onClick = {
                                                text = message.text
                                                Drafts.set(draftKey, message.text)
                                                modelName = message.model.orEmpty()
                                                effort = message.effort.orEmpty()
                                            }) { Text(stringResource(R.string.cli_queue_recovery_copy)) }
                                        }
                                    }
                                }
                            }
                            if (running) Text(stringResource(R.string.cli_queue_recovery_wait))
                            TextButton(enabled = !busy && !running, onClick = { confirmQueueRecovery = recovery.revision }) {
                                Text(stringResource(R.string.cli_queue_recovery_archive))
                            }
                        } else Text(stringResource(R.string.cli_queue_recovery_unreadable))
                    } else if (screen.queued.isEmpty()) Text(stringResource(R.string.cli_queue_empty))
                    LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(screen.queued.size) { index ->
                            val message = screen.queued[index]
                            Column {
                                Text(Redactor.STANDARD.redact(message.text), maxLines = 5, overflow = TextOverflow.Ellipsis)
                                message.fileBinding?.let { binding ->
                                    Text(stringResource(R.string.cli_queue_bound_files, binding.paths.size),
                                        style = MaterialTheme.typography.labelSmall)
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    fun withdraw(restore: Boolean) {
                                        send({ key -> Outcome.success(Command.WithdrawQueuedMessage(screen.session, revision, index, key)) },
                                            onCommit = { if (restore) Drafts.restoreChat(draftKey, message.text) }) {
                                            if (restore) {
                                                modelName = message.model.orEmpty()
                                                effort = message.effort.orEmpty()
                                                showQueue = false
                                            }
                                        }
                                    }
                                    if (canRestore && message.fileBinding == null) TextButton(enabled = !busy, onClick = { withdraw(true) }) {
                                        Text(stringResource(R.string.chat_return_to_draft))
                                    }
                                    TextButton(enabled = !busy, onClick = { withdraw(false) }) {
                                        Text(stringResource(R.string.cli_queue_withdraw))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showQueue = false }) { Text(stringResource(R.string.cli_queue_close)) } },
        )
    }
    confirmQueueRecovery?.let { revision ->
        AlertDialog(
            onDismissRequest = { confirmQueueRecovery = null },
            title = { Text(stringResource(R.string.cli_queue_recovery_title)) },
            text = { Text(stringResource(R.string.cli_queue_recovery_confirm)) },
            confirmButton = {
                TextButton(enabled = !busy && !running && recovery?.revision == revision, onClick = {
                    confirmQueueRecovery = null
                    send({ key -> Outcome.success(Command.AcknowledgeQueueRecovery(screen.session, revision, key)) }) {
                        showQueue = false
                    }
                }) { Text(stringResource(R.string.cli_queue_recovery_archive)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmQueueRecovery = null }) { Text(stringResource(R.string.cli_queue_close)) }
            },
        )
    }
    // «■» — с подтверждением и с тем, как продолжить (аудит удобства, A-13): одно касание ставило задачу на паузу.
    var confirmStop by remember(screen.session) { mutableStateOf(false) }
    if (params) {
        AlertDialog(
            onDismissRequest = { params = false },
            title = { Text("Модель и усилие") },
            text = {
                FlowRow(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Параметры — текущего исполнителя; длинный список не вытесняет ввод и остановку.
                    for (m in listOf("") + com.dpsmpx.dpai.ui.ExecutorOptions.models(screen.executor)) {
                        androidx.compose.material3.FilterChip(selected = modelName == m, onClick = { modelName = m }, label = { Text(m.ifEmpty { "модель задачи" }) })
                    }
                    for (e in com.dpsmpx.dpai.ui.ExecutorOptions.efforts(screen.executor).let { if (it.isEmpty()) it else listOf("") + it }) {
                        androidx.compose.material3.FilterChip(selected = effort == e, onClick = { effort = e }, label = { Text(e.ifEmpty { "усилие задачи" }) })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { params = false }) { Text("Готово") } },
        )
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Остановить ход?") },
            text = { Text("Ход остановится, задача встанет на паузу. Продолжить — «Продолжить» в листе задачи («⚙») или сообщением сюда.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    send({ k -> Outcome.success(Command.StopSession(screen.session, k)) })
                }) { Text("Остановить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Отмена") } },
        )
    }
    Column {
        (attachments.error ?: status)?.let { DiagnosticText(it, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        com.dpsmpx.dpai.chatui.ChatComposer(
            voiceKey = draftKey,
            value = text, onValueChange = { text = it; Drafts.set(draftKey, it) }, canEdit = canSend && !busy, canSend = canSend && !busy && !attachments.reading && !screen.queueUnavailable,
            queued = afterCurrent, maxHeight = maxHeight, hasAttachments = attachments.files.isNotEmpty(),
            onAttach = attachments.pick.takeIf { canSend && !busy && !attachments.reading },
            attachments = { ChatAttachmentChips(attachments, enabled = !busy) },
            placeholder = if (canSend) null else screen.noSend,
            onStop = if (running && !busy) ({ confirmStop = true }) else null,
            onSend = { submit(false) },
            actions = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (screen.queueUnavailable || screen.queued.isNotEmpty()) TextButton(enabled = !busy, onClick = { showQueue = true }) {
                        Text(if (screen.queueUnavailable) stringResource(R.string.cli_queue_problem)
                            else stringResource(R.string.cli_queue_count, screen.queued.size))
                    }
                    if (screen.task != null) TextButton(enabled = !busy, onClick = { showQueueArchives = true }) {
                        Text(stringResource(R.string.cli_queue_archives))
                    }
                    val tunable = com.dpsmpx.dpai.ui.ExecutorOptions.models(screen.executor).isNotEmpty() || com.dpsmpx.dpai.ui.ExecutorOptions.efforts(screen.executor).isNotEmpty()
                    if (tunable) TextButton(onClick = { params = true }) { Text("Модель и усилие") }
                    if (fresh) TextButton(enabled = !busy && !attachments.reading && !screen.queueUnavailable, onClick = { submit(true) }) { Text("Свежая сессия") }
                }
            },
        )
    }

}

@Composable
private fun BoardPane(board: TaskBoard, model: DemoModel, archived: Int, onSession: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var showArchived by remember { mutableStateOf(model.showArchived) }
    var opened by remember { mutableStateOf<com.dpsmpx.dpai.core.ids.TaskId?>(null) }
    // Снизу — место плавающей «Новой задаче» (AI:A-6): последняя карточка не прячется под ней.
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = FAB_ROOM), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Экосистема (ТЗ, §43–§46; политика авто-задач — D-106) — здесь и в окне «Новой задачи» (AI:A-6).
        // Архив (D-42): завершённые — с доски, история в журнале остаётся.
        item(key = "archive") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val undo = LocalUndo.current
                TextButton(onClick = {
                    // Отклик и «Отменить» (AI:A-26): сколько убрано — снэкбаром, отмена возвращает те же задачи.
                    scope.launch {
                        val (ids, r) = withContext(Dispatchers.IO) {
                            val before = model.liveOrchestrator()?.tasks?.tasks?.values?.filter { it.terminal && !it.archived }?.map { it.id }.orEmpty()
                            before to model.command(com.dpsmpx.dpai.orchestrator.commands.Command.ArchiveFinished())
                        }
                        val n = (r as? Outcome.Success)?.value as? Int
                        when {
                            Answers.queued(r) -> undo?.say("Уберу после текущего шага контура")
                            r is Outcome.Failure -> undo?.say("Не убрано: ${r.diagnostics.first().message}")
                            n == 0 -> undo?.say("Завершённых нет")
                            ids.isNotEmpty() && undo != null -> undo.revertible("Убрано: ${n ?: ids.size}") {
                                ids.forEach { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.Archive(it, archived = false)) }
                            }
                            else -> undo?.say("Убрано: ${n ?: "?"}")
                        }
                    }
                }) { Text("Убрать завершённые") }
                // Вся надпись с переключателем — одна цель нажатия (на Redmi нажимали надпись — ничего).
                Row(
                    Modifier.weight(1f).toggleable(value = showArchived, role = androidx.compose.ui.semantics.Role.Switch) {
                        showArchived = it
                        model.showArchived = it
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Показать архив ($archived)", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    androidx.compose.material3.Switch(checked = showArchived, onCheckedChange = null)
                }
            }
        }
        board.columns.forEach { col ->
            item(key = "h:${col.title}") { Text("${col.title} (${col.cards.size})", style = MaterialTheme.typography.titleMedium) }
            // Нажатие — сразу чат задачи (D-62); сессий ещё не было — лист задачи.
            items(col.cards, key = { it.id.value }) { c ->
                TaskRow(c, Modifier.clickable { model.sessionOf(c.id)?.let { s -> onSession(s.value) } ?: run { opened = c.id } })
            }
        }
    }
    opened?.let { t -> TaskSheet(model, t, onSession = { s -> opened = null; onSession(s) }) { opened = null } }
}

/**
 * Глобальный поиск (ТЗ, §75): ищет после паузы ввода, а не на каждую букву;
 * найденное — по видам, касание ведёт к сущности ([onOpen]). Чего поиск не
 * видел (события во время такта, старые сегменты журнала), сказано над
 * списком (D-05).
 */
@Composable
private fun SearchDialog(model: DemoModel, onDone: () -> Unit, onOpen: (com.dpsmpx.dpai.notifications.DeepLink) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var result by remember { mutableStateOf<com.dpsmpx.dpai.ui.GlobalSearch.Result?>(null) }
    var unavailable by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(query) {
        if (query.trim().length < com.dpsmpx.dpai.ui.GlobalSearch.MIN_QUERY) {
            result = null
            unavailable = false
            busy = false
            return@LaunchedEffect
        }
        delay(SEARCH_PAUSE_MS)
        busy = true
        try {
            val r = withContext(Dispatchers.IO) { model.search(query) }
            unavailable = r == null
            result = r
        } finally {
            // Отменённый поиск (запрос изменился) не снимает «Ищу…» у следующего — его снимет тот сам.
            if (coroutineContext.isActive) busy = false
        }
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Поиск") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(query, { query = it }, label = { Text("Задача, сессия, ветка, коммит, код…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                when {
                    busy -> Text("Ищу…", style = MaterialTheme.typography.bodySmall)
                    unavailable -> Text("Контур ещё не запущен — искать негде.", style = MaterialTheme.typography.bodySmall)
                    result?.hits?.isEmpty() == true -> Text("Ничего не найдено.", style = MaterialTheme.typography.bodySmall)
                }
                val r = result
                if (r != null) {
                    LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(r.notes) { n -> Text(n, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        r.hits.groupBy { it.kind }.forEach { (kind, hits) ->
                            item(key = "h:${kind.name}") {
                                val more = r.more[kind]?.let { " и ещё $it" } ?: ""
                                Text("${kind.label} (${hits.size}$more)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
                            }
                            items(hits) { h ->
                                // Системное событие ведёт к самому событию — экрана события нет, касание ничего не делает.
                                val link = h.link?.takeIf { it.kind != com.dpsmpx.dpai.notifications.DeepLink.Kind.EVENT }
                                Column(Modifier.fillMaxWidth().then(if (link != null) Modifier.clickable { onOpen(link) } else Modifier).padding(vertical = 2.dp)) {
                                    Text(h.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                    DiagnosticText(h.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("Закрыть") } },
    )
}

/**
 * Новая задача контроллеру: название и цель — что Claude должен сделать
 * (ТЗ, §21); под «Дополнительно» — приоритет, класс, модель, усилие,
 * предел хода, ревью (D-73), область (ТЗ, §31) и зависимости (D-42, п. 1).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun NewTaskDialog(model: DemoModel, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val planProject = remember(model) { model.projects().current?.project }
    val noPlanProject = stringResource(R.string.task_plan_no_project)
    var title by rememberSaveable { mutableStateOf("") }
    var objective by rememberSaveable { mutableStateOf("") }
    // Всё, что задаётся при создании (D-42, п. 1), — под «Дополнительно»: обычно хватает названия и цели.
    var more by remember { mutableStateOf(false) }
    var priority by remember { mutableStateOf(com.dpsmpx.dpai.tasks.Priority.NORMAL) }
    var taskClass by remember { mutableStateOf(com.dpsmpx.dpai.tasks.TaskClass.NORMAL_ENGINEERING) }
    var minimumDifficulty by remember { mutableStateOf(com.dpsmpx.dpai.tasks.TaskDifficulty.TRIVIAL) }
    var modelName by remember { mutableStateOf("") }
    var effort by remember { mutableStateOf("") }
    var budget by remember { mutableStateOf("") }
    var paths by remember { mutableStateOf("") }
    var deps by remember { mutableStateOf(setOf<com.dpsmpx.dpai.core.ids.TaskId>()) }
    var reviews by remember { mutableStateOf(setOf<com.dpsmpx.dpai.tasks.ReviewRole>()) }
    var executor by remember { mutableStateOf(com.dpsmpx.dpai.core.ids.Executor.CLAUDE) }
    var reviewer by remember { mutableStateOf<com.dpsmpx.dpai.core.ids.Executor?>(null) }
    var routeApi by remember { mutableStateOf(false) }
    var apiRole by remember { mutableStateOf(com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER) }
    var routingFacts by remember(title, objective, paths, deps, minimumDifficulty, taskClass, executor) { mutableStateOf(com.dpsmpx.dpai.tasks.TaskFactsDraft()) }
    val choices = remember { model.dependencyChoices() }
    // Ключ нажатия (D-42): повтор «Поставить» в этом диалоге — та же задача, а не вторая.
    val keys = remember { com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM, com.dpsmpx.dpai.core.clock.RandomSource.secure()) }
    // После настоящего отказа ключ новый: исправленная задача — новая команда, а не «уже исполнена: отказ».
    var key by remember { mutableStateOf(keys.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value) }
    var error by remember { mutableStateOf<String?>(null) }
    var planMode by rememberSaveable { mutableStateOf(false) }
    var planParallel by rememberSaveable { mutableStateOf(false) }
    var planText by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<Command.AddTaskPlan?>(null) }
    // Второе нажатие, пока первое ставит задачу, не создаёт дубль (два хода Claude с одной целью).
    var busy by remember { mutableStateOf(false) }
    fun submit(confirmed: Command.AddTaskPlan? = null) {
        if (busy) return
        error = null
        busy = true
        scope.launch {
            val r = if (confirmed != null) {
                withContext(Dispatchers.IO) { model.command(confirmed) }
            } else {
                val steps = if (planMode) when (val parsed = TaskPlan.parse(planText)) {
                    is Outcome.Failure -> {
                        error = parsed.diagnostics.first().message
                        busy = false
                        return@launch
                    }
                    is Outcome.Success -> parsed.value
                } else emptyList()
                val form = com.dpsmpx.dpai.ui.NewTaskForm.command(
                    title, objective, key, priority,
                    // Скрытое не уходит в политику: класс — только у Claude, усилие — не у Gemini (AI:A-10).
                    if (com.dpsmpx.dpai.ui.ExecutorOptions.hasClass(executor)) taskClass else com.dpsmpx.dpai.tasks.TaskClass.NORMAL_ENGINEERING,
                    modelName, effort.takeIf { routeApi || com.dpsmpx.dpai.ui.ExecutorOptions.efforts(executor).isNotEmpty() }.orEmpty(),
                    budget, paths.ifBlank { steps.flatMap { it.scope }.distinct().joinToString(",") },
                    deps, reviews, executor, reviewer, minimumDifficulty, routingFacts, routeApi, apiRole,
                )
                when (form) {
                    is Outcome.Failure -> form
                    is Outcome.Success -> if (!planMode) {
                        withContext(Dispatchers.IO) { model.addTask(form.value) }
                    } else {
                        val project = planProject
                        if (project == null || model.projects().current?.project != project) {
                            Outcome.failure(DiagCode.STATE_CONFLICT, noPlanProject)
                        } else {
                            preview = Command.AddTaskPlan(project, form.value, steps, key, planParallel)
                            busy = false
                            return@launch
                        }
                    }
                }
            }
            when (r) {
                is Outcome.Failure -> {
                    val d = r.diagnostics.first()
                    // «В очереди» — команда применится в такте: окно закрывается, задача появится на доске.
                    if (d.code == com.dpsmpx.dpai.core.diagnostics.DiagCode.COMMAND_QUEUED) {
                        onDone()
                    } else {
                        error = d.message
                        key = keys.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
                    }
                }
                is Outcome.Success -> onDone()
            }
            busy = false
        }
    }
    // Во весь экран (AI:A-9): «×», название и «Поставить» сверху; «Дополнительно» — как прежде.
    FullScreenDialog(
        onDismissRequest = onDone,
        title = "Новая задача",
        action = { TextButton(enabled = !busy, onClick = { submit() }) {
            Text(if (busy) "Ставлю…" else if (planMode) stringResource(R.string.task_plan_preview) else "Поставить")
        } },
    ) {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(objective, { objective = it }, label = { Text("Что сделать") }, minLines = 3)
                if (planProject != null) {
                    androidx.compose.material3.FilterChip(selected = planMode, onClick = { planMode = !planMode },
                        label = { Text(stringResource(R.string.task_plan_mode)) })
                    if (planMode) {
                        OutlinedTextField(planText, { planText = it.take(TaskPlan.MAX_DRAFT) }, modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.task_plan_steps)) }, minLines = 3, maxLines = 8,
                            supportingText = { Text(stringResource(R.string.task_plan_format)) })
                        TaskPlanSuggestion(title, objective, paths) { planText = it }
                        androidx.compose.material3.FilterChip(selected = planParallel, onClick = { planParallel = !planParallel },
                            label = { Text(stringResource(R.string.task_plan_allow_parallel)) })
                    }
                }
                TextButton(onClick = { more = !more }) { Text(if (more) "Дополнительно ▾" else "Дополнительно ▸") }
                if (more) {
                    Text("Приоритет", style = MaterialTheme.typography.labelSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (p in com.dpsmpx.dpai.tasks.Priority.entries) {
                            androidx.compose.material3.FilterChip(selected = priority == p, onClick = { priority = p }, label = { Text(Words.priority(p.name)) })
                        }
                    }
                    // Исполнитель задачи и ревью (D-100): у предела — следующий по кругу с контекстом.
                    // Он — первым: от него зависят класс, модель и усилие ниже (AI:A-10).
                    Text("Исполнитель", style = MaterialTheme.typography.labelSmall)
                    androidx.compose.material3.FilterChip(selected = routeApi, onClick = {
                        routeApi = !routeApi
                        modelName = ""
                        effort = ""
                        if (!routeApi) apiRole = com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER
                    }, label = { Text(stringResource(R.string.api_task_route)) })
                    if (routeApi) {
                        Text(stringResource(R.string.api_task_consent), style = MaterialTheme.typography.bodySmall)
                        ApiTaskRolePicker(apiRole) { apiRole = it }
                        OutlinedTextField(modelName, { modelName = it }, label = { Text(stringResource(R.string.api_task_exact_model)) }, singleLine = true)
                        OutlinedTextField(effort, { effort = it }, label = { Text(stringResource(R.string.api_task_effort)) }, singleLine = true)
                    }
                    if (!routeApi) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (x in com.dpsmpx.dpai.core.ids.Executor.entries) {
                            androidx.compose.material3.FilterChip(selected = executor == x, onClick = { executor = x }, label = { Text(x.title) })
                        }
                    }
                    if (com.dpsmpx.dpai.ui.ExecutorOptions.hasClass(executor)) {
                        Text("Класс — какую модель брать", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (c in com.dpsmpx.dpai.tasks.TaskClass.entries) {
                                androidx.compose.material3.FilterChip(selected = taskClass == c, onClick = { taskClass = c }, label = { Text(Words.taskClass(c.name)) })
                            }
                        }
                    }
                    // Модель и усилие — выбором из вариантов исполнителя (AI:A-9, A-10); свободным текстом — только модель Codex и Gemini.
                    val models = com.dpsmpx.dpai.ui.ExecutorOptions.models(executor)
                    if (models.isNotEmpty()) {
                        Pick("Модель", modelName.ifEmpty { "по классу" }, listOf("" to "по классу") + models.map { it to it }) { modelName = it }
                    } else {
                        OutlinedTextField(modelName, { modelName = it }, label = { Text(com.dpsmpx.dpai.ui.ExecutorOptions.modelHint(executor)) }, singleLine = true)
                    }
                    if (com.dpsmpx.dpai.ui.ExecutorOptions.efforts(executor).isNotEmpty()) {
                        val byClass = if (com.dpsmpx.dpai.ui.ExecutorOptions.hasClass(executor)) "по классу" else "по умолчанию"
                        Pick("Усилие", effort.ifEmpty { byClass }, listOf("" to byClass) + com.dpsmpx.dpai.ui.ExecutorOptions.efforts(executor).map { it to it }) { effort = it }
                    }
                    }
                    OutlinedTextField(budget, { budget = it }, label = { Text("Предел стоимости хода, $ (пусто — без предела)") }, singleLine = true)
                    ReviewChips(reviews) { reviews = it }
                    if (reviews.isNotEmpty()) {
                        Text("Ревьюер", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            androidx.compose.material3.FilterChip(selected = reviewer == null, onClick = { reviewer = null }, label = {
                                Text(if (routeApi) stringResource(R.string.api_task_review_route) else "как задача")
                            })
                            for (x in com.dpsmpx.dpai.core.ids.Executor.entries) {
                                androidx.compose.material3.FilterChip(selected = reviewer == x, onClick = { reviewer = x }, label = { Text(x.title) })
                            }
                        }
                    }
                    OutlinedTextField(paths, { paths = it }, label = { Text("Область: пути в репозитории, через запятую или с новой строки") }, minLines = 2)
                    TaskDifficultyPreview(model, paths, minimumDifficulty, { minimumDifficulty = it },
                        if (com.dpsmpx.dpai.ui.ExecutorOptions.hasClass(executor)) taskClass else com.dpsmpx.dpai.tasks.TaskClass.NORMAL_ENGINEERING,
                        !busy, routingFacts, { routingFacts = it }, apiRole)
                    if (choices.isNotEmpty()) {
                        Text("Зависит от (начнётся после них)", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (c in choices) {
                                androidx.compose.material3.FilterChip(
                                    selected = c.id in deps,
                                    onClick = { deps = if (c.id in deps) deps - c.id else deps + c.id },
                                    label = { Text(c.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp)) },
                                )
                            }
                        }
                    }
                }
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
    }
    preview?.let { plan ->
        val checkedSchedule = remember(plan) { TaskPlan.schedule(plan.steps, plan.base.scope, plan.parallel) }
        val schedule = checkedSchedule.valueOrNull().orEmpty()
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(stringResource(R.string.task_plan_preview)) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (plan.parallel) R.string.task_plan_parallel else R.string.task_plan_sequential))
                    checkedSchedule.errors.firstOrNull()?.let { DiagnosticText(it.message, color = MaterialTheme.colorScheme.error) }
                    schedule.forEachIndexed { index, step ->
                        Text("${index + 1}. ${step.title}")
                        if (step.scope.isNotEmpty()) {
                            Text(step.scope.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        }
                        if (step.after.isNotEmpty()) {
                            val prerequisites = schedule.filter { it.slug in step.after }.joinToString(", ") { it.title }
                            Text(stringResource(R.string.task_plan_after, prerequisites), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = {
                TextButton(enabled = checkedSchedule is Outcome.Success, onClick = { preview = null; submit(plan) }) {
                    Text(androidx.compose.ui.res.pluralStringResource(R.plurals.task_plan_confirm, plan.steps.size, plan.steps.size))
                }
            },
        )
    }
}

@Composable
internal fun ApiTaskRolePicker(role: com.dpsmpx.dpai.accounts.ModelRole, select: (com.dpsmpx.dpai.accounts.ModelRole) -> Unit) {
    val choices = com.dpsmpx.dpai.tasks.TaskPolicy.API_TASK_ROLES.map { it.name to stringResource(apiTaskRoleLabel(it)) }
    Pick(stringResource(R.string.api_task_role), stringResource(apiTaskRoleLabel(role)), choices) {
        select(com.dpsmpx.dpai.accounts.ModelRole.valueOf(it))
    }
}

private fun apiTaskRoleLabel(role: com.dpsmpx.dpai.accounts.ModelRole): Int = when (role) {
    com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER -> R.string.api_task_implementer
    com.dpsmpx.dpai.accounts.ModelRole.ARCHITECT -> R.string.api_task_architect
    com.dpsmpx.dpai.accounts.ModelRole.RESEARCHER -> R.string.api_task_researcher
    com.dpsmpx.dpai.accounts.ModelRole.DEBUGGER -> R.string.api_task_debugger
    com.dpsmpx.dpai.accounts.ModelRole.COORDINATOR -> R.string.api_task_coordinator
    com.dpsmpx.dpai.accounts.ModelRole.REVIEWER, com.dpsmpx.dpai.accounts.ModelRole.AUDITOR -> R.string.api_task_review_route
}

/** Выбор из вариантов (AI:A-9, A-10): «Подпись: выбранное ▾», меню — по касанию. */
@Composable
internal fun Pick(label: String, current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        androidx.compose.material3.OutlinedButton(onClick = { open = true }) { Text("$label: $current ▾", maxLines = 1) }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((value, title) in options) androidx.compose.material3.DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onPick(value) })
        }
    }
}

/**
 * Подтверждение опасного ответа из уведомления и окна поверх приложений
 * (D-44, D-104): текст — из ждущего запроса оркестратора, а не из намерения;
 * запрос уже закрыт — сказать; вход приложения нужен — не применять.
 */
@Composable
private fun ConfirmDialog(model: DemoModel, requests: List<RequestCard>, uri: String, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val action = com.dpsmpx.dpai.notifications.RequestAction.parse(uri).valueOrNull()
    val card = requests.firstOrNull { it.id == action?.request }
    val button = card?.buttons?.firstOrNull { it.uri == uri }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (button != null) "Подтвердить: ${button.label}?" else "Запрос уже не ждёт ответа") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (card != null) {
                    Text(card.title, fontWeight = FontWeight.Bold)
                    Text(card.body, style = MaterialTheme.typography.bodySmall)
                    Text(card.origin, style = MaterialTheme.typography.labelSmall)
                } else {
                    Text("Он отвечен, истёк или снят.", style = MaterialTheme.typography.bodySmall)
                }
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (card != null && button != null) {
                TextButton(enabled = !busy, onClick = {
                    // Запас к входу приложения (D-104): диалог — своё окно, экран входа мог его не закрыть.
                    if ((context as? DpaiApplication)?.loginNeeded() == true) {
                        error = "Нужен вход по PIN: войдите и подтвердите снова"
                        return@TextButton
                    }
                    error = null
                    busy = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { Answers.apply(context, card.id.value, uri, null, button.label, "app") }
                        // Принято в журнал (D-94) — тоже готово: итог придёт уведомлением.
                        if (r is Outcome.Success || Answers.queued(r)) onDone() else error = (r as Outcome.Failure).diagnostics.first().message
                        busy = false
                    }
                }) { Text(if (busy) "Применяю…" else button.label, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = { TextButton(onClick = onDone) { Text("Отмена") } },
    )
}

@Composable
private fun TaskRow(card: TaskCard, modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth().padding(start = (card.level * 16).dp)) {
        Column(Modifier.padding(10.dp)) {
            Row {
                // Имя, заданное человеком в окне сессии (D-61), — и на карточке.
                Text(SessionNames.name(androidx.compose.ui.platform.LocalContext.current, card.id) ?: card.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Слово, а не идентификатор: `COMPLETION_UNVERIFIED` человеку ничего не говорит (D-88, U-3).
                Text(Words.task(card.state) + if (card.held) " · пауза" else "", color = toneColor(card.tone), style = MaterialTheme.typography.labelMedium)
            }
            Text(
                "приоритет ${Words.priority(card.priority)}" + if (card.dependsOn.isEmpty()) "" else " · ждёт: ${card.dependsOn.joinToString()}",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/**
 * Подписка на сводке (D-42, D-45): загрузка окон «5 ч» и «неделя» со
 * временем сброса и порог «у предела» — выше него несрочные задачи ждут
 * сброса окна, а контур экономит (D-40).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun LimitsCard(l: com.dpsmpx.dpai.ui.SubscriptionLimits, model: DemoModel) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(l.label + if (l.near) " · у предела" else "", fontWeight = FontWeight.Bold, color = if (l.near) toneColor(Tone.WARNING) else Color.Unspecified)
            for (w in l.windows) {
                Text("${w.window}: ${w.percent}${w.reset?.let { " · сброс $it" } ?: ""}", color = toneColor(w.tone), style = MaterialTheme.typography.bodySmall)
            }
            var usage by remember { mutableStateOf(model.usageState()) }
            Poll(periodMs = 1000) { usage = model.usageState() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val (refreshing, at) = usage
                Text(
                    when {
                        refreshing -> "Обновляю…"
                        at != null -> "Обновлено в ${java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(com.dpsmpx.dpai.core.clock.DisplayZone.current).format(java.time.Instant.ofEpochMilli(at.epochMillis))}"
                        else -> "Из последнего хода"
                    },
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                )
                TextButton(enabled = !refreshing, onClick = { scope.launch { withContext(Dispatchers.IO) { model.refreshUsage() } } }) { Text("Обновить") }
            }
            // Намерения (D-57): выбор виден сразу и применится, когда контур освободится.
            var tick by remember { mutableStateOf(0) }
            val wantNear = remember(tick, l) { model.desired(com.dpsmpx.dpai.orchestrator.commands.Command.SetNearPercent(l.subscription, l.nearPercent)) as? com.dpsmpx.dpai.orchestrator.commands.Command.SetNearPercent }
            val wantRotation = remember(tick, l) { model.desired(com.dpsmpx.dpai.orchestrator.commands.Command.SetRotation(l.subscription, l.rotation)) as? com.dpsmpx.dpai.orchestrator.commands.Command.SetRotation }
            // Порог и передачу меняют редко — одной строкой с раскрытием (AI:A-6); D-65: они на сводке, у подписки.
            var setting by rememberSaveable(l.subscription.value) { mutableStateOf(false) }
            val near = wantNear?.percent ?: l.nearPercent
            val rotation = wantRotation?.allowed ?: l.rotation
            Text(
                "Порог $near %" + (if (rotation) " · берёт чужие задачи" else "") + (if (wantNear != null || wantRotation != null) " · применится" else "") + if (setting) " ▾" else " ▸",
                Modifier.fillMaxWidth().clickable { setting = !setting }.padding(vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium,
            )
            if (setting) Text("Порог «у предела»: выше — несрочные задачи ждут сброса окна, чужие задачи сюда не передаются", style = MaterialTheme.typography.labelSmall)
            if (setting) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (p in listOf(50, 60, 70, 80, 90, 95, 100)) {
                    androidx.compose.material3.FilterChip(selected = (wantNear?.percent ?: l.nearPercent) == p, onClick = {
                        scope.launch {
                            status = when (val r = withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.SetNearPercent(l.subscription, p)) }) {
                                is Outcome.Success -> null
                                is Outcome.Failure -> "Не принято: ${r.diagnostics.first().message}"
                            }
                            tick++
                        }
                    }, label = { Text("$p %") })
                }
            }
            // Передача задач при пределе (D-56): подписка берёт задачи других подписок, упёршихся в 5 ч или неделю.
            if (setting) {
                SwitchRow(wantRotation?.allowed ?: l.rotation, onChange = { on ->
                    scope.launch {
                        status = when (val r = withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.SetRotation(l.subscription, on)) }) {
                            is Outcome.Success -> null
                            is Outcome.Failure -> "Не принято: ${r.diagnostics.first().message}"
                        }
                        tick++
                    }
                }) {
                    Text("Брать задачи подписок у предела (с handoff)" + if (wantRotation != null) " · применится" else "", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                }
            }
            status?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

/** Место под плавающей кнопкой «Новая задача» внизу списков (AI:A-6). */
private val FAB_ROOM = 88.dp

/**
 * Подпись значка — долгим нажатием (D-112): подсказка Material 3 над значком;
 * касание проходит к самому значку.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Labeled(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.material3.TooltipBox(
        positionProvider = androidx.compose.material3.TooltipDefaults.rememberTooltipPositionProvider(androidx.compose.material3.TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = androidx.compose.material3.rememberTooltipState(),
        modifier = modifier,
        content = content,
    )
}


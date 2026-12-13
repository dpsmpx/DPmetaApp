package com.dpsmpx.dpai.android

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.StudioBar
import com.dpsmpx.dpai.chatui.StudioDrawerItem
import com.dpsmpx.dpai.chatui.StudioDrawerSheet
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.ui.AI_SETTINGS_TITLE
import com.dpsmpx.dpai.ui.AiTab
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

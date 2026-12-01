package com.dpsmpx.dpmeta.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import com.dpsmpx.dpai.ui.LinkTaps
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.produceState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import com.dpsmpx.dpai.chatui.ChatPollCard
import com.dpsmpx.dpai.core.chat.PollQuestion
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.OperationId
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import kotlinx.coroutines.launch
import androidx.core.net.toUri
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.app.R
import com.dpsmpx.dpmeta.actions.ActionEntry
import com.dpsmpx.dpmeta.actions.ActionKind
import com.dpsmpx.dpmeta.actions.ActionResult
import com.dpsmpx.dpmeta.actions.ActionStatus
import com.dpsmpx.dpmeta.app.screens.PullActions
import com.dpsmpx.dpmeta.app.screens.BranchActions
import com.dpsmpx.dpmeta.app.screens.IdeOpen
import com.dpsmpx.dpmeta.app.screens.IssueActions
import com.dpsmpx.dpmeta.app.screens.PublishActions
import com.dpsmpx.dpmeta.app.screens.EditActions
import com.dpsmpx.dpmeta.app.screens.LineDiff
import com.dpsmpx.dpmeta.app.screens.RouteActions
import com.dpsmpx.dpmeta.app.screens.AskActions
import com.dpsmpx.dpmeta.app.data.AskSession
import com.dpsmpx.dpmeta.app.data.CommandSession
import com.dpsmpx.dpmeta.app.screens.CommandActions
import com.dpsmpx.dpmeta.formats.CommandSpec
import com.dpsmpx.dpmeta.github.PullDetail
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.collectAsState
import com.dpsmpx.dpmeta.app.screens.Links
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.app.screens.Screens.DevTab
import com.dpsmpx.dpmeta.app.screens.Screens.Section
import com.dpsmpx.dpmeta.app.screens.Stats
import com.dpsmpx.dpmeta.github.GitHub
import com.dpsmpx.dpmeta.metrics.EcosystemState
import com.dpsmpx.dpmeta.metrics.Feed
import com.dpsmpx.dpmeta.metrics.FeedEvent
import com.dpsmpx.dpmeta.metrics.MetricPoint

/** Отступы пульта (ТЗ, §9). Цвета — не здесь: тема приложения одна (D-74), смысловые — `AppPalette`. */
object Tokens {
    val gap = 12.dp
}

/**
 * Тема пульта — та же, что у «AI» (D-115; D-74; UX-5): нейтральные цвета прототипа и
 * акцент из «Оформления» (файл `UiLook.PREFS`, общий с «AI»); «Обои телефона» —
 * цвета обоев (Android 12+). Тема, размер текста и плотность — оттуда же.
 */
private val LocalPultLook = androidx.compose.runtime.staticCompositionLocalOf { com.dpsmpx.dpai.ui.UiLook() }

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PultTheme(content: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val prefs = remember(context) { context.getSharedPreferences(com.dpsmpx.dpai.ui.UiLook.PREFS, android.content.Context.MODE_PRIVATE) }
    var look by remember { mutableStateOf(com.dpsmpx.dpai.ui.UiLook.fromMap(prefs.all)) }
    androidx.compose.runtime.DisposableEffect(prefs) {
        // Слушатель держится ссылкой: SharedPreferences хранит слабую.
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { p, _ -> look = com.dpsmpx.dpai.ui.UiLook.fromMap(p.all) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val dark = look.dark(isSystemInDarkTheme())
    val adaptive = if (look.accent == com.dpsmpx.dpai.ui.UiLook.Accent.WALLPAPER && android.os.Build.VERSION.SDK_INT >= 31) {
        val dynamic = if (dark) androidx.compose.material3.dynamicDarkColorScheme(context) else androidx.compose.material3.dynamicLightColorScheme(context)
        dynamic.primary.toArgb().toLong() and 0xffffffffL
    } else null
    val scheme = schemeOf(look.palette(dark, adaptive), dark)
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) {
        androidx.compose.runtime.SideEffect {
            // Значки строки состояния — под выбранную тему, а не под тему телефона.
            (view.context as? android.app.Activity)?.window?.let { w ->
                androidx.core.view.WindowCompat.getInsetsController(w, view).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }
    val d = androidx.compose.ui.platform.LocalDensity.current
    // Плотность сжимает dp, размер текста — только sp (как у «AI»).
    val density = androidx.compose.ui.unit.Density(d.density * look.density.factor, d.fontScale * look.text.factor / look.density.factor)
    val original = androidx.compose.ui.platform.LocalViewConfiguration.current
    val minimum = (48f / look.density.factor).dp
    val config = remember(original, minimum) { object : androidx.compose.ui.platform.ViewConfiguration by original {
        override val minimumTouchTargetSize = androidx.compose.ui.unit.DpSize(minimum, minimum)
    } }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density,
        LocalPultLook provides look, androidx.compose.ui.platform.LocalViewConfiguration provides config,
        androidx.compose.material3.LocalMinimumInteractiveComponentSize provides minimum) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/**
 * Схема Material 3 из ролей `AppPalette.Scheme`. Копия `schemeOf` оболочки «AI»
 * (`dpai/android/…/Look.kt`, пульт от неё не зависит): новая роль — в обе.
 */
private fun schemeOf(p: com.dpsmpx.dpai.ui.AppPalette.Scheme, dark: Boolean): ColorScheme {
    fun c(v: Long) = Color(v)
    return if (dark) {
        darkColorScheme(
            primary = c(p.primary), onPrimary = c(p.onPrimary), primaryContainer = c(p.primaryContainer), onPrimaryContainer = c(p.onPrimaryContainer),
            secondary = c(p.secondary), onSecondary = c(p.onSecondary), secondaryContainer = c(p.secondaryContainer), onSecondaryContainer = c(p.onSecondaryContainer),
            tertiary = c(p.tertiary), onTertiary = c(p.onTertiary), tertiaryContainer = c(p.tertiaryContainer), onTertiaryContainer = c(p.onTertiaryContainer),
            background = c(p.background), onBackground = c(p.onBackground), surface = c(p.surface), onSurface = c(p.onSurface),
            surfaceVariant = c(p.surfaceVariant), onSurfaceVariant = c(p.onSurfaceVariant), outline = c(p.outline), outlineVariant = c(p.outlineVariant),
            error = c(p.error), onError = c(p.onError), errorContainer = c(p.errorContainer), onErrorContainer = c(p.onErrorContainer),
            surfaceContainerLowest = c(p.surfaceContainerLowest), surfaceContainerLow = c(p.surfaceContainerLow), surfaceContainer = c(p.surfaceContainer),
            surfaceContainerHigh = c(p.surfaceContainerHigh), surfaceContainerHighest = c(p.surfaceContainerHighest),
            inverseSurface = c(p.inverseSurface), inverseOnSurface = c(p.inverseOnSurface), inversePrimary = c(p.inversePrimary),
        )
    } else {
        lightColorScheme(
            primary = c(p.primary), onPrimary = c(p.onPrimary), primaryContainer = c(p.primaryContainer), onPrimaryContainer = c(p.onPrimaryContainer),
            secondary = c(p.secondary), onSecondary = c(p.onSecondary), secondaryContainer = c(p.secondaryContainer), onSecondaryContainer = c(p.onSecondaryContainer),
            tertiary = c(p.tertiary), onTertiary = c(p.onTertiary), tertiaryContainer = c(p.tertiaryContainer), onTertiaryContainer = c(p.onTertiaryContainer),
            background = c(p.background), onBackground = c(p.onBackground), surface = c(p.surface), onSurface = c(p.onSurface),
            surfaceVariant = c(p.surfaceVariant), onSurfaceVariant = c(p.onSurfaceVariant), outline = c(p.outline), outlineVariant = c(p.outlineVariant),
            error = c(p.error), onError = c(p.onError), errorContainer = c(p.errorContainer), onErrorContainer = c(p.onErrorContainer),
            surfaceContainerLowest = c(p.surfaceContainerLowest), surfaceContainerLow = c(p.surfaceContainerLow), surfaceContainer = c(p.surfaceContainer),
            surfaceContainerHigh = c(p.surfaceContainerHigh), surfaceContainerHighest = c(p.surfaceContainerHighest),
            inverseSurface = c(p.inverseSurface), inverseOnSurface = c(p.inverseOnSurface), inversePrimary = c(p.inversePrimary),
        )
    }
}

/** Состояние экрана, которое держит активность: срез, лента, строка о синхронизации, есть ли токен. */
data class PultView(
    val state: EcosystemState?,
    val status: String,
    val hasToken: Boolean,
    val busy: Boolean,
    val feed: List<FeedEvent> = emptyList(),
    val names: Map<String, String> = emptyMap(),
    /** История чисел (D-34) — для статистики и плиток сводки (F-34). */
    val history: List<MetricPoint> = emptyList(),
    /** Окно выбора клонов (D-70); `null` — закрыто. */
    val clonePrompt: ClonePrompt? = null,
    /** Окно «Проекты пульта» (D-176); `null` — закрыто. */
    val projectsPrompt: ProjectsPrompt? = null,
    /** Код и сообщение отказа к [status] — под «Подробнее» (UX-13); пусто — нет. */
    val statusDetails: String = "",
    /** Сколько репозиториев отмечено для клонов — строка настроек. */
    val clones: String = "",
    /** Числа «AI» от оболочки `:shell` (D-76); `null` — строки «AI» нет. */
    val ai: Screens.AiCounts? = null,
    /** Работа студии по рабочим проектам (D-176); `null` — подсистемы IDE нет. */
    val studio: List<Screens.StudioWork>? = null,
    /** Логин владельца токена GitHub (D-176): «Ждут меня»; `null` — ещё не известен. */
    val me: String? = null,
    /** Номер законченной (или не начатой) синхронизации — итог снэкбаром один раз (UX-6); 0 — ещё не было. */
    val syncEnded: Int = 0,
    /** Чем она кончилась — текст и переход снэкбара. */
    val syncEnd: SyncEnd = SyncEnd.DONE,
    val syncSummary: String? = null,
    val syncFailure: String? = null,
    /** Ход синхронизации (UX-10): «Клоны: 3 из 12», «Источники…»; `null` — не идёт или ход неизвестен. */
    val progress: String? = null,
    /** «Отменить» нажато — начатый клон доходит до конца (UX-10). */
    val cancelling: Boolean = false,
    /** Срез и лента ещё читаются с диска (UX-20): не «среза нет», а «читаю». */
    val loading: Boolean = false,
    /** Пояс показа, минуты от UTC (UX-22): ключ перерисовки строк со временем. */
    val zone: Int = 180,
    /** «О программе» (UX-23; F-50): версии DPmetaApp и «AI», коммит сборки, отпечаток подписи. */
    val about: String = "",
    /** Лицензии компонентов из документов происхождения (F-50, A-12). */
    val licenses: List<com.dpsmpx.dpmeta.app.data.Licenses.Row> = emptyList(),
    /** Интервал фонового обновления, минуты (D-149): 0 — выключено. */
    val backgroundMinutes: Int = com.dpsmpx.dpmeta.app.data.BackgroundSync.DEFAULT,
    /** Итог последнего фонового запуска; не было — `null`. */
    val backgroundLine: String? = null,
    /** Рабочие проекты на устройстве (D-150) от оболочки; `null` — подсистемы «AI» нет. */
    val local: List<Screens.LocalProject>? = null,
    /** Окно знакомства — само, при первом запуске (D-150). */
    val intro: Boolean = false,
)

/**
 * Ключи списка без своих id (UX-20): содержимое и номер повтора — сдвиг
 * или обрезка начала не перерисовывает весь список.
 */
private fun <T> contentKeys(list: List<T>, of: (T) -> Any): List<String> {
    val seen = HashMap<Any, Int>()
    return list.map { item ->
        val k = of(item)
        val n = (seen[k] ?: 0) + 1
        seen[k] = n
        "$k#$n"
    }
}

/**
 * Окно выбора клонов (D-70): все репозитории аккаунта, реестр — сверху;
 * [checked] — отмеченные заранее (при первом входе — реестр); [first] —
 * первый вход: «Позже» спросит снова.
 */
/**
 * Окно «Проекты пульта» (D-176): [options] — репозитории аккаунта и уже выбранные, которых в нём
 * нет; [checked] — отмеченные по порядку; [first] — первый вход: «Позже» вместо «Отмена».
 */
data class ProjectsPrompt(val options: List<com.dpsmpx.dpmeta.app.data.PultRepository.CloneOption>, val checked: List<String>, val first: Boolean)

data class ClonePrompt(val options: List<com.dpsmpx.dpmeta.app.data.PultRepository.CloneOption>, val checked: Set<String>, val first: Boolean, val note: String? = null)

/** Итог «Обновить» для снэкбара (UX-6): обновлено, не вышло, не начато (нет токена, уже идёт). */
enum class SyncEnd { DONE, FAILED, REFUSED }

/** Загрузка по запросу (F-09): каталог и файл проекта; итог — в главном потоке. */
interface Loader {
    fun directory(project: String, dir: String, done: (Outcome<List<GitHub.Entry>>) -> Unit)

    fun document(project: String, path: String, done: (Outcome<String>) -> Unit)

    /** Как открыть документы проекта в IDE (D-177); итог — в главном потоке. */
    fun ideAccess(project: String, done: (IdeOpen.Access) -> Unit) = done(IdeOpen.Access.Unavailable)

    /** Открыть файл [path] в редакторе IDE (D-177): [adopt] — сначала клон рабочим проектом (согласие дано). */
    fun openInIde(project: String, path: String, adopt: Boolean, done: (Outcome<Unit>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "IDE здесь нет", project))

    fun repairSync(project: String, problems: List<com.dpsmpx.dpmeta.metrics.SourceError>, done: (Outcome<Unit>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "IDE здесь нет", project))

    /** «Нет» в окне «Сделать рабочим проектом IDE?» — запомнить для проекта (D-177). */
    fun declineIde(project: String) {}

    /** «Клонировать и открыть в IDE» (D-177): клон — синхронизацией, файл — после неё. */
    fun cloneAndOpen(project: String, path: String, done: (Outcome<Unit>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "клонов здесь нет", project))

    /** Корень клона проекта пульта в госте (D-176, D-177); `null` — проекта нет в списке. */
    fun guestRoot(project: String): String? = null

    /** Документы и чек-листы проекта пульта (D-176); `null` — проекта нет в списке пользователя. */
    fun projectPaths(project: String): com.dpsmpx.dpmeta.model.UserProject? = null

    /** Сохранить документы и чек-листы проекта: пути проверяются; отказ — что не так. */
    fun saveProjectPaths(project: String, docs: List<String>, checklists: List<String>): Outcome<Unit> =
        Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "проектов пульта здесь нет", project)

    /** PR перед действием (F-12): репозиторий проекта и свежий PR с GitHub. */
    fun pull(project: String, number: Int, done: (Outcome<Pair<com.dpsmpx.dpai.core.git.RepoRef, PullDetail>>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "действий с PR здесь нет", project))

    /** Карточка PR (F-11): коммиты, файлы, обсуждение — по кнопке, свежие с GitHub. */
    fun pullCard(project: String, number: Int, done: (Outcome<PullActions.Card>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "карточки PR здесь нет", project))

    /** Действие (F-12): подтверждение способом [PullActions.Request.way] создаёт активность — после PIN, если нужен. */
    fun act(request: PullActions.Request, done: (Outcome<ActionResult>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "действий здесь нет", request.command.target.display))

    /** Владелец токена — для окна «Опубликовать» (D-150). */
    fun viewer(done: (Outcome<String>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "публикации здесь нет", "github"))

    /** «Опубликовать на GitHub» (D-150): репозиторий — действием уровня 1, затем отправка ветки проекта. */
    fun publish(project: Screens.LocalProject, name: String, done: (Outcome<PublishActions.Published>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "публикации здесь нет", project.name))

    /** Репозиторий проекта — для действий над ним (issue, F-26). */
    fun repo(project: String, done: (Outcome<com.dpsmpx.dpai.core.git.RepoRef>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "действий здесь нет", project))

    /** Файл к правке (F-69): с основной ветки, с блобом — свежий. */
    fun editable(project: String, path: String, done: (Outcome<EditActions.Edit>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "правки здесь нет", project))

    /** Ветка перед действием (F-14): основная, голова, сравнение — свежие. */
    fun branch(project: String, name: String, done: (Outcome<BranchActions.View>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "действий с ветками здесь нет", project))

    /** Журнал действий (F-44). */
    fun journal(done: (Outcome<List<ActionEntry>>) -> Unit) = done(Outcome.success(emptyList()))

    /** «Спросить Claude» (F-21): профили Anthropic из «AI»; без оболочки — пусто. */
    fun askProfiles(done: (List<AskActions.Profile>) -> Unit) = done(emptyList())

    /** Модели профиля — из Models API. */
    fun askModels(profile: String, done: (Outcome<List<AskActions.Model>>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "моделей здесь нет", profile))

    /** Открыть историю разговора (читается один раз на процесс). */
    fun askOpen() {}

    /** Срез для инструментов берётся при отправке. [after] задаёт ответ, которого ждёт вопрос. */
    fun askSend(prompt: AskActions.Prompt, after: Long?, done: (Outcome<Unit>) -> Unit) =
        done(Outcome.failure(DiagCode.UNSUPPORTED, "помощник недоступен", "ask"))

    fun askAnswerPoll(id: OperationId, option: Int?, text: String, done: (Outcome<Unit>) -> Unit) =
        done(Outcome.failure(DiagCode.UNSUPPORTED, "помощник недоступен", "ask"))

    /** Маршруты Claude Code (F-22) — из подсистемы «AI» через оболочку; без оболочки — пусто. */
    fun routes(done: (List<RouteActions.Route>) -> Unit) = done(emptyList())

    /** Шаблоны поручений (F-23) — `config/briefs/<ключ>.md` в APK; отказ разбора — строкой. */
    fun briefs(done: (Outcome<List<com.dpsmpx.dpmeta.formats.Brief>>) -> Unit) = done(Outcome.success(emptyList()))

    /** Репозиторий проекта и основная ветка — места шаблона (F-23). */
    fun base(project: String, done: (Outcome<Pair<com.dpsmpx.dpai.core.git.RepoRef, String>>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "поручений здесь нет", project))

    /** Реестр команд (F-40; D-82): команды, реестр проектов, проекты с клоном; без оболочки — отказ. */
    fun commands(done: (Outcome<CommandActions.Catalog>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "команд здесь нет", "commands"))

    /** Готовность команды на месте: шаги, рабочее дерево клона. */
    fun commandCheck(spec: CommandSpec, registry: com.dpsmpx.dpmeta.model.ProjectCatalog, project: String?, done: (Outcome<CommandActions.Checked>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "команд здесь нет", spec.id))

    /** Поставить пакеты Alpine в Linux-среду. */
    fun commandInstall(packages: List<String>, done: (Outcome<List<String>>) -> Unit) =
        done(Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.UNSUPPORTED, "Linux-среды здесь нет", "apk"))

    /** Запуск: итог и вывод — в [CommandSession]; уровень 1 — уже после окна «что изменится». */
    fun commandStart(spec: CommandSpec, checked: CommandActions.Checked) {}

    /** Поделиться текстом (экспорт журнала, F-44). */
    fun share(subject: String, text: String) {}
}

/** Значки пунктов левой панели (D-73, D-112): свои векторные рисунки. */
private val Screens.Entry.icon: Int get() = when (this) {
    Screens.Entry.SUMMARY -> R.drawable.ic_pult_summary
    Screens.Entry.PROJECTS -> R.drawable.ic_pult_dev
    Screens.Entry.IDE -> R.drawable.ic_pult_ide
    Screens.Entry.AI -> R.drawable.ic_pult_ai
    Screens.Entry.SETTINGS -> R.drawable.ic_pult_more
    Screens.Entry.HELP -> R.drawable.ic_pult_help
}

/** Ширина левой панели (D-112): на планшете — не во весь экран. */
private val DRAWER_WIDTH = 320.dp

/** Широкий экран (UX-24): от этой ширины — две панели «проекты | карточка». */
private val WIDE = 600.dp

/** Предел ширины содержимого: строки на планшете и в альбомной ориентации не растягиваются во всю ширину. */
private val CONTENT_MAX = 640.dp

/** Предел ширины двух панелей. */
private val TWO_PANE_MAX = 1100.dp

/** Куда перешли внутри вкладки: карточка → каталог → документ; «назад» снимает верх. */
private sealed interface Nav {
    data class Card(val project: String) : Nav

    data class Dir(val project: String, val path: String) : Nav

    data class Doc(val project: String, val path: String, val anchor: String?) : Nav

    /** Вся лента событий (F-05) — со сводки (D-73). */
    data object Feed : Nav

    /** PR проекта с действиями (F-12) — из карточки. */
    data class Pull(val project: String, val number: Int) : Nav

    /** Журнал действий (F-44) — из «Ещё». */
    data object Journal : Nav

    data object SyncReport : Nav

    /** Ветка проекта с действиями (F-14) — из карточки. */
    data class Branch(val project: String, val name: String) : Nav

    /** Правка файла проекта (F-69) — из документа. */
    data class Edit(val project: String, val path: String) : Nav

    /** Поручение Claude маршрутом (F-22, F-23) — из карточки проекта. */
    data class Brief(val project: String, val brief: String?) : Nav

    /** «Спросить Claude» (F-21) — из «Ещё»; из документа — с приложенным файлом [project]:[path]. */
    data class Ask(val project: String?, val path: String?) : Nav

    /** Команды проектов (F-40; D-82) — из «Ещё». */
    data object Commands : Nav

    companion object {
        private const val SEP = "\u0001"

        /** Строкой — для сохранения места при смерти процесса (UX-3); поля разделены непечатным знаком. */
        fun encode(n: Nav): String = when (n) {
            is Card -> listOf("card", n.project)
            is Dir -> listOf("dir", n.project, n.path)
            is Doc -> listOf("doc", n.project, n.path, n.anchor.orEmpty())
            Feed -> listOf("feed")
            is Pull -> listOf("pull", n.project, n.number.toString())
            Journal -> listOf("journal")
            SyncReport -> listOf("sync-report")
            is Branch -> listOf("branch", n.project, n.name)
            is Edit -> listOf("edit", n.project, n.path)
            is Brief -> listOf("brief", n.project, n.brief.orEmpty())
            is Ask -> listOf("ask", n.project.orEmpty(), n.path.orEmpty())
            Commands -> listOf("commands")
        }.joinToString(SEP)

        fun decode(s: String): Nav? {
            val p = s.split(SEP)
            return when (p.firstOrNull()) {
                "card" -> p.getOrNull(1)?.let(::Card)
                "dir" -> if (p.size >= 3) Dir(p[1], p[2]) else null
                "doc" -> if (p.size >= 4) Doc(p[1], p[2], p[3].ifEmpty { null }) else null
                "feed" -> Feed
                "pull" -> p.getOrNull(2)?.toIntOrNull()?.let { Pull(p[1], it) }
                "journal" -> Journal
                "sync-report" -> SyncReport
                "branch" -> if (p.size >= 3) Branch(p[1], p[2]) else null
                "edit" -> if (p.size >= 3) Edit(p[1], p[2]) else null
                "brief" -> if (p.size >= 3) Brief(p[1], p[2].ifEmpty { null }) else null
                "ask" -> if (p.size >= 3) Ask(p[1].ifEmpty { null }, p[2].ifEmpty { null }) else null
                "commands" -> Commands
                else -> null
            }
        }
    }
}

/**
 * Стеки вкладок (UX-2, UX-3): у каждой вкладки — свой, и они переживают
 * поворот и смерть процесса. Сохраняются строками «вкладка, переход».
 */
private val StacksSaver = listSaver<SnapshotStateMap<Section, List<Nav>>, String>(
    save = { m -> m.flatMap { (t, l) -> l.map { "${t.name}\u0002${Nav.encode(it)}" } } },
    restore = { list ->
        mutableStateMapOf<Section, List<Nav>>().apply {
            for (e in list) {
                val (t, n) = e.split("\u0002", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                val tab = Section.entries.firstOrNull { it.name == t } ?: continue
                val nav = Nav.decode(n) ?: continue
                this[tab] = this[tab].orEmpty() + nav
            }
        }
    },
)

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
    settingsDocument: (@Composable (query: String, projects: @Composable () -> Unit) -> Unit)? = null,
    askProfileDialog: AskProfileDialog? = null,
    /** Раздел с левой панели окна «AI» (D-112): перейти и сбросить [onGoTo]. */
    goTo: com.dpsmpx.dpai.ui.AppSection? = null,
    /** «Открыть PR» из уведомления (D-152): проект и номер — карточка PR; [onPullOpened] — сбросить. */
    openPull: Pair<String, Int>? = null,
    onPullOpened: () -> Unit = {},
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
        if (r == SnackbarResult.ActionPerformed) open(Nav.SyncReport)
    }
    val drawer = androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Левая выдвижная панель (D-112): разделы пульта и входы в окно «AI»; «назад» сначала закрывает её.
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    androidx.compose.material3.ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            androidx.compose.material3.ModalDrawerSheet(Modifier.widthIn(max = DRAWER_WIDTH)) {
                Text("DP_IDE", Modifier.padding(horizontal = 28.dp, vertical = 16.dp), style = MaterialTheme.typography.titleMedium)
                // Порядок — Screens.panelItems: тот же, что сверяет тест панели.
                for (e in Screens.panelItems(ai = onAi != null)) {
                    val section = e.section
                    androidx.compose.material3.NavigationDrawerItem(
                        label = { Text(e.title) },
                        icon = { Icon(painterResource(e.icon), contentDescription = null) },
                        selected = section != null && tab == section,
                        onClick = {
                            scope.launch { drawer.close() }
                            when {
                                // Касание открытого — к его началу, другого — туда, где оставили.
                                section != null -> {
                                    if (section == Section.MORE) settingsQuery = ""
                                    if (tab == section) stacks[section] = emptyList() else tab = section
                                }
                                e == Screens.Entry.IDE -> onIde?.invoke()
                                else -> onAi?.invoke(false)
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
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
                onReport = if (stack.lastOrNull() == Nav.SyncReport) null else { { open(Nav.SyncReport) } })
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
        val twoPane = maxWidth >= WIDE && tab == Section.DEV && devTab == DevTab.PROJECTS && s != null && (top == null || top is Nav.Card)
        Column(Modifier.widthIn(max = if (twoPane) TWO_PANE_MAX else CONTENT_MAX).fillMaxSize().padding(Tokens.gap)) {
            when {
                twoPane -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    val chosen = top?.project
                    Column(Modifier.weight(2f).fillMaxSize()) {
                        LocalProjects(view.local, onNewProject, onOpenProject, compact = true, onPublish = { publishing = it })
                        ProjectsButton(view, onProjects)
                        // Другой проект — вместо открытой карточки, а не поверх неё: «Назад» — к списку.
                        Projects(remember(s) { Screens.projects(s) }, chosen) { stacks[tab] = listOf(Nav.Card(it)) }
                    }
                    Column(Modifier.weight(3f).fillMaxSize()) {
                        val card = chosen?.let { remember(s, it, view.zone) { Screens.card(s, it) } }
                        if (card != null) CardScreen(card, view.studio, loader, back, open) else Text("Выберите проект слева.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                // Модели экранов — один раз на срез, а не на каждую перекомпозицию (UX-20).
                top is Nav.Card && s != null -> remember(s, top.project, view.zone) { Screens.card(s, top.project) }?.let { CardScreen(it, view.studio, loader, back, open) }
                top is Nav.Dir -> DirScreen(top, loader, back, open)
                top is Nav.Doc -> DocScreen(top, view.names, loader, back, open)
                top is Nav.Feed -> FeedScreen(shownFeed, s?.projects?.map { it.name }.orEmpty(), back, onAi = onAi?.let { action -> { action(false) } }) { open(Nav.Card(it)) }
                top is Nav.Pull -> {
                    val checks = remember(s, top) { s?.let { Screens.card(it, top.project) }?.pulls?.firstOrNull { it.number == top.number.toLong() }?.checks }
                    PullScreen(top.project, top.number, checks, loader, back)
                }
                top is Nav.Journal -> JournalScreen(loader, back)
                top is Nav.SyncReport -> SyncReportScreen(view, loader, back)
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
                    val doc = settingsDocument
                    if (doc != null) {
                        // Один документ на приложение (D-112): блок пульта — без своей прокрутки, внутри документа.
                        doc(settingsQuery) { Settings(view, onSync, onSaveToken, onForgetToken, onClones, onZone, onProjects = onProjects, onJournal = { open(Nav.Journal) }, onAsk = { open(Nav.Ask(null, null)) }, onCommands = { open(Nav.Commands) }, onExport = onExport, scroll = false, onFeed = { open(Nav.Feed) }, onBackground = onBackground) }
                    } else {
                        Settings(view, onSync, onSaveToken, onForgetToken, onClones, onZone, onProjects = onProjects, onJournal = { open(Nav.Journal) }, onAsk = { open(Nav.Ask(null, null)) }, onCommands = { open(Nav.Commands) }, onExport = onExport, onFeed = { open(Nav.Feed) }, onBackground = onBackground)
                    }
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
                s == null && view.loading -> Text("Читаю срез…", style = MaterialTheme.typography.bodySmall)
                // Пустое состояние ведёт дальше (UX-11): кнопкой, а не словами «где-то в настройках».
                // Без GitHub — проекты на устройстве (D-150): токен нужен только карточкам GitHub, клонам и PR.
                s == null -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    LocalProjects(view.local, onNewProject, onOpenProject, compact = false, onPublish = { publishing = it })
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
                        DevTab.PROJECTS -> {
                            LocalProjects(view.local, onNewProject, onOpenProject, compact = true, onPublish = { publishing = it })
                            ProjectsButton(view, onProjects)
                            Projects(remember(s) { Screens.projects(s) }) { open(Nav.Card(it)) }
                        }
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
    Surface(tonalElevation = 3.dp) {
        // Сверху — строка состояния, сбоку — вырез в альбомной ориентации (UX-24).
        Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            IconButton(onClick = onMenu) { Icon(painterResource(R.drawable.ic_pult_menu), contentDescription = "Разделы") }
            // Вкладки раздела — вместо заголовка (D-113); время среза — у заголовка других разделов.
            if (tabs != null) androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { tabs() } else Column(Modifier.weight(1f).padding(horizontal = Tokens.gap, vertical = 6.dp)) {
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
            if (onReport != null) TextButton(onClick = onReport) {
                Text(androidx.compose.ui.res.stringResource(R.string.pult_sync_report_short))
            }
            // Клоны идут — «Отменить» между репозиториями (UX-10); иначе — «Обновить», одно, значком (UX-6).
            if (view.busy && (view.cancelling || view.progress?.startsWith("Клоны") == true)) {
                TextButton(onClick = onCancel, enabled = !view.cancelling) { Text(if (view.cancelling) "Отменяю…" else "Отменить") }
            } else {
                IconButton(onClick = onSync, enabled = view.hasToken && !view.busy) {
                    Icon(painterResource(R.drawable.ic_pult_refresh), contentDescription = "Обновить")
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

/**
 * Рабочие проекты на устройстве и target (D-150): GitHub им не нужен. Касание —
 * проект в IDE; «Создать проект…» — мастер. [compact] — над списком GitHub: без
 * пояснений. Нет подсистемы «AI» — ничего.
 */
@Composable
private fun LocalProjects(list: List<Screens.LocalProject>?, onNew: (() -> Unit)?, onOpen: (String) -> Unit, compact: Boolean, onPublish: ((Screens.LocalProject) -> Unit)? = null) {
    if (list == null || onNew == null) return
    if (compact && list.isEmpty()) {
        TextButton(onClick = onNew) { Text("Создать проект на устройстве…") }
        return
    }
    Card(Modifier.fillMaxWidth().padding(bottom = Tokens.gap)) {
        Column(Modifier.padding(Tokens.gap), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("На устройстве", style = MaterialTheme.typography.titleMedium)
            if (list.isEmpty() && !compact) {
                Text("Проектов пока нет. Создайте C++, Kotlin или Python — локальный Git, без GitHub; опубликовать можно позже.", style = MaterialTheme.typography.bodySmall)
            }
            for (p in list) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable { onOpen(p.id) }.padding(vertical = 4.dp)) {
                        Text(p.name + if (p.selected) " · открыт" else "", style = MaterialTheme.typography.bodyLarge)
                        Text("${p.place} · ${p.root}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    onPublish?.let { pub -> TextButton(onClick = { pub(p) }) { Text("На GitHub…") } }
                }
            }
            Button(onClick = onNew) { Text("Создать проект…") }
        }
    }
}

/**
 * «Опубликовать на GitHub» (D-150): окно уровня 1 — что уйдёт и куда; «Опубликовать» —
 * подтверждение. Без токена — переход к нему. Неудачная отправка ветки — «Повторить»:
 * созданный репозиторий не создаётся второй раз.
 */
@Composable
private fun PublishDialog(project: Screens.LocalProject, hasToken: Boolean, loader: Loader, onToken: () -> Unit, onClose: () -> Unit) {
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
private fun DevTabs(selected: DevTab, onSelect: (DevTab) -> Unit) {
    PrimaryTabRow(selectedTabIndex = selected.ordinal, containerColor = androidx.compose.ui.graphics.Color.Transparent, divider = {}) {
        for (t in DevTab.entries) Tab(selected = t == selected, onClick = { onSelect(t) }, text = { Text(t.title, maxLines = 1) })
    }
}

/**
 * Сводка (UX-6; ТЗ, F-04, §9): одна сетка плиток — у каждой свой экран,
 * строка «AI» (D-76), последние события и вся лента. «Обновить» — в
 * заголовке и жестом «потянуть»; итог — снэкбаром.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Summary(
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

/**
 * Список пользователя (D-176): порядок из состояния, без карты и мест.
 * Строка — имя и состояние, ниже — ROADMAP, PR, TODO без «неизвестно» трижды;
 * ошибки источников — «⚠ N» цветом ошибки; решения — в карточке.
 */
@Composable
private fun Projects(groups: List<Screens.Group>, selected: String? = null, onOpen: (String) -> Unit) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
        for (g in groups) {
            item { Text(g.title, style = MaterialTheme.typography.titleMedium) }
            items(g.rows, key = { "row:${g.title}:${it.name}" }) { r ->
                // Открытый в соседней панели (UX-24) — выделен цветом и для TalkBack.
                val chosen = r.name == selected
                Card(
                    Modifier.fillMaxWidth().semantics { this.selected = chosen }.clickable(onClickLabel = "открыть карточку") { onOpen(r.name) },
                    colors = if (chosen) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer) else CardDefaults.cardColors(),
                ) {
                    Column(Modifier.padding(Tokens.gap)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text(r.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            if (r.errors > 0) Text("⚠ ${r.errors}", color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { contentDescription = "ошибок источников: ${r.errors}" })
                        }
                        Text(
                            r.working,
                            color = if (r.working == "работает") Color(com.dpsmpx.dpai.ui.AppPalette.semantic(com.dpsmpx.dpai.ui.AppPalette.Role.DONE, LocalPultLook.current.dark(isSystemInDarkTheme()))) else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(Screens.projectLine(r), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun CardScreen(c: Screens.Card, studio: List<Screens.StudioWork>?, loader: Loader, onBack: () -> Unit, open: (Nav) -> Unit) {
    // Пути пользователя (D-176) — из списка проектов; после сохранения перечитываются.
    var pathsVersion by remember(c.name) { mutableStateOf(0) }
    val user = remember(c.name, pathsVersion) { loader.projectPaths(c.name) }
    // Работа студии (D-176): рабочий проект — по корню клона пульта.
    val root = remember(c.name) { loader.guestRoot(c.name) }
    val studioSection = Screens.studioSection(root?.let { r -> studio?.firstOrNull { it.root.trimEnd('/') == r } }, studio != null && root != null)
    CardList(c, user, studioSection, loader, onBack, open) { pathsVersion++ }
}

/** Название документа на чипе: имя файла, а при повторе имени — путь целиком. */
private fun docTitle(path: String, all: List<String>): String {
    val name = path.substringAfterLast('/')
    return if (all.count { it.substringAfterLast('/') == name } > 1) path else name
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
    onBack: () -> Unit,
    open: (Nav) -> Unit,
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
        item {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
            }
        }
        item { Text("${c.name} — ${c.working}", style = MaterialTheme.typography.titleMedium) }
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
                val docs = user?.docs.orEmpty().filter { d -> c.files.none { it.second == d } }
                for (path in docs) AssistChip(onClick = { openDoc(path) }, label = { Text(docTitle(path, docs)) })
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
private fun FeedScreen(events: List<FeedEvent>, projects: List<String>, onBack: () -> Unit, onAi: (() -> Unit)? = null, onProject: (String) -> Unit) {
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

/** Выбор из списка (UX-14, UX-16): «Подпись: выбранное ▾», меню — по касанию; выбранное видно без меню. */
@Composable
internal fun <T> Choice(label: String, current: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        androidx.compose.material3.OutlinedButton(onClick = { open = true }) { Text("$label: $current ▾", maxLines = 1) }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((value, title) in options) androidx.compose.material3.DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onPick(value) })
        }
    }
}

@Composable
private fun DirScreen(nav: Nav.Dir, loader: Loader, onBack: () -> Unit, open: (Nav) -> Unit) {
    var result by remember(nav) { mutableStateOf<Outcome<List<GitHub.Entry>>?>(null) }
    LaunchedEffect(nav) { loader.directory(nav.project, nav.path) { result = it } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item { TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") } }
        item { Text("${nav.project}: /${nav.path}", style = MaterialTheme.typography.titleMedium) }
        when (val r = result) {
            null -> item { Text("Загрузка…") }
            is Outcome.Failure -> item { FailureText("Не загрузилось", Screens.failure(r.diagnostics.first())) }
            is Outcome.Success -> items(r.value, key = { "entry:${it.name}" }) { e ->
                // Строка — 48 dp, папка — словом для TalkBack, а не названием знака (UX-15).
                Text(
                    (if (e.dir) "📁 " else "") + e.name,
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(onClickLabel = if (e.dir) "открыть папку" else "открыть файл") { open(if (e.dir) Nav.Dir(nav.project, e.path) else Nav.Doc(nav.project, e.path, null)) }
                        .semantics { contentDescription = (if (e.dir) "папка " else "файл ") + e.name }
                        .padding(vertical = 12.dp),
                )
            }
        }
    }
}

/**
 * Документ (F-09, UX-9, UX-21): разбор и стили — не в главном потоке,
 * абзацы — списком (якорь — номер абзаца), поиск по тексту, выделение и
 * копирование; внешняя ссылка — по D-75 ([external]).
 */
/**
 * Справка (D-112): документ Markdown из APK — строгое оформление пульта,
 * оглавление по разделам, поиск по абзацам. Ссылки `app:` — внутрь приложения
 * ([onApp]): разделы и документ настроек с готовым поиском; адреса сайтов — по
 * D-75: первое касание копирует, второе открывает (только `https`).
 */
@Composable
private fun HelpScreen(onApp: (String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val taps = remember { LinkTaps() }
    val linkColor = MaterialTheme.colorScheme.primary
    var anchor by remember { mutableStateOf<String?>(null) }
    val doc by produceState<Pair<DocText.Doc, DocText.Blocks>?>(null, linkColor) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val md = runCatching { context.assets.open(HELP_ASSET).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault("# Справка\n\nФайл справки не прочитан.")
            val d = DocText.build(md)
            val text = DocText.annotated(d, emptyMap(), "", HELP_ASSET, linkColor) { target ->
                when (target) {
                    is Links.Target.Anchor -> anchor = target.anchor
                    is Links.Target.External -> if (target.url.startsWith(HelpLinks.SCHEME)) onApp(target.url) else external(context, taps, target.url)
                    is Links.Target.File -> Unit
                }
            }
            d to DocText.blocks(text, d.headings, markdown = true)
        }
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    var hit by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(anchor, doc) {
        val a = anchor ?: return@LaunchedEffect
        doc?.second?.anchorIndex(a)?.let { list.animateScrollToItem(it) }
        anchor = null
    }
    LaunchedEffect(hit) { hit?.let { list.animateScrollToItem(it) } }
    val d = doc
    if (d == null) {
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it; hit = d.second.find(it) }, label = { Text("Найти в справке") }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton(enabled = query.isNotBlank(), onClick = { hit = d.second.find(query, hit ?: -1) }) { Text("Далее") }
        }
        if (query.isNotBlank() && hit == null) Text("Не найдено", style = MaterialTheme.typography.bodyMedium)
        // Оглавление — разделы второго уровня: касание — к разделу.
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((_, h) in d.first.headings.drop(1)) {
                androidx.compose.material3.SuggestionChip(onClick = { anchor = Links.slug(h) }, label = { Text(h) })
            }
        }
        androidx.compose.foundation.text.selection.SelectionContainer {
            LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(d.second.items) { _, t -> Text(t, style = MaterialTheme.typography.bodyLarge) }
            }
        }
    }
}

/** Справка в APK пульта (D-112). */
private const val HELP_ASSET = "help.md"

@Composable
private fun DocScreen(nav: Nav.Doc, names: Map<String, String>, loader: Loader, onBack: () -> Unit, open: (Nav) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var result by remember(nav) { mutableStateOf<Outcome<String>?>(null) }
    var anchor by remember(nav) { mutableStateOf(nav.anchor) }
    LaunchedEffect(nav) { loader.document(nav.project, nav.path) { result = it } }
    // «В IDE» (D-177): рабочий проект — сразу в редактор; клон или его нет — окно согласия.
    var ideVersion by remember(nav.project) { mutableStateOf(0) }
    var access by remember(nav.project) { mutableStateOf<IdeOpen.Access>(IdeOpen.Access.Unavailable) }
    LaunchedEffect(nav.project, ideVersion) { loader.ideAccess(nav.project) { access = it } }
    var asking by remember(nav) { mutableStateOf(false) }
    var ideNote by remember(nav) { mutableStateOf<String?>(null) }
    if (asking) {
        IdeAskDialog(nav.project, nav.path, access, loader, onRead = null) { note ->
            asking = false
            ideNote = note
            ideVersion++
        }
    }
    val taps = remember { LinkTaps() }
    val linkColor = MaterialTheme.colorScheme.primary
    val markdown = nav.path.endsWith(".md", ignoreCase = true)
    val blocks by produceState<DocText.Blocks?>(null, result, names, linkColor) {
        val r = result as? Outcome.Success ?: run {
            value = null
            return@produceState
        }
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            if (markdown) {
                val doc = DocText.build(r.value)
                val text = DocText.annotated(doc, names, nav.project, nav.path, linkColor) { target ->
                    when (target) {
                        is Links.Target.Anchor -> anchor = target.anchor
                        is Links.Target.File -> open(Nav.Doc(target.project, target.path, target.anchor))
                        is Links.Target.External -> external(context, taps, target.url)
                    }
                }
                DocText.blocks(text, doc.headings, markdown = true)
            } else {
                DocText.blocks(androidx.compose.ui.text.AnnotatedString(r.value), emptyList(), markdown = false)
            }
        }
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    var searching by rememberSaveable(nav) { mutableStateOf(false) }
    var query by rememberSaveable(nav) { mutableStateOf("") }
    var hit by remember(nav) { mutableStateOf<Int?>(null) }
    LaunchedEffect(anchor, blocks) {
        val a = anchor ?: return@LaunchedEffect
        blocks?.anchorIndex(a)?.let { list.animateScrollToItem(it) }
    }
    LaunchedEffect(hit) { hit?.let { list.animateScrollToItem(it) } }
    Column {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            TextButton(onClick = { searching = !searching }) { Text(if (searching) "Скрыть поиск" else "Найти") }
            TextButton(onClick = { open(Nav.Ask(nav.project, nav.path)) }) { Text("Спросить…") }
            TextButton(onClick = { open(Nav.Edit(nav.project, nav.path)) }) { Text("Править…") }
        }
        IdeOpen.readerButton(access)?.let { label ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton(onClick = {
                    if (access is IdeOpen.Access.Working) {
                        loader.openInIde(nav.project, nav.path, adopt = false) { r -> if (r is Outcome.Failure) ideNote = "IDE: ${r.errors.first().message}" }
                    } else {
                        asking = true
                    }
                }) { Text(label) }
                ideNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Text("${nav.project}: ${nav.path}", style = MaterialTheme.typography.titleMedium)
        if (searching) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                OutlinedTextField(
                    query, { query = it; hit = blocks?.find(it) }, label = { Text("Найти в документе") }, singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(enabled = query.isNotBlank(), onClick = { hit = blocks?.find(query, hit ?: -1) }) { Text("Далее") }
            }
            if (query.isNotBlank() && hit == null && blocks != null) Text("Не найдено", style = MaterialTheme.typography.bodySmall)
        }
        when (val r = result) {
            null -> androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
            is Outcome.Failure -> FailureText("Не загрузилось", Screens.failure(r.diagnostics.first()))
            is Outcome.Success -> {
                val b = blocks
                if (b == null) {
                    androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                } else {
                    // Выделение и копирование (UX-21): документ — текст, а не картинка.
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(b.items) { _, t ->
                                if (markdown) {
                                    Text(t)
                                } else {
                                    Text(t, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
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
 * Внешняя ссылка (D-75): первое касание копирует и показывает адрес целиком,
 * второе той же — открывает в браузере телефона, только `https`. Адрес — не
 * секрет: копия без «чувствительного» флага.
 */
private fun external(context: android.content.Context, taps: LinkTaps, url: String) {
    fun say(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    when (val act = taps.tap(url, com.dpsmpx.dpai.core.clock.Clock.SYSTEM.monotonicNanos() / 1_000_000)) {
        is LinkTaps.Act.Copy -> {
            context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("ссылка", url))
            say(act.text)
        }
        is LinkTaps.Act.Open -> try {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, act.url.toUri()))
        } catch (_: android.content.ActivityNotFoundException) {
            say("Нет приложения для ссылки — адрес скопирован")
        }
        is LinkTaps.Act.Refuse -> say(act.text)
    }
}

/**
 * PR всех проектов (F-11): фильтры «Все», «Ждут автора», «Черновики», «Давние» и проект;
 * касание — экран PR с карточкой и действиями (F-12). Данные — из среза синхронизации.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Pulls(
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
private fun WaitingList(list: List<Screens.Waiting>, me: String?, loader: Loader, onAi: ((requests: Boolean) -> Unit)?, open: (Nav) -> Unit) = LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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

/** Параметры остаются в композиции: токены и несохранённые формы не попадают в Bundle. */
@Composable
private fun SettingsDetails(title: String, content: @Composable () -> Unit) {
    val simple = LocalPultLook.current.simple
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var expanded by rememberSaveable(title, simple) { mutableStateOf(!simple) }
    Column(Modifier.fillMaxWidth()) {
        TextButton(onClick = { focus.clearFocus(); expanded = !expanded }) { Text("${if (expanded) "▾" else "▸"} $title") }
        androidx.compose.foundation.layout.Box(if (expanded) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().height(0.dp).clipToBounds().clearAndSetSemantics { }) {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.gap)) { content() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
// Листается (UX-15): при шрифте 200 % и в альбомной ориентации «Клоны…» не уходят за край.
private fun Settings(view: PultView, onSync: () -> Unit, onSaveToken: (String) -> Unit, onForget: () -> Unit, onClones: () -> Unit, onZone: (Int) -> Unit = {}, onJournal: () -> Unit = {}, onAsk: () -> Unit = {}, onCommands: () -> Unit = {}, onExport: ((json: Boolean, period: Stats.Period, share: Boolean) -> Unit)? = null, scroll: Boolean = true, onFeed: () -> Unit = {}, onBackground: (Int) -> Unit = {}, onProjects: () -> Unit = {}) = Column(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier, verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
    var token by remember { mutableStateOf("") }
    // Пока токен сохранён — одна строка, поле — по «Заменить» (UX-12): пустое поле при сохранённом токене путало.
    var replacing by rememberSaveable { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }
    Text("GitHub", style = MaterialTheme.typography.titleMedium)
    if (view.hasToken && !replacing) {
        Text("Токен GitHub сохранён под ключом Keystore.")
        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
            TextButton(onClick = { replacing = true }) { Text("Заменить") }
            TextButton(onClick = { forgetting = true }) { Text("Забыть токен…", color = MaterialTheme.colorScheme.error) }
        }
    } else {
        Text("Fine-grained PAT: Contents, Pull requests, Metadata. Для чтения хватит «Read-only»; для действий с PR (комментарий, ревью, «Влить», «Закрыть») — Pull requests и Contents «Read and write». Issues и CI в карточке — по желанию ещё Issues, Checks и Commit statuses «Read-only»; без них карточка пишет «нет прав токена».")
        // Тип «пароль» для клавиатуры: без подсказок и запоминания набранного, а не только точки на экране (UX-12).
        OutlinedTextField(
            value = token, onValueChange = { token = it.trim() }, label = { Text("Токен") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
            Button(onClick = { onSaveToken(token); token = ""; replacing = false }, enabled = token.isNotEmpty()) { Text("Сохранить") }
            if (replacing) TextButton(onClick = { replacing = false; token = "" }) { Text("Отмена") }
        }
    }
    // Необратимое — окном (UX-12, AI:A-4): fine-grained PAT GitHub показывает один раз.
    if (forgetting) {
        AlertDialog(
            onDismissRequest = { forgetting = false },
            title = { Text("Забыть токен GitHub?") },
            text = {
                Text(
                    "Токен удалится с телефона, и пульт перестанет обновляться. На GitHub он останется действующим — " +
                        "отзовите его там. Показать его ещё раз GitHub не сможет: для пульта нужен будет новый.",
                )
            },
            confirmButton = { TextButton(onClick = { forgetting = false; onForget() }) { Text("Забыть", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { forgetting = false }) { Text("Отмена") } },
        )
    }
    Spacer(Modifier.height(Tokens.gap))
    // Полный итог синхронизации — здесь (UX-6): на сводке только снэкбар.
    SettingsDetails("Действия и команды") {
    Text("Действия", style = MaterialTheme.typography.titleMedium)
    Text("Всё, что пульт сделал в репозиториях, и отказы — в журнале.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onJournal) { Text("Журнал действий ▸") }
    Text("Claude", style = MaterialTheme.typography.titleMedium)
    Text("Вопросы о состоянии проектов — моделью по ключу API из «AI». Claude только читает срез; действий из разговора нет.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onAsk) { Text("Спросить Claude ▸") }
    Text("Команды проектов", style = MaterialTheme.typography.titleMedium)
    Text("Проверки и отчёты проектов — в Linux-среде приложения, в клонах. Только команды из списка; своих здесь не набрать.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onCommands) { Text("Команды ▸") }
    }
    SettingsDetails("Уведомления") { NotificationSettings(view.feed, onFeed) }
    Text("Синхронизация", style = MaterialTheme.typography.titleMedium)
    // Постоянная строка последней синхронизации (UX-10); временные итоги — снэкбаром.
    view.state?.let { st -> Text("Последняя: ${Screens.time(st.asOf)} · ${Screens.summary(st).syncHealth}", style = MaterialTheme.typography.bodySmall) }
    Button(onClick = onSync, enabled = view.hasToken && !view.busy) { Text(if (view.busy) "Синхронизация…" else "Обновить") }
    if (view.status.isNotEmpty()) StatusText(view)
    Spacer(Modifier.height(Tokens.gap))
    Text("Клоны репозиториев", style = MaterialTheme.typography.titleMedium)
    Text(
        "Отмеченные репозитории клонируются в приложение: «AI» работает в них (Linux-среда, ~/projects), пульт берёт из них файлы. " +
            view.clones,
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton(onClick = onProjects, enabled = view.hasToken && !view.busy) { Text("Проекты пульта…") }
    TextButton(onClick = onClones, enabled = view.hasToken && !view.busy) { Text("Клоны…") }
    // Выгрузка истории метрик (F-44) — здесь: экрана «Статистика» с графиками больше нет (D-112).
    if (onExport != null) {
      SettingsDetails("История метрик") {
        Text("История метрик", style = MaterialTheme.typography.titleMedium)
        var period by rememberSaveable { mutableStateOf(Stats.Period.MONTH) }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Stats.Period.entries.forEachIndexed { i, p ->
                SegmentedButton(selected = period == p, onClick = { period = p }, shape = SegmentedButtonDefaults.itemShape(i, Stats.Period.entries.size)) { Text(p.title, maxLines = 1) }
            }
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
            for ((title, json, share) in listOf(Triple("Сохранить CSV", false, false), Triple("Сохранить JSON", true, false), Triple("Поделиться CSV…", false, true), Triple("Поделиться JSON…", true, true))) {
                TextButton(onClick = { onExport(json, period, share) }) { Text(title) }
            }
        }
    }
      }
    // Пояс показа — один на приложение (ТЗ, §6.3; UX-22): время пульта и «AI» — в нём.
    Text("Время", style = MaterialTheme.typography.titleMedium)
    var zones by remember { mutableStateOf(false) }
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("Часовой пояс показа", Modifier.weight(1f))
        androidx.compose.foundation.layout.Box {
            TextButton(onClick = { zones = true }) { Text(Screens.zoneName(view.zone) + " ▾") }
            androidx.compose.material3.DropdownMenu(expanded = zones, onDismissRequest = { zones = false }) {
                for (h in -12..14) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text(Screens.zoneName(h * 60)) }, onClick = {
                        zones = false
                        onZone(h * 60)
                    })
                }
            }
        }
    }
    // Фоновое обновление (D-149): интервал и итог последнего запуска; токен — только открытый.
    Text("Фоновое обновление", style = MaterialTheme.typography.titleMedium)
    Text("Пульт обновляется сам, если телефон недавно разблокировали: токен GitHub открыт только после входа.", style = MaterialTheme.typography.bodySmall)
    Row {
        for (m in com.dpsmpx.dpmeta.app.data.BackgroundSync.INTERVALS) {
            androidx.compose.material3.FilterChip(selected = view.backgroundMinutes == m, onClick = { onBackground(m) },
                label = { Text(com.dpsmpx.dpmeta.app.data.BackgroundSync.title(m)) }, modifier = Modifier.padding(end = 4.dp))
        }
    }
    view.backgroundLine?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    SettingsDetails("О программе и лицензии") {
    // «О программе» (UX-23, D-54; F-50): версии, коммит, подпись, лицензии компонентов.
    if (view.about.isNotEmpty()) {
        Text("О программе", style = MaterialTheme.typography.titleMedium)
        Text(view.about, style = MaterialTheme.typography.bodySmall)
        if (view.licenses.isNotEmpty()) {
            var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            TextButton(onClick = { open = !open }) { Text(if (open) "Скрыть лицензии" else "Лицензии компонентов (${view.licenses.size})") }
            if (open) {
                // По разделам документов происхождения — так же, как в docs/PROVENANCE.md (A-12).
                for ((section, rows) in view.licenses.groupBy { it.section }) {
                    Text(section, style = MaterialTheme.typography.labelLarge)
                    for (r in rows) Text("${r.component}${r.version?.let { " $it" }.orEmpty()} — ${r.license.ifEmpty { "лицензия не указана" }}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    }
}

/**
 * Выбор клонов (D-70, UX-11): полноэкранный лист — поиск, «Все» и «Ни
 * одного», строка — флажок (роль для TalkBack, цель 48 dp) с пометкой
 * «склонирован · N МБ»; реестр — сверху. Закрывается только кнопками и
 * жестом «назад», касание мимо — не «Позже». Снятая отметка клон не
 * удаляет: в нём может быть работа ИИ; удалить — отдельно, с вопросом.
 */
@Composable
fun ClonesDialog(prompt: ClonePrompt, onDone: (Set<String>?) -> Unit, onDelete: (String) -> Unit = {}, busy: Boolean = false) {
    var checked by remember(prompt.first, prompt.checked) { mutableStateOf(prompt.checked) }
    var query by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<String?>(null) }
    val shown = prompt.options.filter { query.isBlank() || it.slug.contains(query.trim(), ignoreCase = true) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { onDone(null) },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars).padding(Tokens.gap), verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                Text("Какие репозитории клонировать?", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Клон — полная копия в приложении: «AI» работает в нём, пульт берёт из него файлы без запросов. " +
                        "Первое клонирование — долгое, лучше по Wi-Fi. Неотмеченные пульт читает с GitHub. Выбор меняется в пункте «Ещё».",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(query, { query = it }, label = { Text("Найти репозиторий") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                prompt.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    TextButton(onClick = { checked = checked + shown.filter { !it.gone }.map { it.slug } }) { Text("Все") }
                    TextButton(onClick = { checked = checked - shown.map { it.slug }.toSet() }) { Text("Ни одного") }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(shown, key = { it.slug }) { o ->
                        val on = o.slug in checked
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(value = on, role = Role.Checkbox) { checked = if (on) checked - o.slug else checked + o.slug },
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
                            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                                Text(o.slug, style = MaterialTheme.typography.bodyMedium)
                                val marks = listOfNotNull(
                                    "в пульте".takeIf { o.inProjects },
                                    "закрытый".takeIf { o.private },
                                    o.bytes?.let { "склонирован · " + if (it < 1_048_576) "меньше 1 МБ" else "${it / 1_048_576} МБ" },
                                )
                                Text(
                                    if (o.gone) "нет в списке аккаунта — снимите отметку, если не нужен" else marks.joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            // Удалить — только не отмеченный клон и не при первом входе; с вопросом (D-70: в клоне может быть работа ИИ).
                            // Не во время синхронизации: клон может обновляться прямо сейчас.
                            if (!prompt.first && !on && o.bytes != null) TextButton(enabled = !busy, onClick = { deleting = o.slug }) { Text("Удалить…", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    TextButton(onClick = { onDone(null) }) { Text(if (prompt.first) "Позже" else "Отмена") }
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    Button(onClick = { onDone(checked) }) { Text("Клонировать отмеченные (${checked.size})") }
                }
            }
        }
    }
    deleting?.let { slug ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить клон $slug?") },
            text = { Text("Место на телефоне освободится. Работа ИИ в этом клоне — ветки и незакоммиченное, чего нет на GitHub, — пропадёт. Отметить и склонировать снова можно потом.") },
            confirmButton = { TextButton(onClick = { deleting = null; onDelete(slug) }) { Text("Удалить", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } },
        )
    }
}

/** «Проекты пульта…» над списком GitHub (D-176): есть токен — можно выбрать репозитории. */
@Composable
private fun ProjectsButton(view: PultView, onProjects: () -> Unit) {
    if (view.hasToken) TextButton(onClick = onProjects, enabled = !view.busy) { Text("Проекты пульта…") }
}

/**
 * «Проекты пульта» (D-176): полноэкранный лист, как выбор клонов (D-70) — поиск, строка —
 * флажок (роль для TalkBack, цель 48 dp); репозиторий не из аккаунта — полем «владелец/имя».
 * Порядок отмеченных — как в списке пульта, новые — в конец.
 */
@Composable
fun ProjectsDialog(prompt: ProjectsPrompt, onDone: (List<String>?) -> Unit) {
    var options by remember(prompt) { mutableStateOf(prompt.options) }
    var checked by remember(prompt) { mutableStateOf(prompt.checked) }
    var query by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var typedError by remember { mutableStateOf<String?>(null) }
    val shown = options.filter { query.isBlank() || it.slug.contains(query.trim(), ignoreCase = true) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { onDone(null) },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars).padding(Tokens.gap), verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                Text("Проекты пульта", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Пульт показывает отмеченные репозитории: PR, ветки, проверки и документы. Рабочие проекты на устройстве видны всегда. " +
                        "Клонировать или нет — отдельный выбор («Клоны…»).",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(query, { query = it }, label = { Text("Найти репозиторий") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    OutlinedTextField(
                        typed, { typed = it; typedError = null }, label = { Text("Другой: владелец/имя") }, singleLine = true,
                        isError = typedError != null, supportingText = typedError?.let { e -> { Text(e) } }, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        when (val r = com.dpsmpx.dpai.core.git.RepoRef.parse(typed)) {
                            is com.dpsmpx.dpai.core.result.Outcome.Failure -> typedError = "нужно «владелец/имя»"
                            is com.dpsmpx.dpai.core.result.Outcome.Success -> {
                                val slug = r.value.toString()
                                if (options.none { it.slug.equals(slug, ignoreCase = true) }) {
                                    options = options + com.dpsmpx.dpmeta.app.data.PultRepository.CloneOption(slug, inProjects = false, private = false, gone = true)
                                }
                                val known = options.first { it.slug.equals(slug, ignoreCase = true) }.slug
                                if (checked.none { it.equals(known, ignoreCase = true) }) checked = checked + known
                                typed = ""
                            }
                        }
                    }) { Text("Добавить") }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(shown, key = { it.slug }) { o ->
                        val on = checked.any { it.equals(o.slug, ignoreCase = true) }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(value = on, role = Role.Checkbox) { checked = if (on) checked.filterNot { it.equals(o.slug, ignoreCase = true) } else checked + o.slug },
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
                            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                                Text(o.slug, style = MaterialTheme.typography.bodyMedium)
                                val marks = listOfNotNull("закрытый".takeIf { o.private && !o.gone }, "не из вашего аккаунта".takeIf { o.gone })
                                if (marks.isNotEmpty()) Text(marks.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    TextButton(onClick = { onDone(null) }) { Text(if (prompt.first) "Позже" else "Отмена") }
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    Button(onClick = { onDone(checked) }) { Text("Сохранить (${checked.size})") }
                }
            }
        }
    }
}

/** Отказ: причина словом, код и сообщение — по «Подробнее» (ТЗ, §6.9; UX-13). */
@Composable
internal fun FailureText(what: String, f: Screens.Failure) = Column {
    DiagnosticBlock("$what: ${f.text}", color = MaterialTheme.colorScheme.error)
    Details(f.details)
}

/** Строка итога синхронизации и действий; у отказа — «Подробнее». */
@Composable
private fun StatusText(view: PultView) = Column {
    DiagnosticBlock(view.status)
    if (view.statusDetails.isNotEmpty()) Details(view.statusDetails)
}

@Composable
private fun Details(details: String) {
    var shown by rememberSaveable(details) { mutableStateOf(false) }
    TextButton(onClick = { shown = !shown }) { Text(if (shown) "Скрыть" else "Подробнее") }
    if (shown) DiagnosticBlock(details)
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
private fun PullScreen(project: String, number: Int, checks: String?, loader: Loader, onBack: () -> Unit) {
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
 * Журнал действий (F-44): новые сверху; что, где, когда, как подтверждено и чем
 * кончилось; поиск по всем полям; «Поделиться» — текстом, найденное.
 */
@Composable
private fun JournalScreen(loader: Loader, onBack: () -> Unit) {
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
private fun CommandsScreen(loader: Loader, onBack: () -> Unit) {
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
private fun ProfileName(name: String, color: String?) {
    val c = com.dpsmpx.dpai.ui.ProfileColors.of(color)
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (c != null) {
            val dark = LocalPultLook.current.dark(isSystemInDarkTheme())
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

/**
 * Ветка из карточки (F-14; D-36, D-37): влита ли в основную, голова, защита; удалить.
 * Влитая — окно «что изменится» и PIN (уровень 2); невлитая — красный экран «что будет
 * потеряно безвозвратно» и ввод имени ветки, без биометрии (уровень 3). Основную и
 * защищённую пульт не удаляет. Итог — строкой и в журнале действий (с SHA головы).
 */
@Composable
private fun BranchScreen(project: String, name: String, openPulls: List<Long>, loader: Loader, onBack: () -> Unit) {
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

/**
 * «Спросить Claude» (F-21): модель API-профиля Anthropic из «AI» отвечает о состоянии
 * экосистемы, читая срез инструментами; ответ потоком, под ним — расход токенов. Файл
 * репозитория и файлы с устройства уходят только вместе с вопросом автора.
 * История — на телефоне, зашифрованно. Действий отсюда нет.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AskScreen(nav: Nav.Ask, hasSnapshot: Boolean, projects: List<String>, loader: Loader, askProfileDialog: AskProfileDialog?, onBack: () -> Unit) {
    LaunchedEffect(Unit) { loader.askOpen() }
    var profiles by remember { mutableStateOf<List<AskActions.Profile>?>(null) }
    LaunchedEffect(Unit) { loader.askProfiles { profiles = it } }
    val saved = AskSession.saved
    val running = AskSession.running
    val pending = saved?.queued
    val saving = AskSession.saving
    var addingProfile by remember(nav) { mutableStateOf(false) }
    var refreshingProfiles by remember(nav) { mutableStateOf(false) }
    val canChoose = running == null && pending == null && !saving && !refreshingProfiles
    val ready = profiles.orEmpty().filter { it.hasKey }
    val profile = ready.firstOrNull { it.id == saved?.profile } ?: ready.firstOrNull()
    var models by remember(profile?.id) { mutableStateOf<Outcome<List<AskActions.Model>>?>(null) }
    LaunchedEffect(profile?.id) { profile?.let { p -> loader.askModels(p.id) { models = it } } }
    val modelIds = (models as? Outcome.Success)?.value?.map { it.id }.orEmpty()
    val model = saved?.model?.takeIf { saved.profile == profile?.id && (modelIds.isEmpty() || it in modelIds) }
        ?: AskActions.DEFAULT_MODEL.takeIf { modelIds.isEmpty() || it in modelIds }
        ?: profile?.model?.takeIf { it.isNotBlank() }
        ?: modelIds.firstOrNull()
        ?: AskActions.DEFAULT_MODEL
    val effort = saved?.effort
    var pickModel by remember { mutableStateOf(false) }
    val draftKey = "pult:${Nav.encode(nav)}"
    var asking by rememberSaveable(draftKey) { mutableStateOf(com.dpsmpx.dpai.ui.ChatDrafts.get(draftKey).orEmpty()) }
    androidx.compose.runtime.SideEffect { com.dpsmpx.dpai.ui.ChatDrafts.set(draftKey, asking) }
    var submissionProblem by remember(draftKey) { mutableStateOf<String?>(null) }
    var checkingPoll by remember(draftKey) { mutableStateOf(false) }
    val openPoll = saved?.openPoll()?.takeIf { poll -> ready.any { it.id == poll.profile.value && it.binding == poll.binding } }
    var clearing by remember { mutableStateOf(false) }
    var withFile by rememberSaveable(nav) { mutableStateOf(nav.path != null) }
    var selectedFiles by remember(draftKey) { mutableStateOf<List<AskActions.AttachedDocument>>(emptyList()) }
    var attachmentProblem by remember(draftKey) { mutableStateOf<String?>(null) }
    var file by remember(nav) { mutableStateOf<Outcome<String>?>(null) }
    LaunchedEffect(nav) { if (nav.project != null && nav.path != null) loader.document(nav.project, nav.path) { file = it } }
    val fileText = (file as? Outcome.Success)?.value
    val fileWhy = fileText?.let(AskActions::fileRefusal)
    val documentPath = nav.path?.takeIf { withFile }
    val includeDocument = documentPath != null
    val fromDocument = if (documentPath != null && fileText != null && fileWhy == null) {
        AskActions.AttachedDocument("${nav.project}:$documentPath", documentPath, fileText)
    } else null
    val attached = listOfNotNull(fromDocument) + selectedFiles
    val canCompose = pending == null && !saving
    val room = com.dpsmpx.dpai.files.ChatAttachments.MAX_FILES - selectedFiles.size - if (includeDocument) 1 else 0
    fun addAttachments(incoming: List<AskActions.AttachedDocument>, problems: List<String>) {
        if (pending != null) return
        var next = selectedFiles
        val errors = problems.toMutableList()
        for (document in incoming) {
            if (document == fromDocument || document in next) continue
            val expanded = next + document
            val problem = AskActions.attachmentsRefusal(listOfNotNull(fromDocument) + expanded)
            if (problem == null) next = expanded else errors += "${document.source} — $problem"
        }
        selectedFiles = next
        attachmentProblem = errors.distinct().joinToString("\n").ifEmpty { null }
    }
    val picker = rememberAskDevicePicker(draftKey, room, pending == null, ::addAttachments)
    var chooseAttachmentSource by remember(draftKey, projects) { mutableStateOf(false) }
    var chooseProjectFiles by remember(draftKey, projects) { mutableStateOf(false) }
    if (chooseAttachmentSource && pending == null && projects.isNotEmpty()) com.dpsmpx.dpai.chatui.ChatAttachmentSource(
        onProject = { chooseAttachmentSource = false; chooseProjectFiles = true },
        onDevice = { chooseAttachmentSource = false; picker.pick() },
        onDismiss = { chooseAttachmentSource = false },
    )
    if (chooseProjectFiles && pending == null && projects.isNotEmpty()) androidx.compose.runtime.key(draftKey, projects) {
        AskProjectAttachmentPicker(projects, nav.project, room, loader, ::addAttachments) { chooseProjectFiles = false }
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val entries = saved?.entries.orEmpty()
    LaunchedEffect(entries.size, running != null) { if (entries.isNotEmpty() || running != null) list.animateScrollToItem(entries.size + 1) }
    if (addingProfile && askProfileDialog != null) {
        askProfileDialog({ id, selectedModel ->
            refreshingProfiles = true
            AskSession.choose(id, selectedModel, null)
            loader.askProfiles {
                profiles = it
                refreshingProfiles = false
            }
        }, { addingProfile = false })
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Новый разговор?") },
            text = { Text(if (pending == null) "Прежние вопросы и ответы сотрутся с телефона. Вернуть их нельзя."
                else "Переписка и отложенный вопрос будут удалены с телефона.") },
            confirmButton = { TextButton(enabled = !saving, onClick = { clearing = false; AskSession.clear() }) { Text("Стереть", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("Отмена") } },
        )
    }
    Column(Modifier.fillMaxSize()) {
        com.dpsmpx.dpai.chatui.ChatHeader(title = "Спросить Claude", subtitle = profile?.let { "${it.name} · $model" }, onBack = onBack,
            actions = { if (entries.isNotEmpty() || pending != null) TextButton(enabled = !saving, onClick = { clearing = true }) { Text("Новый разговор") } })
        LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "head") {
                AskSession.problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                when {
                    saved == null && AskSession.problem != null -> Unit
                    profiles == null || saved == null -> Text("Читаю профили и историю…", style = MaterialTheme.typography.bodySmall)
                    ready.isEmpty() -> Text("Нет API-профиля Anthropic с ключом.", style = MaterialTheme.typography.bodySmall)
                    else -> com.dpsmpx.dpai.chatui.ChatTools {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (ready.size > 1) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (p in ready) {
                                        FilterChip(
                                            selected = p.id == profile?.id, enabled = canChoose, onClick = { AskSession.choose(p.id, null, effort) },
                                            label = { ProfileName(p.name, p.color) },
                                        )
                                    }
                                }
                            }
                            TextButton(enabled = canChoose, onClick = { pickModel = !pickModel }) { Text("Модель: $model " + if (pickModel) "▴" else "▾") }
                            if (pickModel) {
                                when (val m = models) {
                                    null -> Text("Читаю список моделей…", style = MaterialTheme.typography.bodySmall)
                                    is Outcome.Failure -> Text("Список моделей не получен: ${m.errors.first().message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                    is Outcome.Success -> for (x in m.value) {
                                        Row(Modifier.fillMaxWidth().toggleable(value = x.id == model, enabled = canChoose, role = Role.RadioButton) { AskSession.choose(profile?.id, x.id, effort); pickModel = false }.padding(vertical = 4.dp)) {
                                            Text((if (x.id == model) "● " else "○ ") + (x.name?.let { "$it (${x.id})" } ?: x.id), style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                            Text("Глубина ответа", style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(selected = effort == null, enabled = canChoose, onClick = { AskSession.choose(profile?.id, model, null) }, label = { Text("как у модели") })
                                for (e in AskActions.EFFORTS) FilterChip(selected = effort == e, enabled = canChoose, onClick = { AskSession.choose(profile?.id, model, e) }, label = { Text(e) })
                            }
                        }
                    }
                }
                if (askProfileDialog != null && profiles != null && saved != null) {
                    TextButton(enabled = canChoose, onClick = { addingProfile = true }) {
                        Text(androidx.compose.ui.res.stringResource(com.dpsmpx.dpai.chatui.R.string.chat_add_api_profile))
                    }
                }
                if (!hasSnapshot) Text("Среза состояния ещё нет: сначала «Обновить» в «Ещё».", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            items(entries.size, key = { "e:$it:${entries[it].at}" }) { i ->
                val e = entries[i]
                val poll = e.poll
                val sendAnswer: ((Int?, String) -> Unit)? = if (poll != null && openPoll?.id == poll.id) {
                    { option, answer ->
                        if (!checkingPoll) {
                            checkingPoll = true
                            loader.askAnswerPoll(poll.id, option, answer) { result ->
                                submissionProblem = (result as? Outcome.Failure)?.errors?.first()?.message
                                checkingPoll = false
                            }
                        }
                    }
                } else null
                com.dpsmpx.dpai.chatui.ChatMessageView(
                    com.dpsmpx.dpai.ui.ChatLine(e.text, "", mine = e.user, work = e.chatWork), failed = e.failed, author = e.model,
                    metadata = buildList {
                        e.files.forEach { add("Файл: ${it.source}") }
                        e.note?.let { add(it) }
                    },
                    poll = poll?.let { question ->
                        { ChatPollCard(question.id.value, question.question.text, question.question.options,
                            if (question.question.allowText) PollQuestion.MAX_ANSWER else 0, question.answer,
                            running != null || saving || checkingPoll, sendAnswer) }
                    },
                    artifacts = { rendered ->
                        val question = entries.getOrNull(i - 1)
                        val documents = remember(e, question, rendered) { AskActions.artifacts(e, question, rendered) }
                        for (document in documents) com.dpsmpx.dpai.chatui.ChatArtifactCard(AskArtifactFile(document))
                    },
                )
            }
            item(key = "running") {
                running?.let { r ->
                    r.step?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                    com.dpsmpx.dpai.chatui.ChatMessageView(com.dpsmpx.dpai.ui.ChatLine(r.text.ifEmpty { "…" }, ""), author = r.model, streaming = true)
                }
            }
        }

        if (pending != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(AskSession.queueProblem ?: "Отправится после текущего ответа", style = MaterialTheme.typography.labelSmall)
                    if (pending.files.isNotEmpty()) Text(pending.files.joinToString { it.source },
                        maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                }
                TextButton(enabled = !saving, onClick = {
                    AskSession.returnToDraft(pending) { result ->
                        when (result) {
                            is Outcome.Failure -> submissionProblem = result.errors.first().message
                            is Outcome.Success -> {
                                val q = result.value
                                asking = q.question
                                com.dpsmpx.dpai.ui.ChatDrafts.set(draftKey, q.question)
                                selectedFiles = q.files
                                withFile = false
                                attachmentProblem = null
                                submissionProblem = null
                            }
                        }
                    }
                }) { Text("Вернуть в черновик") }
            }
        } else if (includeDocument) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    "Файл: ${nav.project}:${nav.path}" + when {
                        file == null -> " — читаю…"
                        file is Outcome.Failure -> " — не прочитан"
                        fileWhy != null -> " — $fileWhy"
                        else -> " (${fileText?.length ?: 0} знаков)"
                    },
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = if (file is Outcome.Failure || fileWhy != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                TextButton(enabled = !saving && !picker.reading, onClick = { withFile = false }) { Text("Убрать") }
            }
        }
        submissionProblem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        val limitProblem = AskActions.attachmentsRefusal(attached)
        (limitProblem ?: attachmentProblem)?.let {
            Text(it, Modifier.heightIn(max = 80.dp).verticalScroll(rememberScrollState()),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        val filesReady = (!includeDocument || fromDocument != null) && limitProblem == null
        saved?.let { com.dpsmpx.dpai.chatui.ChatTotalUsage(remember(it) { it.tokens }) }
        com.dpsmpx.dpai.chatui.ChatComposer(
            voiceKey = draftKey,
            value = pending?.question ?: asking, onValueChange = { if (canCompose) asking = it }, canEdit = canCompose,
            canSend = canCompose && !picker.reading && !refreshingProfiles && profile != null && saved != null && filesReady, queued = running != null,
            onAttach = if (canCompose && saved != null && !picker.reading && room > 0) {
                { if (projects.isEmpty()) picker.pick() else chooseAttachmentSource = true }
            } else null,
            attachments = {
                if (picker.reading) Text("Читаю вложения…", style = MaterialTheme.typography.labelSmall)
                if (pending == null && selectedFiles.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (document in selectedFiles) FilterChip(
                            selected = true, enabled = canCompose && !picker.reading,
                            onClick = { selectedFiles = selectedFiles - document; attachmentProblem = null },
                            label = { Text(document.source + " ✕", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            },
            onStop = if (running != null) ({ AskSession.stop() }) else null,
            onSend = {
                val p = profile ?: return@ChatComposer
                val prompt = AskActions.Prompt(p.id, model, effort, asking, attached, p.binding)
                loader.askSend(prompt, running?.id) { result ->
                    when (result) {
                        is Outcome.Failure -> submissionProblem = result.errors.first().message
                        is Outcome.Success -> {
                            asking = ""
                            com.dpsmpx.dpai.ui.ChatDrafts.set(draftKey, null)
                            withFile = false
                            selectedFiles = emptyList()
                            attachmentProblem = null
                            submissionProblem = null
                        }
                    }
                }
            },
        )
    }

}

/**
 * Поручение Claude (F-22, F-23; D-07): маршрут, шаблон и его поля → окно «Что
 * уйдёт» с текстом целиком → «Поручить» (уровень 1). Маршруты — из подсистемы «AI»;
 * итог — ссылка на облачную сессию (открыть — касанием, D-75) и строка журнала действий.
 */
@Composable
private fun BriefScreen(nav: Nav.Brief, loader: Loader, onBack: () -> Unit) {
    var routes by remember(nav) { mutableStateOf<List<RouteActions.Route>?>(null) }
    var briefs by remember(nav) { mutableStateOf<Outcome<List<com.dpsmpx.dpmeta.formats.Brief>>?>(null) }
    var base by remember(nav) { mutableStateOf<Outcome<Pair<com.dpsmpx.dpai.core.git.RepoRef, String>>?>(null) }
    var journal by remember(nav) { mutableStateOf<List<ActionEntry>>(emptyList()) }
    var reloadJournal by remember(nav) { mutableIntStateOf(0) }
    LaunchedEffect(nav) {
        loader.routes { routes = it }
        loader.briefs { briefs = it }
        loader.base(nav.project) { base = it }
    }
    LaunchedEffect(nav, reloadJournal) { loader.journal { r -> journal = r.valueOrNull().orEmpty() } }
    var routeId by rememberSaveable(nav) { mutableStateOf<String?>(null) }
    var briefKey by rememberSaveable(nav) { mutableStateOf(nav.brief) }
    val values = remember(nav) {
        mutableStateMapOf<String, String>().apply {
        }
    }
    var pending by remember { mutableStateOf<Triple<com.dpsmpx.dpmeta.actions.ActionCommand, com.dpsmpx.dpmeta.formats.Brief, String>?>(null) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val taps = remember { LinkTaps() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
        Text("Поручить Claude — ${nav.project}", style = MaterialTheme.typography.titleMedium)
        result?.let { (ok, line) -> Text(line, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error) }
        link?.let { url -> Button(onClick = { external(context, taps, url) }) { Text("Открыть сессию") } }
        val rs = routes
        val bs = briefs
        val b = base
        when {
            rs == null || bs == null || b == null -> Text("Читаю маршруты и шаблоны…", style = MaterialTheme.typography.bodySmall)
            bs is Outcome.Failure -> Text("Шаблоны не разобраны: " + bs.errors.first().let { "${it.message} (${it.subject})" }, color = MaterialTheme.colorScheme.error)
            b is Outcome.Failure -> Text("Не выйдет: ${b.errors.first().message}", color = MaterialTheme.colorScheme.error)
            rs.none { it.hasToken } -> Text(
                "Маршрутов с токеном нет. Завести маршрут: вкладка «AI» → «Настройки AI» → «Маршруты Claude Code».",
                style = MaterialTheme.typography.bodySmall,
            )
            bs is Outcome.Success && bs.value.isEmpty() -> Text("Шаблонов поручений в сборке нет.", color = MaterialTheme.colorScheme.error)
            bs is Outcome.Success -> {
                val list = bs.value
                val (repo, branch) = (b as Outcome.Success).value
                val route = rs.firstOrNull { it.id == routeId && it.hasToken } ?: RouteActions.pick(rs, nav.project)
                val brief = list.firstOrNull { it.key == briefKey } ?: RouteActions.pickBrief(list, route, nav.brief)
                Text("$repo · основная ветка $branch", style = MaterialTheme.typography.bodySmall)
                Text("Маршрут", fontWeight = FontWeight.SemiBold)
                for (r in rs) {
                    Row(Modifier.fillMaxWidth().toggleable(value = r.id == route?.id, enabled = r.hasToken && !running, role = Role.RadioButton) { routeId = r.id }.padding(vertical = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(if (r.id == route?.id) "● " else "○ ")
                        ProfileName(r.name + listOfNotNull(r.project, if (r.hasToken) null else "нет токена").joinToString(" · ").let { if (it.isEmpty()) "" else " — $it" }, r.color)
                    }
                }
                // F-19: только то, что знает приложение; расход подписки — на claude.ai.
                if (route != null) {
                    val count = RouteActions.firedLastHour(journal, rs, route, com.dpsmpx.dpai.core.clock.Clock.SYSTEM.now())
                    Text(RouteActions.hourLine(count), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { external(context, taps, RouteActions.USAGE_PAGE) }) { Text("Расход подписки — на claude.ai") }
                }
                Text("Поручение", fontWeight = FontWeight.SemiBold)
                for (x in list) {
                    Row(Modifier.fillMaxWidth().toggleable(value = x.key == brief?.key, enabled = !running, role = Role.RadioButton) { briefKey = x.key }.padding(vertical = 4.dp)) {
                        Text((if (x.key == brief?.key) "● " else "○ ") + x.title)
                    }
                }
                if (brief != null) {
                    for (f in brief.fields) {
                        OutlinedTextField(
                            value = values[f.name].orEmpty(), onValueChange = { values[f.name] = it }, label = { Text(f.label) },
                            singleLine = !f.multiline, minLines = if (f.multiline) 3 else 1, enabled = !running, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    val rendered = brief.render(RouteActions.builtIn(nav.project, repo, branch), values.toMap())
                    if (rendered is Outcome.Failure && brief.missing(values.toMap()).isEmpty()) {
                        Text(rendered.errors.first().message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        enabled = rendered is Outcome.Success && route != null && !running,
                        onClick = {
                            val text = (rendered as Outcome.Success).value
                            result = null
                            link = null
                            pending = Triple(RouteActions.command(route!!, nav.project, repo, brief, text), brief, text)
                        },
                    ) { Text("Дальше: что уйдёт") }
                }
            }
        }
        if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    pending?.let { (c, brief, text) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Что уйдёт") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (line in RouteActions.preview(c, brief)) Text(line, style = MaterialTheme.typography.bodySmall)
                    androidx.compose.foundation.layout.Box(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    running = true
                    loader.act(PullActions.Request(c, PullActions.Way.SHOWN, text = text)) { r ->
                        running = false
                        when (r) {
                            is Outcome.Success -> {
                                result = true to "Готово: ${r.value.detail}"
                                link = r.value.link
                            }
                            is Outcome.Failure -> {
                                val e = r.errors.first()
                                // F-20: при пределе — подсказка о другом маршруте; сам пульт не переключает.
                                result = false to "Не выполнено: ${e.message}" + RouteActions.limitHint(e.code, routes.orEmpty(), c.params["route_id"])
                            }
                        }
                        reloadJournal++
                    }
                }) { Text("Поручить") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Отмена") } },
        )
    }
}

/**
 * Новый issue в репозитории проекта (F-26): заголовок и текст → окно «Что уйдёт» →
 * «Отправить» (уровень 1, D-07). Итог — строкой в окне и в журнале действий.
 */
@Composable
private fun IssueDialog(project: String, loader: Loader, onClose: () -> Unit) {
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
private fun IdeAskDialog(project: String, path: String, access: IdeOpen.Access, loader: Loader, onRead: (() -> Unit)?, onDone: (String?) -> Unit) {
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
private fun PathsDialog(project: String, user: com.dpsmpx.dpmeta.model.UserProject, loader: Loader, onClose: () -> Unit, onSaved: () -> Unit) {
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
private fun EditScreen(project: String, path: String, loader: Loader, onBack: () -> Unit) {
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
                                            h.startsWith("+ ") -> Color(com.dpsmpx.dpai.ui.AppPalette.semantic(com.dpsmpx.dpai.ui.AppPalette.Role.DONE, LocalPultLook.current.dark(isSystemInDarkTheme())))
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

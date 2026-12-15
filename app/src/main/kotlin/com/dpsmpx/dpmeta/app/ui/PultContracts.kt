package com.dpsmpx.dpmeta.app.ui

import com.dpsmpx.dpai.chatui.StudioLayout
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.actions.ActionEntry
import com.dpsmpx.dpmeta.actions.ActionResult
import com.dpsmpx.dpmeta.app.data.CommandSession
import com.dpsmpx.dpmeta.app.screens.AskActions
import com.dpsmpx.dpmeta.app.screens.BranchActions
import com.dpsmpx.dpmeta.app.screens.CommandActions
import com.dpsmpx.dpmeta.app.screens.EditActions
import com.dpsmpx.dpmeta.app.screens.IdeOpen
import com.dpsmpx.dpmeta.app.screens.PublishActions
import com.dpsmpx.dpmeta.app.screens.PullActions
import com.dpsmpx.dpmeta.app.screens.RouteActions
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.formats.CommandSpec
import com.dpsmpx.dpmeta.github.GitHub
import com.dpsmpx.dpmeta.github.PullDetail
import com.dpsmpx.dpmeta.metrics.EcosystemState
import com.dpsmpx.dpmeta.metrics.FeedEvent
import com.dpsmpx.dpmeta.metrics.MetricPoint

/** Отступы пульта (ТЗ, §9). Цвета — не здесь: тема приложения одна (D-74), смысловые — `AppPalette`. */
object Tokens {
    val gap = StudioLayout.medium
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
    val licensesLoaded: Boolean = false,
    val licenseWarnings: List<String> = emptyList(),
    val aboutRepository: String? = null,
    /** Интервал фонового обновления, минуты (D-149): 0 — выключено. */
    val backgroundMinutes: Int = com.dpsmpx.dpmeta.app.data.BackgroundSync.DEFAULT,
    /** Итог последнего фонового запуска; не было — `null`. */
    val backgroundLine: String? = null,
    /** Рабочие проекты на устройстве (D-150) от оболочки; `null` — подсистемы «AI» нет. */
    val local: List<Screens.LocalProject>? = null,
    /** Окно знакомства — само, при первом запуске (D-150). */
    val intro: Boolean = false,
    val projectRepositories: Map<String, com.dpsmpx.dpai.core.git.RepoRef> = emptyMap(),
)

/**
 * Окно «Проекты пульта» (D-176): [options] — репозитории аккаунта и уже выбранные, которых в нём
 * нет; [checked] — отмеченные по порядку; [first] — первый вход: «Позже» вместо «Отмена».
 */
data class ProjectsPrompt(val options: List<com.dpsmpx.dpmeta.app.data.PultRepository.CloneOption>, val checked: List<String>, val first: Boolean)

/**
 * Окно выбора клонов (D-70): все репозитории аккаунта, реестр — сверху;
 * [checked] — отмеченные заранее (при первом входе — реестр); [first] —
 * первый вход: «Позже» спросит снова.
 */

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

package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.RepositoryId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.tasks.TaskEconomy
import com.dpsmpx.dpai.verification.VerificationProfile
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.verification.VerifyStage
import com.dpsmpx.dpai.verification.VerifyStep
import kotlin.time.Duration.Companion.seconds

/**
 * Проект контроллера (D-35): репозиторий на одном target, каталог рабочих
 * деревьев задач там же, ветка интеграции и шаги проверки. Задачи
 * проекта идут на его target: рабочие деревья — на его диске. Id проекта и
 * репозитория постоянны — по ним журнал узнаёт деревья после перезапуска.
 *
 * [claude] — ход Claude идёт на другом target (D-50): там слот и вход
 * Claude, а дерево остаётся здесь и доступно ходу по MCP через SSH.
 */
data class ProjectEntry(
    val project: ProjectId,
    val repository: RepositoryId,
    val target: ExecutionTargetId,
    val root: String,
    val worktreeRoot: String,
    val integrationBranch: String,
    val checks: List<VerifyStep>,
    val claude: ClaudeRoute? = null,
    val economy: TaskEconomy = TaskEconomy.DEFAULT,
) {
    fun repository(): Repository = Repository(repository, target, root)

    /** Профиль проверки: шаги уровня NORMAL; без шагов — проверки нет, итог честно `COMPLETION_UNVERIFIED` (D-23). */
    fun profile(): VerificationProfile? = checks.takeIf { it.isNotEmpty() }?.let { VerificationProfile(project, mapOf(VerifyLevel.NORMAL to it)) }
}

/**
 * Ход Claude проекта — на другом target (D-50): [target] — где Claude и
 * слот; [identityFile], [knownHostsFile] — ключ SSH и known_hosts на нём (на
 * телефоне — пути внутри proot, где идёт Claude), которыми он ходит на
 * target проекта.
 */
data class ClaudeRoute(val target: ExecutionTargetId, val identityFile: String, val knownHostsFile: String? = null)

/** Поля шага, редактируемые владельцем проекта. Команда хранится как argv. */
data class VerifyStepDraft(val name: String, val command: String, val timeout: String, val stage: VerifyStage, val required: Boolean) {
    companion object {
        fun of(step: VerifyStep): VerifyStepDraft = VerifyStepDraft(
            step.name, ManualProfile.quote(step.command), step.timeout.inWholeSeconds.toString(), step.stage, step.required,
        )

        fun validate(rows: List<VerifyStepDraft>): Outcome<List<VerifyStep>> {
            if (rows.size > ManualProfile.MAX_STEPS)
                return Outcome.failure(DiagCode.VALUE_INVALID, "слишком много шагов проверки (до ${ManualProfile.MAX_STEPS})")
            val names = mutableSetOf<String>()
            val steps = rows.mapIndexed { i, draft ->
                val step = ManualStep(draft.name.trim(), ProjectForm.words(draft.command).orEmpty(), draft.timeout.trim().toLongOrNull() ?: 0)
                if (!step.valid || step.command.first().isBlank() || step.command.first().startsWith("-"))
                    return Outcome.failure(DiagCode.VALUE_INVALID, "шаг ${i + 1}: проверьте название, команду и таймаут в секундах")
                if (!names.add(step.name))
                    return Outcome.failure(DiagCode.VALUE_INVALID, "название шага повторяется: ${step.name}")
                VerifyStep(step.name, step.command, draft.required, step.timeoutSeconds.seconds, draft.stage)
            }
            if (steps.isNotEmpty() && steps.none { it.required })
                return Outcome.failure(DiagCode.VERIFICATION_PROFILE_MISSING, "отметьте хотя бы один обязательный шаг")
            return Outcome.success(steps.sortedBy(VerifyStep::stage))
        }
    }
}

/** Форма проекта: пути — абсолютные на target, ветка — без пробелов и `..`, проверка — команда строкой. */
object ProjectForm {
    private val BRANCH = Regex("[A-Za-z0-9._/-]{1,100}")

    /** Ключ на телефоне по умолчанию: внутри proot Alpine, где идёт Claude (`docs/SETUP_PC_WINDOWS.md`, §7). */
    const val DEFAULT_IDENTITY = "/root/.ssh/dpai_workspace"

    fun validate(
        ids: IdGenerator,
        target: TargetEntry,
        root: String,
        worktreeRoot: String,
        branch: String,
        check: String,
        claudeOn: TargetEntry? = null,
        identityFile: String = "",
        knownHostsFile: String = "",
    ): Outcome<ProjectEntry> {
        fun absolute(p: String) = if (target.platform == com.dpsmpx.dpai.execution.target.TargetPlatform.WINDOWS) Regex("""[A-Za-z]:[\\/].*""").matches(p) else p.startsWith("/")
        val r = root.trim()
        val w = worktreeRoot.trim()
        if (!absolute(r) || r.any { it.isISOControl() }) return Outcome.failure(DiagCode.VALUE_INVALID, "каталог репозитория — абсолютный путь на target", "root")
        if (!absolute(w) || w.any { it.isISOControl() } || w == r) return Outcome.failure(DiagCode.VALUE_INVALID, "каталог рабочих деревьев — абсолютный путь на target, не сам репозиторий", "worktreeRoot")
        val b = branch.trim()
        if (!BRANCH.matches(b) || ".." in b || b.startsWith("-")) return Outcome.failure(DiagCode.VALUE_INVALID, "ветка интеграции недопустима", "branch")
        val argv = words(check) ?: return Outcome.failure(DiagCode.VALUE_INVALID, "в команде проверки незакрытая кавычка", "check")
        if (argv.firstOrNull()?.startsWith("-") == true) return Outcome.failure(DiagCode.VALUE_INVALID, "команда проверки не начинается с «-»", "check")
        val steps = if (argv.isEmpty()) emptyList() else listOf(VerifyStep("проверка", argv))
        val route = when {
            claudeOn == null || claudeOn.id == target.id -> {
                if (target.configDir == null) return Outcome.failure(DiagCode.VALUE_INVALID, "у target проекта нет каталога Claude: выберите, где работает Claude", "claude")
                null
            }
            else -> {
                if (claudeOn.configDir == null) return Outcome.failure(DiagCode.VALUE_INVALID, "у ${claudeOn.label} нет каталога Claude", "claude")
                // Дерево по SSH (D-50) — не для Linux в приложении: к нему снаружи по SSH не попасть, а из него к ПК —
                // нужен свой ключ в госте. «В приложении» — Claude и дерево в одном Linux (D-75, шаг 5).
                if (target.inApp || claudeOn.inApp) {
                    return Outcome.failure(DiagCode.UNSUPPORTED, "«в приложении» — Claude и дерево в одном Linux: выберите тот же target", "claude")
                }
                val key = identityFile.trim()
                val known = knownHostsFile.trim().takeIf { it.isNotEmpty() }
                fun bad(p: String) = !p.startsWith("/") || p.any { it.isISOControl() || it == '\'' } || p.startsWith("-")
                if (bad(key)) return Outcome.failure(DiagCode.VALUE_INVALID, "ключ SSH — абсолютный путь на ${claudeOn.label}", "identityFile")
                if (known != null && bad(known)) return Outcome.failure(DiagCode.VALUE_INVALID, "known_hosts — абсолютный путь на ${claudeOn.label}", "knownHostsFile")
                ClaudeRoute(claudeOn.id, key, known)
            }
        }
        return Outcome.success(ProjectEntry(ids.next(IdKinds.PROJECT), ids.next(IdKinds.REPOSITORY), target.id, r, w, b, steps, route))
    }

    /**
     * Слова команды проверки из поля ввода (ревью A-86): через пробелы, а
     * `'…'` и `"…"` — одно слово, как в оболочке. Деление по пробелам
     * ломало кавычки (`python -c "import x"`), и проверка падала всегда.
     * `\` — обычный знак: на target с Windows это разделитель пути.
     * Незакрытая кавычка — `null`.
     */
    internal fun words(text: String): List<String>? {
        val out = mutableListOf<String>()
        val word = StringBuilder()
        var inWord = false
        var quote: Char? = null
        for (c in text) {
            when {
                quote != null -> if (c == quote) quote = null else word.append(c)
                c == '\'' || c == '"' -> {
                    quote = c
                    inWord = true
                }
                c.isWhitespace() -> if (inWord) {
                    out += word.toString()
                    word.clear()
                    inWord = false
                }
                else -> {
                    word.append(c)
                    inWord = true
                }
            }
        }
        if (quote != null) return null
        if (inWord) out += word.toString()
        return out
    }
}

/** Проект приложения — документ `dpai.app-project` (`docs/DATA_MODEL.md`). */
object ProjectBook {
    const val FORMAT = "dpai.app-project"
    /** v3 — этап, обязательность и таймаут шага; v1 и v2 читаются с прежними значениями. */
    const val VERSION = 4

    fun toJson(p: ProjectEntry): JsonObject = JsonObject(
        linkedMapOf<String, JsonValue>(
            *FormatHeader.write(FORMAT, if (p.economy == TaskEconomy.DEFAULT) 3 else VERSION),
            "project" to JsonString(p.project.value), "repository" to JsonString(p.repository.value), "target" to JsonString(p.target.value),
            "root" to JsonString(p.root), "worktreeRoot" to JsonString(p.worktreeRoot), "integrationBranch" to JsonString(p.integrationBranch),
            "checks" to JsonArray(p.checks.map { s -> JsonObject.of(
                "name" to JsonString(s.name), "command" to JsonArray(s.command.map(::JsonString)),
                "stage" to JsonString(s.stage.name), "required" to JsonBool(s.required),
                "timeoutSeconds" to JsonNumber.of(s.timeout.inWholeSeconds),
            ) }),
        ).also { m ->
            if (p.economy != TaskEconomy.DEFAULT) m["economy"] = p.economy.json()
            p.claude?.let { c ->
                m["claude"] = JsonObject(
                    linkedMapOf<String, JsonValue>("target" to JsonString(c.target.value), "identityFile" to JsonString(c.identityFile))
                        .also { o -> c.knownHostsFile?.let { o["knownHostsFile"] = JsonString(it) } },
                )
            }
        },
    )

    fun fromJson(value: JsonValue): Outcome<ProjectEntry> {
        val d = DiagnosticCollector()
        val f = JsonFields.root(value, d) ?: return Outcome.Failure(d.all)
        val version = FormatHeader.read(f, FORMAT, 1..VERSION, d) ?: return Outcome.Failure(d.all)
        val project = f.string("project")?.let { IdKinds.PROJECT.parse(it).valueOrNull() }
        val repository = f.string("repository")?.let { IdKinds.REPOSITORY.parse(it).valueOrNull() }
        val target = f.string("target")?.let { IdKinds.TARGET.parse(it).valueOrNull() }
        val root = f.string("root")
        val worktreeRoot = f.string("worktreeRoot")
        val branch = f.string("integrationBranch")
        val checks = f.array("checks")?.items?.mapIndexedNotNull { i, v ->
            val o = v as? JsonObject ?: return@mapIndexedNotNull null.also { d.error(DiagCode.FIELD_TYPE, "ожидался объект", "$.checks[$i]") }
            val s = JsonFields(o, "$.checks[$i]", d)
            val name = s.string("name")
            val command = s.array("command")?.items?.map { (it as? JsonString)?.value }
            val stage = if (version < 3) VerifyStage.INSTRUMENTAL else s.string("stage")?.let { code -> VerifyStage.entries.firstOrNull { it.name == code } }
            val required = if (version < 3) true else s.boolean("required")
            val timeout = if (version < 3) 1800L else s.long("timeoutSeconds")
            s.finish()
            if (name.isNullOrBlank() || command.isNullOrEmpty() || command.any { it == null } || stage == null ||
                required == null || timeout == null || timeout !in 1..86400) {
                d.error(DiagCode.VALUE_INVALID, "недопустимый шаг проверки", s.path)
                null
            } else VerifyStep(name, command.filterNotNull(), required, timeout.seconds, stage)
        }
        if (checks != null && checks.map { it.name }.toSet().size != checks.size)
            d.error(DiagCode.VALUE_INVALID, "имена шагов проверки повторяются", "$.checks")
        val claude = if (version >= 2) {
            f.optObj("claude")?.let { c ->
                val t = c.string("target")?.let { IdKinds.TARGET.parse(it).valueOrNull() }
                val key = c.string("identityFile")
                val known = c.optString("knownHostsFile")
                c.finish()
                if (t == null || key == null) null.also { d.error(DiagCode.VALUE_INVALID, "маршрут Claude не читается", "$.claude") } else ClaudeRoute(t, key, known)
            }
        } else {
            null
        }
        val economy = if (version >= 4) {
            val raw = f.raw("economy") as? JsonObject
            runCatching { TaskEconomy.read(requireNotNull(raw)) }.getOrNull().also {
                if (it == null) d.error(DiagCode.VALUE_INVALID, "профиль расходов не читается", "$.economy")
            }
        } else TaskEconomy.DEFAULT
        f.finish()
        if (d.hasErrors || project == null || repository == null || target == null || root == null || worktreeRoot == null || branch == null || checks == null || economy == null) {
            return Outcome.Failure(d.all.ifEmpty { listOf(com.dpsmpx.dpai.core.diagnostics.Diagnostic.error(DiagCode.VALUE_INVALID, "проект не читается", "$")) })
        }
        return Outcome.success(ProjectEntry(project, repository, target, root, worktreeRoot, branch, checks, claude, economy))
    }
}

/**
 * Рабочие проекты приложения (`DPmetaApp:D-147`; D-179) — документ `dpai.app-projects`:
 * список проектов, [selected] — какой показывают экраны (`null` — первый), [liveProject] —
 * чей контур живёт в прежнем каталоге журнала `live/` (назначается один раз и не
 * переназначается: журнал одного проекта не достаётся другому). Прежний документ
 * `dpai.app-project` читается как список из одного проекта с `live/`.
 */
data class Projects(val projects: List<ProjectEntry>, val selected: ProjectId? = null, val liveProject: ProjectId? = null) {
    /** Выбранный проект: [selected], если он в списке, иначе первый; пусто — `null`. */
    val current: ProjectEntry? get() = projects.firstOrNull { it.project == selected } ?: projects.firstOrNull()

    /** Каталог журнала контура проекта [id] от каталога данных контроллера. */
    fun journalDir(id: ProjectId): String = if (id == liveProject) "live" else "live-projects/${id.value}"

    /**
     * Добавить или заменить проект (по id) и сделать его выбранным. Первый проект при
     * пустом [liveProject] получает `live/` — как одиночный проект до D-179.
     */
    fun put(p: ProjectEntry): Outcome<Projects> {
        val replaced = projects.any { it.project == p.project }
        if (!replaced && projects.size >= MAX) return Outcome.failure(DiagCode.VALUE_INVALID, "рабочих проектов — не больше $MAX")
        // Форма проекта даёт новые id каждый раз: дубликат — тот же каталог на том же target.
        if (projects.any { it.project != p.project && (it.repository == p.repository || it.target == p.target && it.root.trimEnd('/', '\\') == p.root.trimEnd('/', '\\')) }) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "этот репозиторий уже есть в рабочих проектах")
        }
        val list = if (replaced) projects.map { if (it.project == p.project) p else it } else projects + p
        return Outcome.success(copy(projects = list, selected = p.project, liveProject = liveProject ?: if (projects.isEmpty()) p.project else null))
    }

    /** Привязка чата не меняет выбор проекта для остальных экранов и не затирает настройки. */
    fun registerForChat(p: ProjectEntry): Outcome<Projects> {
        if (p in projects) return Outcome.success(this)
        if (projects.any { it.project == p.project })
            return Outcome.failure(DiagCode.STATE_CONFLICT, "Настройки проекта изменились. Выберите его заново")
        return when (val added = put(p)) {
            is Outcome.Failure -> added
            is Outcome.Success -> Outcome.success(added.value.copy(selected = current?.project ?: p.project))
        }
    }

    /** Убрать проект [id]; выбран был он — выбран первый из оставшихся. `live/` за ним остаётся. */
    fun remove(id: ProjectId): Projects = copy(projects = projects.filter { it.project != id }, selected = selected.takeIf { it != id })

    fun select(id: ProjectId): Outcome<Projects> =
        if (projects.any { it.project == id }) Outcome.success(copy(selected = id)) else Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "такого рабочего проекта нет", id.value)

    companion object {
        const val FORMAT = "dpai.app-projects"
        const val VERSION = 1
        const val MAX = 12
        val EMPTY = Projects(emptyList())

        fun toJson(p: Projects): JsonObject = JsonObject(
            linkedMapOf<String, JsonValue>(*FormatHeader.write(FORMAT, VERSION), "projects" to JsonArray(p.projects.map(ProjectBook::toJson))).also { m ->
                p.selected?.let { m["selected"] = JsonString(it.value) }
                p.liveProject?.let { m["liveProject"] = JsonString(it.value) }
            },
        )

        /** Новый формат или прежний одиночный `dpai.app-project` (тогда его контур — в `live/`). */
        fun fromJson(value: JsonValue): Outcome<Projects> {
            val o = value as? JsonObject ?: return Outcome.failure(DiagCode.FIELD_TYPE, "ожидался объект", "$")
            if ((o["format"] as? JsonString)?.value == ProjectBook.FORMAT) {
                return when (val one = ProjectBook.fromJson(value)) {
                    is Outcome.Failure -> one
                    is Outcome.Success -> Outcome.success(Projects(listOf(one.value), one.value.project, one.value.project))
                }
            }
            val d = DiagnosticCollector()
            val f = JsonFields.root(value, d) ?: return Outcome.Failure(d.all)
            FormatHeader.read(f, FORMAT, 1..VERSION, d) ?: return Outcome.Failure(d.all)
            val items = f.array("projects")?.items.orEmpty().mapIndexed { i, v ->
                when (val r = ProjectBook.fromJson(v)) {
                    is Outcome.Failure -> { d.error(DiagCode.VALUE_INVALID, "проект не читается: ${r.diagnostics.first().message}", "$.projects[$i]"); null }
                    is Outcome.Success -> r.value
                }
            }
            val selected = f.optString("selected")?.let { IdKinds.PROJECT.parse(it).valueOrNull() }
            val live = f.optString("liveProject")?.let { IdKinds.PROJECT.parse(it).valueOrNull() }
            f.finish()
            val list = items.filterNotNull()
            if (list.map { it.project }.toSet().size != list.size) d.error(DiagCode.VALUE_INVALID, "проект в списке дважды", "$.projects")
            if (d.hasErrors) return Outcome.Failure(d.all)
            return Outcome.success(Projects(list, selected, live))
        }
    }
}

package com.dpsmpx.dpmeta.app

import androidx.compose.runtime.MutableState
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpmeta.app.data.AskSession
import com.dpsmpx.dpmeta.app.data.PultRepository
import com.dpsmpx.dpmeta.app.screens.AskActions
import com.dpsmpx.dpmeta.app.ui.Loader
import com.dpsmpx.dpmeta.app.ui.PultView
import com.dpsmpx.dpmeta.github.GitHub
import java.util.concurrent.ExecutorService

/** Запросы экранов пульта. Операции с GitHub и локальными клонами выполняются в пуле процесса. */
internal class PultLoader(
    private val activity: PultActivity,
    private val pool: ExecutorService,
    private val repo: PultRepository,
    private val view: MutableState<PultView>,
    private val host: PultActivity.LoaderHost,
) : Loader {
    private fun <T> run(work: (Secret) -> Outcome<T>, done: (Outcome<T>) -> Unit) = host.withToken { token ->
        if (token == null) {
            done(Outcome.failure(DiagCode.GITHUB_AUTH_EXPIRED, "нет токена GitHub или нужен новый вход", "github"))
        } else if (!pool.isShutdown) {
            pool.execute {
                val r = work(token)
                activity.runOnUiThread {
                    done(r)
                    view.value = view.value.copy(names = repo.names())
                }
            }
        }
    }

    /**
     * Сначала клон (UX-9): склонированное читается без сети, токена и окна PIN;
     * клона нет или он не отмечен — GitHub по токену.
     */
    private fun <T> localFirst(local: () -> Outcome<T>?, remote: (Secret) -> Outcome<T>, done: (Outcome<T>) -> Unit) {
        if (pool.isShutdown) return
        pool.execute {
            val r = runCatching(local).getOrNull()
            activity.runOnUiThread {
                if (r != null) {
                    done(r)
                    // Реестр мог прочитаться из клона — ссылки `Проект:путь` работают и до синхронизации.
                    view.value = view.value.copy(names = repo.names())
                } else {
                    run(remote, done)
                }
            }
        }
    }

    override fun directory(project: String, dir: String, done: (Outcome<List<GitHub.Entry>>) -> Unit) =
        localFirst({ repo.localDirectory(project, dir, host.clonesSelected()) }, { repo.directory(it, project, dir) }, done)

    override fun document(project: String, path: String, done: (Outcome<String>) -> Unit) =
        localFirst({ repo.localDocument(project, path, host.clonesSelected()) }, { repo.document(it, project, path) }, done)

    override fun projectPaths(project: String): com.dpsmpx.dpmeta.model.UserProject? = repo.userProject(project)

    override fun guestRoot(project: String): String? = repo.userProject(project)?.repo?.let(com.dpsmpx.dpmeta.app.screens.IdeOpen::guestRoot)

    override fun ideAccess(project: String, done: (com.dpsmpx.dpmeta.app.screens.IdeOpen.Access) -> Unit) =
        background({ runCatching { host.ideAccess(project) }.getOrDefault(com.dpsmpx.dpmeta.app.screens.IdeOpen.Access.Unavailable) }, done)

    override fun openInIde(project: String, path: String, adopt: Boolean, done: (Outcome<Unit>) -> Unit) =
        background({ runCatching { host.ideOpen(project, path, adopt) }.getOrElse { Outcome.failure(DiagCode.INTERNAL_ERROR, "IDE: ${it.javaClass.simpleName}", project) } }, done)

    override fun repairSync(project: String, problems: List<com.dpsmpx.dpmeta.metrics.SourceError>, done: (Outcome<Unit>) -> Unit) =
        background({
            runCatching {
                val slug = repo.userProject(project)?.repo
                    ?: return@background Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "проекта нет в списке пульта")
                val id = host.workingCopy(slug)
                    ?: return@background Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "У проекта нет рабочей папки IDE. Откройте проект в IDE и начните чат.")
                host.repairSyncIntent(id, com.dpsmpx.dpmeta.app.screens.SyncRepairPrompt.build(slug.toString(), problems))
            }.getOrElse { Outcome.failure(DiagCode.INTERNAL_ERROR, "не удалось передать исправление в чат (${it.javaClass.simpleName})") }
        }) { result ->
            when (result) {
                is Outcome.Failure -> done(result)
                is Outcome.Success -> {
                    if (!activity.isDestroyed && !activity.isFinishing) activity.startActivity(result.value)
                    done(Outcome.success(Unit))
                }
            }
        }

    override fun saveProjectPaths(project: String, docs: List<String>, checklists: List<String>): Outcome<Unit> =
        repo.saveProjectPaths(project, docs, checklists)

    override fun pull(project: String, number: Int, done: (Outcome<Pair<com.dpsmpx.dpai.core.git.RepoRef, com.dpsmpx.dpmeta.github.PullDetail>>) -> Unit) =
        run({ repo.pull(it, project, number) }, done)

    override fun pullCard(project: String, number: Int, done: (Outcome<com.dpsmpx.dpmeta.app.screens.PullActions.Card>) -> Unit) =
        run({ repo.pullCard(it, project, number) }, done)

    /**
     * Действие с PR (F-12; D-07): подтверждение создаётся здесь и только после ответа
     * человека — окно экрана (уровень 1) или ещё PIN или отпечаток (уровень 2). Отмена
     * PIN — «не подтверждено», исполнитель не вызывается.
     */
    override fun act(request: com.dpsmpx.dpmeta.app.screens.PullActions.Request, done: (Outcome<com.dpsmpx.dpmeta.actions.ActionResult>) -> Unit) {
        val c = request.command
        // Итог — и в журнал отладки (D-39): вид, цель, уровень, итог или код; без текста команды.
        val logged: (Outcome<com.dpsmpx.dpmeta.actions.ActionResult>) -> Unit = { r ->
            host.debugLog("действия", "${c.kind.code} ${c.target.display} ур.${c.level.code}: " + when (r) {
                is Outcome.Success -> "готово"
                is Outcome.Failure -> "${r.errors.first().code}"
            })
            done(r)
        }
        fun go(confirm: (com.dpsmpx.dpmeta.actions.Actions) -> com.dpsmpx.dpmeta.actions.Confirmation) =
            if (c.kind == com.dpsmpx.dpmeta.actions.ActionKind.ROUTE_RUN) {
                // Маршрут (F-22): токен GitHub не нужен — запуск идёт мостом к «AI».
                background({
                    repo.fire(c, confirm, request.text.orEmpty()) { id, t -> host.fireRoute(id, t) }.also { r ->
                        // F-58 (D-161): запуск — в ленту и в правила (по умолчанию уведомления нет, кроме предела).
                        if (r is Outcome.Success) {
                            val app = activity.applicationContext
                            runCatching { com.dpsmpx.dpmeta.app.data.PultAlerts.postEvents(app, listOf(repo.routineFired(c, r.value.link, host.routes())), Clock.SYSTEM.now()) }
                        }
                    }
                }, logged)
            } else {
                run({ repo.act(it, c, confirm, request.text) }, logged)
            }
        when (request.way) {
            com.dpsmpx.dpmeta.app.screens.PullActions.Way.SHOWN -> go { it.shown(c) }
            com.dpsmpx.dpmeta.app.screens.PullActions.Way.TYPED -> go { it.typedName(c, request.typed) }
            com.dpsmpx.dpmeta.app.screens.PullActions.Way.DEVICE -> Lock.ask(
                activity, "Подтвердите: ${c.kind.what}", pinOnly = false,
                onOpen = { go { it.deviceConfirmed(c) } },
                onDenied = { _, why -> logged(Outcome.failure(DiagCode.DEVICE_AUTH_REQUIRED, "не подтверждено: $why", c.target.display)) },
            )
        }
    }

    override fun repo(project: String, done: (Outcome<com.dpsmpx.dpai.core.git.RepoRef>) -> Unit) = run({ repo.repoFor(it, project) }, done)

    override fun viewer(done: (Outcome<String>) -> Unit) = run({ repo.viewer(it) }, done)

    /**
     * «Опубликовать» (D-150): окно экрана — подтверждение уровня 1; репозиторий — через
     * политику и журнал действий (D-07), затем ветка — Git проекта. Репозиторий уже есть
     * (повтор после неудачной отправки) — создаётся не второй раз, а только отправка.
     */
    override fun publish(project: com.dpsmpx.dpmeta.app.screens.Screens.LocalProject, name: String, done: (Outcome<com.dpsmpx.dpmeta.app.screens.PublishActions.Published>) -> Unit) =
        run({ token ->
            val login = when (val v = repo.viewer(token)) {
                is Outcome.Failure -> return@run v
                is Outcome.Success -> v.value
            }
            val ref = when (val r = com.dpsmpx.dpai.core.git.RepoRef.of(login, name)) {
                is Outcome.Failure -> return@run r
                is Outcome.Success -> r.value
            }
            val c = com.dpsmpx.dpmeta.app.screens.PublishActions.command(ref, project)
            val link = when (val r = repo.act(token, c, { it.shown(c) })) {
                is Outcome.Success -> r.value.link.also { host.debugLog("действия", "${c.kind.code} ${c.target.display} ур.${c.level.code}: готово") }
                // Повтор после неудачной отправки: репозиторий пуст — только отправка; иначе — отказ создания как есть.
                is Outcome.Failure -> if (repo.awaitsFirstPush(token, ref, "main")) "https://github.com/$ref" else {
                    host.debugLog("действия", "${c.kind.code} ${c.target.display} ур.${c.level.code}: ${r.errors.first().code}")
                    return@run r
                }
            }
            when (val p = host.publishPush(project.id, com.dpsmpx.dpmeta.app.screens.PublishActions.url(ref), token)) {
                is Outcome.Failure -> Outcome.failure(p.errors.first().code, "репозиторий $ref есть; " + p.errors.first().message, "$ref")
                is Outcome.Success -> Outcome.success(com.dpsmpx.dpmeta.app.screens.PublishActions.Published(link, "Опубликовано: $ref, ${p.value}."))
            }
        }, done)

    override fun editable(project: String, path: String, done: (Outcome<com.dpsmpx.dpmeta.app.screens.EditActions.Edit>) -> Unit) =
        run({ repo.editable(it, project, path) }, done)

    override fun branch(project: String, name: String, done: (Outcome<com.dpsmpx.dpmeta.app.screens.BranchActions.View>) -> Unit) =
        run({ repo.branch(it, project, name) }, done)

    override fun journal(done: (Outcome<List<com.dpsmpx.dpmeta.actions.ActionEntry>>) -> Unit) = background({ repo.journal() }, done)

    override fun routes(done: (List<com.dpsmpx.dpmeta.app.screens.RouteActions.Route>) -> Unit) =
        background({ runCatching { host.routes() }.getOrDefault(emptyList()) }, done)

    /** Шаблоны (F-23) — файлы `config/briefs/<ключ>.md`, собранные в APK; один не разобран — отказ с местом. */
    override fun briefs(done: (Outcome<List<com.dpsmpx.dpmeta.formats.Brief>>) -> Unit) = background({
        val names = runCatching { activity.assets.list("briefs")?.filter { it.endsWith(".md") }?.sorted() }.getOrNull().orEmpty()
        val out = mutableListOf<com.dpsmpx.dpmeta.formats.Brief>()
        var bad: Outcome.Failure? = null
        for (n in names) {
            val text = runCatching { activity.assets.open("briefs/$n").use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull() ?: continue
            when (val b = com.dpsmpx.dpmeta.formats.BriefFormat.parse(text, n.removeSuffix(".md"), "briefs/$n")) {
                is Outcome.Success -> out += b.value
                is Outcome.Failure -> if (bad == null) bad = b
            }
        }
        bad ?: Outcome.success(out.toList())
    }, done)

    override fun base(project: String, done: (Outcome<Pair<com.dpsmpx.dpai.core.git.RepoRef, String>>) -> Unit) =
        run({ repo.base(it, project) }, done)

    override fun askProfiles(done: (List<com.dpsmpx.dpmeta.app.screens.AskActions.Profile>) -> Unit) =
        background({ runCatching { host.askProfiles() }.getOrDefault(emptyList()) }, done)

    override fun askModels(profile: String, done: (Outcome<List<com.dpsmpx.dpmeta.app.screens.AskActions.Model>>) -> Unit) =
        background({ host.askModels(profile) }, done)

    /** История — зашифрованным файлом рядом с данными пульта; читается один раз на процесс. */
    override fun askOpen() =
        com.dpsmpx.dpmeta.app.data.AskSession.load(com.dpsmpx.dpmeta.app.data.AskStore(NioVfs(activity.noBackupFilesDir.toPath().resolve("dpmeta"))))

    private fun askBridge() = object : AskSession.Bridge {
        override fun binding(profile: String): String? =
            host.askProfiles().firstOrNull { it.id == profile && it.hasKey }?.binding

        override fun ask(request: AskActions.Request, onCancel: (() -> Unit) -> Unit, onText: (String) -> Unit,
                         tool: (String, JsonObject) -> Pair<String, Boolean>): Outcome<AskActions.Answer> =
            host.ask(request, onCancel, onText, tool)
    }

    private fun askSnapshot(): AskActions.Snapshot {
        val v = view.value
        return AskActions.Snapshot(v.state, v.feed, v.history, Clock.SYSTEM.now())
    }

    override fun askSend(prompt: AskActions.Prompt, after: Long?, done: (Outcome<Unit>) -> Unit) {
        host.debugLog("спросить", "вопрос: модель ${prompt.model}, знаков ${prompt.question.length}, вложений ${prompt.files.size}")
        AskSession.send(askBridge(), ::askSnapshot, prompt, after, done)
    }

    override fun askAnswerPoll(id: OperationId, option: Int?, text: String, done: (Outcome<Unit>) -> Unit) =
        AskSession.answerPoll(askBridge(), ::askSnapshot, id, option, text, done)

    /** Работа без токена GitHub — в пуле, итог — на главном потоке. */
    private fun <T> background(work: () -> T, done: (T) -> Unit) {
        if (pool.isShutdown) return
        pool.execute {
            val r = work()
            activity.runOnUiThread { done(r) }
        }
    }

    /** Реестр команд (F-40, F-43; D-82) — `config/commands.toml` в APK, реестр проектов — из среза или клона. */
    override fun commands(done: (Outcome<com.dpsmpx.dpmeta.app.screens.CommandActions.Catalog>) -> Unit) = background({
        val text = runCatching { activity.assets.open(PultActivity.COMMANDS_ASSET).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()
        val parsed = if (text == null) {
            Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "реестра команд нет в сборке", PultActivity.COMMANDS_ASSET)
        } else {
            com.dpsmpx.dpmeta.formats.CommandFormat.parse(text, PultActivity.COMMANDS_ASSET)
        }
        when (parsed) {
            is Outcome.Failure -> parsed
            is Outcome.Success -> when (val reg = repo.commandProjects()) {
                is Outcome.Failure -> reg
                is Outcome.Success -> Outcome.success(
                    com.dpsmpx.dpmeta.app.screens.CommandActions.Catalog(
                        parsed.value.commands,
                        reg.value,
                        com.dpsmpx.dpmeta.app.screens.CommandActions.anyProjects(reg.value) { java.io.File(repo.cloneDir(it), ".git").isDirectory },
                    ),
                )
            }
        }
    }, done)

    /** Готовность команды на месте (D-82): Linux, пакеты, клон, каталог, скрипт — и рабочее дерево. */
    override fun commandCheck(
        spec: com.dpsmpx.dpmeta.formats.CommandSpec,
        registry: com.dpsmpx.dpmeta.model.ProjectCatalog,
        project: String?,
        done: (Outcome<com.dpsmpx.dpmeta.app.screens.CommandActions.Checked>) -> Unit,
    ) = background({
        when (val sp = com.dpsmpx.dpmeta.app.screens.CommandActions.spot(spec, registry, project)) {
            is Outcome.Failure -> sp
            is Outcome.Success -> {
                val spot = sp.value
                val clone = repo.cloneDir(spot.repo)
                val hasClone = java.io.File(clone, ".git").isDirectory
                val workdir = spot.inClone.isEmpty() || java.io.File(clone, spot.inClone).isDirectory
                val script = com.dpsmpx.dpmeta.app.screens.CommandActions.scriptInClone(spec, spot)?.let { java.io.File(clone, it).isFile }
                val linux = runCatching { host.commandLinux() }.getOrDefault(com.dpsmpx.dpmeta.app.screens.CommandActions.Linux.UNSUPPORTED)
                val missing = if (linux == com.dpsmpx.dpmeta.app.screens.CommandActions.Linux.READY) runCatching { host.commandMissing(spec.packages) }.getOrDefault(spec.packages) else spec.packages
                val facts = com.dpsmpx.dpmeta.app.screens.CommandActions.Facts(linux, missing, hasClone, hasClone && workdir, script?.let { hasClone && it })
                Outcome.success(
                    com.dpsmpx.dpmeta.app.screens.CommandActions.Checked(
                        spot,
                        if (hasClone) repo.worktree(spot.repo) else null,
                        com.dpsmpx.dpmeta.app.screens.CommandActions.readiness(spec, spot, facts),
                        if (linux == com.dpsmpx.dpmeta.app.screens.CommandActions.Linux.READY) missing else emptyList(),
                    ),
                )
            }
        }
    }, done)

    override fun commandInstall(packages: List<String>, done: (Outcome<List<String>>) -> Unit) =
        background({ runCatching { host.commandInstall(packages) }.getOrElse { Outcome.failure(DiagCode.INTERNAL_ERROR, "сбой: ${it.javaClass.simpleName}", "apk") } }, done)

    /**
     * Запуск команды (D-82): уровень 0 — сразу; уровень 1 — после окна «что изменится»
     * экрана, через политику и журнал `:core:actions` (D-07). Итог — и в журнал отладки
     * (D-39): id, проект, итог; без вывода.
     */
    override fun commandStart(spec: com.dpsmpx.dpmeta.formats.CommandSpec, checked: com.dpsmpx.dpmeta.app.screens.CommandActions.Checked) {
        val key = com.dpsmpx.dpmeta.app.data.CommandSession.key(spec.id, checked.spot.project)
        val argv = com.dpsmpx.dpmeta.app.screens.CommandActions.argv(spec)
        val job = com.dpsmpx.dpmeta.app.data.CommandSession.Job { onLine, onStop ->
            val started = com.dpsmpx.dpai.core.clock.Clock.SYSTEM.now().epochMillis
            fun seconds() = (com.dpsmpx.dpai.core.clock.Clock.SYSTEM.now().epochMillis - started) / 1000
            fun run(): Outcome<com.dpsmpx.dpmeta.app.screens.CommandActions.Exit> =
                host.commandRun(checked.spot.guestDir, argv, spec.timeoutMinutes, onLine, onStop)
            if (spec.level == 1) {
                val c = com.dpsmpx.dpmeta.app.screens.CommandActions.command(spec, checked.spot, checked.tree)
                when (val r = repo.runCommand(c, { it.shown(c) }, ::run)) {
                    is Outcome.Failure -> r
                    is Outcome.Success -> Outcome.success("Готово: ${r.value.detail} (${seconds()} с).")
                }
            } else {
                when (val r = run()) {
                    is Outcome.Failure -> r
                    is Outcome.Success -> if (r.value.code == 0) {
                        Outcome.success(com.dpsmpx.dpmeta.app.screens.CommandActions.exitLine(r.value, seconds()))
                    } else {
                        Outcome.failure(DiagCode.PROCESS_EXIT_NONZERO, com.dpsmpx.dpmeta.app.screens.CommandActions.exitLine(r.value, seconds()).removeSuffix("."), key)
                    }
                }
            }
        }
        com.dpsmpx.dpmeta.app.data.CommandSession.start(key, job) { r ->
            host.debugLog("команды", "${spec.id} ${checked.spot.project} ур.${spec.level}: " + when (r) {
                is Outcome.Success -> "готово"
                is Outcome.Failure -> "${r.errors.first().code}"
            })
        }
    }

    /** Экспорт журнала (F-44): текстом через системное «Поделиться». */
    override fun share(subject: String, text: String) {
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_SUBJECT, subject)
            .putExtra(android.content.Intent.EXTRA_TEXT, text)
        activity.startActivity(android.content.Intent.createChooser(send, subject))
    }

    override fun declineIde(project: String) = host.declineIde(project)

    override fun cloneAndOpen(project: String, path: String, done: (Outcome<Unit>) -> Unit) =
        host.cloneAndOpen(project, path, done)
}

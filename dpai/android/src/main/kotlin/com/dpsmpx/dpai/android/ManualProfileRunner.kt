package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.ControlView
import com.dpsmpx.dpai.ui.LiveSystem
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.WorkspaceLocation
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Запуск и остановка ручных профилей, включая продолжение после перезапуска приложения. */
internal class ManualProfileRunner(
    private val controller: Controller,
    private val context: android.content.Context?,
    private val lock: ReentrantLock,
    private val currentView: () -> ControlView?,
    private val workspaceLocked: (ProjectEntry) -> com.dpsmpx.dpai.ui.ProjectWorkspaceView,
    private val current: () -> ControlView,
    private val workspaceGit: (ProjectEntry, WorkspaceLocation) -> Outcome<com.dpsmpx.dpai.git.GitStatus>,
    private val workspace: () -> com.dpsmpx.dpai.ui.ProjectWorkspaceView?,
) {
    private val manualStopEpoch = java.util.concurrent.atomic.AtomicLong()

    fun stopManualProfile() { manualStopEpoch.incrementAndGet(); resumeManualProfile(stopRequested = true) }

    private fun manualClient(target: TargetEntry): com.dpsmpx.dpai.execution.agent.AgentClient? {
        val host = context?.takeIf { target.inApp }?.let { com.dpsmpx.dpai.android.linux.LinuxSetup.agentHost(it, controller.version) }
        return controller.profileAgent(target, host)
    }

    /** Единственный worker живёт вне экрана. После рестарта start не повторяется (D-134). */
    fun resumeManualProfile(stopRequested: Boolean = false) {
        val app = context ?: return
        val active = controller.manualProfiles.snapshot().active ?: return
        if (!controller.manualProfiles.blocked) return
        val acceptedAt = java.util.concurrent.atomic.AtomicLong()
        LongJobs.get(app).start(LongJobs.WORKSPACE_PROFILE, "Ручной профиль", LongJobs.GUEST,
            onAccepted = { acceptedAt.set(manualStopEpoch.get()) },
            onFinished = { (app.applicationContext as? DpaiApplication)?.studioChanged() }) {
            val client = manualClient(active.target)
                ?: return@start LongJobs.Done("target недоступен; пауза сохраняется", failed = true)
            watchManual(client) { stopRequested || manualStopEpoch.get() != acceptedAt.get() }
        }
    }

    /** Сам выбирает последний открытый PR origin; успешная подготовка обновляет привязку до BUILD. */
    fun startLatestPr(p: ProjectEntry, location: com.dpsmpx.dpai.ui.WorkspaceLocation,
        build: com.dpsmpx.dpai.ui.ManualProfile? = null, choices: Map<String, String>? = null): Boolean {
        if (location.task != null) return false
        var ready = false
        return startManualProfile(p, location, com.dpsmpx.dpai.ui.LatestPullRequest.profile(), sourceRefresh = true,
            onFinished = { done, result -> ready = !done.failed && result.complete },
            afterFinished = {
                if (ready && build != null) {
                    val current = workspace()
                    if (current?.project?.project == p.project) startManualProfile(current.project, current.main, build, choices)
                }
            })
    }

    /** [choices] — варианты параметров (D-183); null — последний выбор. Раскрываются до prepare. */
    fun startManualProfile(p: ProjectEntry, location: com.dpsmpx.dpai.ui.WorkspaceLocation, profile: com.dpsmpx.dpai.ui.ManualProfile,
        choices: Map<String, String>? = null,
        cancelled: () -> Boolean = { false },
        expectedTarget: TargetEntry? = null,
        onPrepared: ((com.dpsmpx.dpai.ui.ManualRun) -> Unit)? = null,
        environment: Boolean = false,
        beforePrepare: (() -> Outcome<Unit>)? = null,
        environmentSnapshot: Boolean = true,
        sourceRefresh: Boolean = false,
        afterFinished: (() -> Unit)? = null,
        automationHooks: Boolean = true,
        parent: LongJobs.Permit? = null,
        automationOwner: String? = null,
        onFinished: ((LongJobs.Done, com.dpsmpx.dpai.ui.ManualRunView) -> Unit)? = null): Boolean {
        val app = context ?: return false
        if (sourceRefresh && (environment || location.task != null || !com.dpsmpx.dpai.ui.LatestPullRequest.isProfile(profile))) return false
        if (environment && (profile.kind != com.dpsmpx.dpai.ui.ManualProfileKind.DEPENDENCIES || beforePrepare == null)) return false
        val jobs = LongJobs.get(app)
        val key = if (parent == null) LongJobs.WORKSPACE_PROFILE else LongJobs.WORKSPACE_CHILD
        val ownView = java.util.concurrent.atomic.AtomicReference<com.dpsmpx.dpai.ui.ManualRunView?>(null)
        val acceptedAt = java.util.concurrent.atomic.AtomicLong()
        val hooks = automationHooks && profile.kind == com.dpsmpx.dpai.ui.ManualProfileKind.BUILD && location.task == null
        return jobs.start(key, "Ручной профиль", LongJobs.GUEST, parent = parent,
            onAccepted = { acceptedAt.set(manualStopEpoch.get()) },
            onFinished = { done ->
                (app.applicationContext as? DpaiApplication)?.studioChanged()
                onFinished?.invoke(done, ownView.get() ?: controller.manualProfiles.snapshot())
            }, afterFinished = { afterFinished?.invoke() }) {
            fun stopped() = cancelled() || manualStopEpoch.get() != acceptedAt.get()
            if (stopped()) return@start LongJobs.Done("Запуск отменён до подготовки", failed = true)
            val permit = jobs.permit(key)
            if (hooks) {
                val before = AutomationWorkflows.dispatch(app, p.project, com.dpsmpx.dpai.automation.AutomationTrigger.BEFORE_BUILD,
                    permit?.runId.orEmpty() + ":before", com.dpsmpx.dpai.core.hashing.Hashing.sha256(profile.toJson()).hex,
                    cancelled = ::stopped, parent = permit, approvalOwner = automationOwner)
                if (before is Outcome.Failure) return@start LongJobs.Done(before.errors.first().message, failed = true)
            }
            val target = controller.targets().firstOrNull { it.id == location.target }
                ?: return@start LongJobs.Done("target удалён", failed = true)
            if (expectedTarget != null && target != expectedTarget) return@start LongJobs.Done("подключение target изменилось; откройте проект заново", failed = true)
            // Параметры (D-183): встроенные и выбранные — в шаги и окружение; в якорь — уже раскрытый профиль.
            val chosen = choices ?: controller.manualProfiles.choices(p, profile.kind)
            val resolved = if (environment) profile else when (val r = profile.resolve(com.dpsmpx.dpai.ui.ManualVars.builtIns(p, target, location) + chosen)) {
                is Outcome.Failure -> return@start LongJobs.Done(r.errors.first().message, failed = true)
                is Outcome.Success -> r.value
            }
            if (choices != null && !environment) controller.manualProfiles.saveChoices(p, profile.kind, choices)
            // Older saved/manual Gradle profiles may omit needs despite building
            // Android variants. Infer only recognizable Android tasks/artifacts;
            // never require the SDK for a plain Java/Kotlin Gradle project.
            val buildNeeds = if (target.inApp && com.dpsmpx.dpai.ui.ToolchainDoctor.needsAndroidSdk(resolved))
                resolved.needs + com.dpsmpx.dpai.ui.ManualNeed.ANDROID_SDK else resolved.needs
            val requested = if (buildNeeds == resolved.needs) resolved else resolved.copy(needs = buildNeeds)
            // Что профилю нужно (D-186): в Linux приложения — проверка до запуска и ANDROID_HOME в окружение шагов;
            // на ПК-target SDK — его собственный.
            val ready = if (target.inApp && requested.needs.isNotEmpty()) {
                val rootfs = java.io.File(app.filesDir, com.dpsmpx.dpai.android.linux.LinuxSetup.environment(app).rootfs)
                val guest = { path: String -> java.io.File(rootfs, path.removePrefix("/")) }
                val missing = com.dpsmpx.dpai.ui.AndroidSdk.missing(requested.needs, { guest(it).exists() },
                    guest(com.dpsmpx.dpai.ui.AndroidSdk.HOME + "/ndk").list()?.isNotEmpty() == true)
                if (missing.isNotEmpty()) return@start LongJobs.Done(com.dpsmpx.dpai.ui.AndroidSdk.hint(missing), failed = true)
                requested.copy(env = com.dpsmpx.dpai.ui.AndroidSdk.env(requested.needs, requested.env)).takeIf { it.valid }
                    ?: return@start LongJobs.Done("окружение шагов переполнено: добавьте ANDROID_HOME в профиль сами", failed = true)
            } else requested
            // Проверка наличия SDK идёт ДО JVM: иначе отсутствующий SDK маскируется
            // отказом Alpine HotSpot и человек бесконечно повторяет apk add openjdk.
            // Для Android/Gradle используется только Bionic JDK, как у Termux.
            if (target.inApp && com.dpsmpx.dpai.ui.ToolchainDoctor.needsJvm(ready)) {
                val host = com.dpsmpx.dpai.android.linux.LinuxSetup.guestHost(app)
                    ?: return@start LongJobs.Done("PRECHECK_FAILED: Linux приложения недоступен; BUILD не запускался", failed = true)
                val androidBuild = ready.needs.any { it == com.dpsmpx.dpai.ui.ManualNeed.ANDROID_SDK || it == com.dpsmpx.dpai.ui.ManualNeed.ANDROID_NDK }
                when (val java = com.dpsmpx.dpai.ui.ToolchainDoctor.buildJvmPreflight(host, app.applicationInfo.targetSdkVersion, nativeAndroid = androidBuild, cancelled = cancelled)) {
                    is Outcome.Failure -> return@start LongJobs.Done(java.diagnostics.first().message, failed = true)
                    is Outcome.Success -> Unit
                }
            }
            // Сборка в Linux приложения пишет на диск телефона — под защитой места (DPmetaApp:D-113); на ПК-target место — его.
            if (profile.kind != com.dpsmpx.dpai.ui.ManualProfileKind.CHECK && target.inApp) {
                (StorageSpace.check(app, com.dpsmpx.dpai.storage.space.SpaceGuard.Kind.BUILD, null, "ручная сборка проекта") as? Outcome.Failure)
                    ?.let { return@start LongJobs.Done(it.diagnostics.first().message, failed = true) }
            }
            val client = manualClient(target) ?: return@start LongJobs.Done("агент target недоступен", failed = true)
            val capability = client.profiles()
            if (capability is Outcome.Failure) return@start LongJobs.Done("обновите агент target для ручных профилей: ${capability.errors.first().message}", failed = true)
            if (beforePrepare != null) when (val allowed = beforePrepare()) {
                is Outcome.Failure -> return@start LongJobs.Done(allowed.diagnostics.first().message, failed = true)
                is Outcome.Success -> Unit
            }
            val prepared = lock.withLock {
                if (stopped()) return@withLock Outcome.failure(DiagCode.CANCELLED_BY_USER, "запуск отменён до подготовки")
                // PR мог только что сохранить новую ветку: BUILD не ждёт фонового такта.
                current()
                val fresh = controller.project()
                val allowed = fresh?.let { workspaceLocked(it).allow(p, location, true) }
                    ?: return@withLock Outcome.failure(DiagCode.STATE_CONFLICT, "проект отключён")
                if (allowed is Outcome.Failure) return@withLock allowed
                if (controller.targets().firstOrNull { it.id == target.id } != target || (currentView() as? LiveSystem)?.orchestrator?.manualProfileFree() != true) {
                    return@withLock Outcome.failure(DiagCode.WORKTREE_OWNED, "контур занят; дождитесь завершения сессий и команд")
                }
                if (!Drafts.recovery.value.ready) return@withLock Outcome.failure(DiagCode.STATE_CONFLICT, "сначала дождитесь восстановления черновиков")
                if (Drafts.dirtyIn(location, target.inApp)) return@withLock Outcome.failure(DiagCode.STATE_CONFLICT, "сначала сохраните или отмените правки редактора в этом дереве")
                controller.manualProfiles.prepare(p, target, location, ready)
            }
            if (prepared is Outcome.Failure) return@start LongJobs.Done(prepared.errors.first().message, failed = true)
            val ownRun = (prepared as Outcome.Success).value
            onPrepared?.invoke(ownRun)
            if (stopped()) {
                controller.manualProfiles.stop(client)
                return@start LongJobs.Done("Запуск отменён до команды", failed = true)
            }
            if (environment) {
                // Bootstrap не требует работающего git. Снимок — уже под штатной долговечной паузой.
                if (environmentSnapshot) when (val snap = EnvSnapshotStore.take(app, "План окружения API")) {
                    is Outcome.Failure -> { controller.manualProfiles.failBeforeLaunch(client, snap.diagnostics.first().message); return@start LongJobs.Done(snap.diagnostics.first().message, failed = true) }
                    is Outcome.Success -> Unit
                }
                if (stopped()) { controller.manualProfiles.stop(client); return@start LongJobs.Done("План окружения отменён до команды", failed = true) }
                controller.manualProfiles.launch(ownRun, client)
                return@start watchManual(client, ::stopped)
            }
            // Только этот фиксированный профиль сам меняет ветку. Все проверки свободного дерева,
            // черновиков и durable prepare выше сохраняются; обычный BUILD по-прежнему сверяет ветку.
            if (sourceRefresh) {
                controller.manualProfiles.launch(ownRun, client)
                return@start watchManual(client, ::stopped)
            }
            // Проверка Git уже под долговечной паузой: такт не сменит дерево между status и start.
            val git = workspaceGit(p, location)
            val status = git.valueOrNull()
            val gitProblem = when {
                git is Outcome.Failure -> "Git перед CHECK/BUILD: ${git.diagnostics.first().message}; команды не запускались"
                status == null -> "не удалось получить состояние Git; команды CHECK/BUILD не запускались"
                status.branch != location.branch -> "ветка Git «${status.branch}» отличается от выбранной в IDE «${location.branch}»; обновите привязку проекта или переключите ветку — команды не запускались"
                status.head == null -> "Git не вернул HEAD выбранного дерева; команды не запускались"
                status.conflicted.isNotEmpty() -> "в Git есть неразрешённые конфликты: ${status.conflicted.take(5).joinToString()}; команды не запускались"
                else -> null
            }
            if (gitProblem != null) {
                controller.manualProfiles.failBeforeLaunch(client, gitProblem)
                return@start LongJobs.Done(gitProblem, failed = true)
            }
            // HEAD дерева — в историю запуска (D-156): какая версия кода собиралась.
            if (stopped()) {
                controller.manualProfiles.stop(client)
                return@start LongJobs.Done("Запуск отменён до команды", failed = true)
            }
            controller.manualProfiles.launch(ownRun, client, status?.head)
            val result = watchManual(client, ::stopped)
            ownView.set(controller.manualProfiles.snapshot())
            if (permit != null) com.dpsmpx.dpai.ui.ManualAutomationResult.evidence(ownRun.id, ownView.get()!!).valueOrNull()?.let {
                jobs.result(key, permit.runId, it)
            }
            if (hooks && !stopped()) {
                val after = AutomationWorkflows.dispatch(app, p.project, com.dpsmpx.dpai.automation.AutomationTrigger.AFTER_BUILD,
                    permit?.runId.orEmpty() + ":after", com.dpsmpx.dpai.core.hashing.Hashing.sha256(ownRun.id.value + result.note).hex,
                    cancelled = ::stopped, parent = permit, approvalOwner = automationOwner)
                if (after is Outcome.Failure) return@start LongJobs.Done(after.errors.first().message, result.output, failed = true)
            }
            result
        }
    }

    private suspend fun watchManual(client: com.dpsmpx.dpai.execution.agent.AgentClient, cancelled: () -> Boolean = { false }): LongJobs.Done {
        while (controller.manualProfiles.blocked) {
            val keep = if (cancelled()) controller.manualProfiles.stop(client) else controller.manualProfiles.poll(client)
            if (!keep) break
            kotlinx.coroutines.delay(1500)
        }
        val final = controller.manualProfiles.snapshot()
        return LongJobs.Done(final.note, final.output.lines().takeLast(100), failed = !final.complete)
    }
}

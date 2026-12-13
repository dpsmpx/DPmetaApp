package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.git.OverlapVerdict
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.WAIT_STATES
import com.dpsmpx.dpai.sessions.Sessions
import com.dpsmpx.dpai.tasks.ReviewRole
import com.dpsmpx.dpai.tasks.TaskRecord
import com.dpsmpx.dpai.tasks.Tasks

internal fun Orchestrator.planApiRoutes(profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
    fresh: (TaskRecord) -> com.dpsmpx.dpai.tasks.TaskFacts,
    only: TaskId?,
): Outcome<List<com.dpsmpx.dpai.tasks.ApiQueueRoute>> {
    if (storageBroken || externalPause()) return Outcome.failure(DiagCode.STATE_CONFLICT, "контур приостановлен или журнал недоступен")
    aiAdmission.failure()?.let { return Outcome.failure(DiagCode.STATE_CONFLICT, "режим ИИ не прочитан: $it") }
    val policy = aiAdmission.snapshot().policy ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "общий режим ИИ не настроен")
    val history by lazy { com.dpsmpx.dpai.monitoring.TaskRouteHistory.build(tasks, sessions) }
    return Outcome.success(com.dpsmpx.dpai.tasks.ApiQueueRouting.plan(tasksLogic, tasks, clock.now(), profiles, policy, fresh,
        eligible = { t -> (only == null || t.id == only) && apiRecoveryReason(t.id) == null && openSessions(t.id).isEmpty() && pinned(t.id) == null &&
            t.lastReason != DiagCode.CHAT_POLL_WAITING && apiRouteOverlapAllows(t) },
        economy = config.economy.mode, history = { history[it.policy.taskClass to it.policy.apiRole].orEmpty() }))
}

internal fun Orchestrator.evaluateApiLaunch(task: TaskId, selected: AiModelRef, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
    fresh: com.dpsmpx.dpai.tasks.TaskFacts): Outcome<ApiTaskLaunchPlan> {
    fun denied(message: String): Outcome<ApiTaskLaunchPlan> =
        Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, message, "task $task")
    if (storageBroken || externalPause() || inBatch || documents == null)
        return denied("контур или долговечное хранилище недоступны")
    val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет задачи", "task $task")
    if (tasksLogic.ready(tasks, clock.now()).none { it.id == task } || t.archived ||
        t.dependencies.any { tasks.tasks[it]?.state != TaskState.DONE } ||
        t.excludedSlot != null || pinned(task) != null || t.lastReason == DiagCode.CHAT_POLL_WAITING ||
        openSessions(task).isNotEmpty() || apiRecoveryReason(task) != null ||
        !apiRouteOverlapAllows(t)) return denied("задача не допускает новый API-ход")
    (taskPlanBase(t) as? Outcome.Failure)?.let { return it }
    if (t.policy.maxBudgetUsdCents != null)
        return denied("API-провайдер не обеспечивает жёсткий денежный лимит")
    val scope = t.scope ?: return denied("нужна явная область записи")
    if (scope.isEmpty() || scope.any { !Tasks.validScopePath(it) }) return denied("область записи пуста или недопустима")
    val repository = config.repository ?: return denied("нет репозитория задачи")
    val root = config.worktreeRoot
    if (git == null || root.isNullOrBlank() || root == repository.root)
        return denied("нет доступной изолированной рабочей области")
    val verification = config.profile ?: return denied("нужен проектный профиль обязательной проверки")
    if (verifier.plan(verification, config.level).valueOrNull().orEmpty().none { it.required })
        return denied("нужен обязательный шаг профильной проверки")
    val target = config.apiTarget?.takeIf { it.id == repository.target } ?: targets.firstOrNull { it.id == repository.target }
        ?: return denied("target дерева не зарегистрирован для задач")
    if (target.id in control.disabledTargets || activeOn(target.id) >= target.maxSessions ||
        !target.capabilities.containsAll(t.capabilities) ||
        control.maxSessions?.let { activeTotal() >= it } == true)
        return denied("target недоступен или нет свободного места")
    if (taskWorktree(task)?.owner != null) return denied("дерево уже занято")
    val context = when (val p = config.contextProfile()) { is Outcome.Failure -> return p; is Outcome.Success -> p.value }
    if (scope.any { !context.allowed(it) }) return denied("область записи вне профиля контекста")
    aiAdmission.failure()?.let { return denied("режим ИИ не прочитан") }
    val quota = checkQuota(task, null, selected.profile?.value, selected.backend)
    if (quota is Outcome.Failure) return quota
    val mode = aiAdmission.snapshot()
    val policy = mode.policy ?: return denied("общий режим ИИ не настроен")
    if (!selected.api || t.policy.model?.let { it != selected.model } == true)
        return denied("выбранная API-модель не соответствует политике задачи")
    val assessment = t.policy.routingAssessment(fresh)
    if (assessment.unknown.isNotEmpty()) return denied("уточните факты о сложности: " + assessment.unknown.joinToString())
    val reviewRoles = t.policy.plannedReviews()
    if (assessment.independentAudit && ReviewRole.SECURITY !in reviewRoles)
        return denied("добавьте независимое ревью безопасности для критической задачи")
    if (t.policy.reviewExecutor == null && reviewRoles.any { role ->
            apiReviewSelection(profiles, policy, role, assessment, setOf(selected), context.maxTokens).candidates.isEmpty()
        }) return denied("для выбранных ролей нужны другие разрешённые API-модели с подходящими возможностями")
    if (t.policy.reviewExecutor != null && policy.allowed.none {
            it.backend == AiModelRef.native(t.policy.reviewer, null).backend &&
                it.model != null && !it.model.equals(selected.model, ignoreCase = true)
        }) return denied("разрешите точную независимую CLI-модель ревью")
    val request = com.dpsmpx.dpai.tasks.ModelRouteRequest(t.policy.apiRole, assessment,
        requiredTools = setOf("list_files", "read_file", "write_file", "replace_text", "delete_file"),
        minimumContextTokens = context.maxTokens, requiresCode = true,
        requiresReasoning = assessment.difficulty >= com.dpsmpx.dpai.tasks.TaskDifficulty.COMPLEX,
        allowedProfiles = setOf(selected), confirmedAssessment = ReviewRole.SECURITY in reviewRoles)
    val match = com.dpsmpx.dpai.tasks.ModelTaskRouter.select(profiles, policy, request)
    if (match.candidates.none { it.ref == selected }) return denied("API-модель не подходит для задачи: " +
        (match.blocked ?: match.rejected[selected])?.name.orEmpty())
    val caps = profiles.singleOrNull { it.model.isNotBlank() && com.dpsmpx.dpai.accounts.AiModelRef.api(it) == selected }?.capabilities
        ?: return denied("профиль API-модели неоднозначен или отсутствует")
    return Outcome.success(ApiTaskLaunchPlan(config.project, t, target.id, selected, caps, context, fresh, assessment, mode.revision))
}

internal fun Orchestrator.reserveApiLaunch(expected: ApiTaskLaunchPlan, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
    fresh: com.dpsmpx.dpai.tasks.TaskFacts): Outcome<PreparedApiTask> {
    val plan = when (val checked = previewApiLaunch(expected.task.id, expected.model, profiles, fresh)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (plan != expected) return Outcome.failure(DiagCode.STATE_CONFLICT, "маршрут, факты или задача изменились после выбора")
    val store = documents ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет хранилища API-намерений")
    val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет Git для подготовки API-задачи")
    val task = plan.task.id
    val worktreeBase = when (val base = taskPlanBase(plan.task)) {
        is Outcome.Failure -> return base
        is Outcome.Success -> base.value ?: config.integrationBranch?.let { "refs/heads/$it" }
    }
    val session = ids.next(IdKinds.SESSION)
    val reservation = when (val reserved = aiAdmission.prepareApi("task:" + session.value, plan.model, plan.modeRevision)) {
        is Outcome.Failure -> return reserved
        is Outcome.Success -> reserved.value
    }
    var handed = false
    try {
        val created = when (val c = sessionsLogic.createApi(sessions, session, "api:" + session.value, task, plan.target, plan.model, clock.now())) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        commitSessions(created.events)
        val path = prepareWorktree(task, session, worktreeBase)
        val tree = taskWorktree(task)
        if (path == null || tree == null || tree.owner != session || tree.path != path ||
            tree.path == config.repository?.root || tree.branch == config.integrationBranch) {
            failLaunch(task, session, DiagCode.WORKTREE_MISSING, countAttempt = false)
            return Outcome.failure(DiagCode.WORKTREE_MISSING, "изолированное дерево не подготовлено")
        }
        val status = when (val observed = g.status(path)) {
            is Outcome.Failure -> { failLaunch(task, session, DiagCode.GIT_COMMAND_FAILED, countAttempt = false); return observed }
            is Outcome.Success -> observed.value
        }
        val baseHead = status.head
        if (baseHead == null || !ApiTaskRunIdentity.validHead(baseHead) || status.branch != tree.branch || !status.clean) {
            failLaunch(task, session, DiagCode.STATE_CONFLICT, countAttempt = false)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "для первого API-хода требуется чистое дерево с подтверждённым HEAD")
        }
        val started = when (val e = tasksLogic.start(tasks, task, clock.now())) {
            is Outcome.Failure -> { failLaunch(task, session, DiagCode.STATE_CONFLICT, countAttempt = false); return e }
            is Outcome.Success -> e.value
        }
        val starting = sessionsLogic.transition(sessions, session, SessionState.STARTING, clock.now()).valueOrNull()
            ?: error("API-сессия не QUEUED")
        val running = sessionsLogic.transition(Sessions.applyAll(sessions, starting), session, SessionState.RUNNING, clock.now()).valueOrNull()
            ?: error("API-сессия не STARTING")
        val runs = ApiTaskRunStore(store)
        val scope = plan.task.scope.orEmpty()
        val revision = config.chatArtifactRevision?.invoke(task, tree, plan.context)
        if (revision != null) {
            val identity = ApiTaskRunIdentity(plan.project, task, session, tree.id, plan.target, plan.model,
                ApiTaskRunIdentity.binding(revision, scope), baseHead, plan.assessment.difficulty)
            when (val saved = runs.recordPrepared(identity)) {
                is Outcome.Failure -> return saved
                is Outcome.Success -> Unit
            }
        }
        batch {
            commitSessions(starting + running)
            commitTasks(started)
        }
        clearWaiting(task)
        handed = true
        return Outcome.success(PreparedApiTask(plan, session, tree, reservation, runs, baseHead))
    } finally {
        if (!handed) reservation.close()
    }
}

internal fun Orchestrator.validateApiTask(prepared: PreparedApiTask, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>): Outcome<Unit> {
    val plan = prepared.plan
    val id = plan.task.id
    fun denied(message: String): Outcome<Unit> = Outcome.failure(DiagCode.STATE_CONFLICT, message, "task $id")
    if (storageBroken || externalPause() || inBatch || config.project != plan.project)
        return denied("контур API-задачи изменён или приостановлен")
    val t = tasks.tasks[id] ?: return denied("задача удалена")
    val session = sessions.sessions[prepared.session] ?: return denied("API-сессия отсутствует")
    if (t.state != TaskState.RUNNING || t.held || t.archived ||
        t.title != plan.task.title || t.objective != plan.task.objective ||
        t.policy != plan.task.policy || t.scope != plan.task.scope ||
        t.dependencies != plan.task.dependencies || t.capabilities != plan.task.capabilities ||
        t.dependencies.any { tasks.tasks[it]?.state != TaskState.DONE })
        return denied("задача или её условия изменены")
    if (session.task != id || session.target != plan.target || session.apiModel != plan.model ||
        session.state != SessionState.RUNNING || session.review != null ||
        openSessions(id).any { it.id != session.id })
        return denied("сессия больше не является исполнителем задачи")
    val tree = taskWorktree(id) ?: return denied("дерево задачи исчезло")
    val repository = config.repository ?: return denied("репозиторий исчез")
    if (tree != prepared.tree || tree.owner != session.id || tree.repository != repository.id ||
        repository.target != plan.target || tree.path == repository.root ||
        tree.branch == config.integrationBranch || plan.target in control.disabledTargets)
        return denied("рабочее дерево или target изменены")
    val profile = when (val p = config.contextProfile()) { is Outcome.Failure -> return p; is Outcome.Success -> p.value }
    if (profile != plan.context || t.scope.orEmpty().any { !profile.allowed(it) }) return denied("профиль контекста изменён")
    if (aiAdmission.failure() != null) return denied("режим ИИ не прочитан")
    val mode = aiAdmission.snapshot()
    if (mode.revision != plan.modeRevision || mode.policy?.allowed?.contains(plan.model) != true)
        return denied("режим ИИ изменён")
    val selected = profiles.singleOrNull { it.model.isNotBlank() && AiModelRef.api(it) == plan.model }
    if (selected?.capabilities != plan.capabilities || prepared.preparation.model != plan.model ||
        prepared.preparation.owner != "task:" + session.id.value)
        return denied("API-профиль или резерв изменён")
    val store = documents ?: return denied("нет хранилища намерений")
    val revision = config.chatArtifactRevision?.invoke(id, tree, profile)
    when (val run = ApiTaskRunStore(store).readTask(id)) {
        is Outcome.Failure -> return run
        is Outcome.Success -> {
            val it = run.value
            if (it == null) {
                if (revision != null) return denied("намерение API-задачи не записано")
            } else if (it.phase !in setOf(ApiTaskRunPhase.PREPARED, ApiTaskRunPhase.STARTED) ||
                it.identity.project != plan.project ||
                it.identity.task != id || it.identity.session != session.id || it.identity.tree != tree.id ||
                it.identity.target != plan.target || it.identity.model != plan.model || it.identity.baseHead != prepared.baseHead ||
                (revision != null && (it.identity.bindingHash != ApiTaskRunIdentity.binding(revision, t.scope.orEmpty()) ||
                    it.identity.difficulty != plan.assessment.difficulty)))
                return denied("намерение API-задачи не соответствует живому ходу")
        }
    }
    return Outcome.success(Unit)
}

internal fun Orchestrator.validateApiBaseline(prepared: PreparedApiTask): Outcome<Unit> {
    val tree = taskWorktree(prepared.plan.task.id)
    if (tree == null || tree != prepared.tree || tree.owner != prepared.session)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "дерево API-задачи изменилось")
    val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "Git недоступен")
    return when (val status = g.status(tree.path)) {
        is Outcome.Failure -> status
        is Outcome.Success -> if (status.value.clean && status.value.head == prepared.baseHead && status.value.branch == tree.branch)
            Outcome.success(Unit)
        else Outcome.failure(DiagCode.STATE_CONFLICT, "исходный HEAD или чистота дерева API-задачи изменены")
    }
}

private fun Orchestrator.apiRouteOverlapAllows(task: TaskRecord): Boolean {
    val touched = task.scope ?: return true
    val others = sessions.sessions.values.filter { !it.terminal && it.state !in WAIT_STATES && it.task != task.id }
        .mapNotNull { s -> tasks.tasks[s.task]?.scope?.let { s.id to it } }.toMap()
    val verdict = overlap.evaluate(touched, others).verdict
    return verdict == OverlapVerdict.ALLOW || verdict == OverlapVerdict.WARN
}

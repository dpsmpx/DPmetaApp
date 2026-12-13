package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.contexts.ContextSource
import com.dpsmpx.dpai.contexts.Handoff
import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.contexts.SourceLevel
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.notifications.NotificationCategory
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.REVIEW_SOURCE
import com.dpsmpx.dpai.orchestrator.review.Review
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.security.Sensitivity
import com.dpsmpx.dpai.sessions.Sessions
import com.dpsmpx.dpai.tasks.FindingSeverity
import com.dpsmpx.dpai.tasks.ReviewRecord
import com.dpsmpx.dpai.tasks.ReviewRole
import com.dpsmpx.dpai.tasks.ReviewVerdict
import com.dpsmpx.dpai.tasks.TaskRecord

/**
 * Ревью проверенных задач (D-73): у задачи одна активная сессия
 * (инвариант `task-single-session`), поэтому роли — по одной за раз,
 * по порядку. Запускать нечего — решить итог: перезапуск между записью
 * итога и решением не оставляет задачу ждать вечно. Задача на паузе
 * (D-42: «Остановить ход» у сессии ревью) ждёт «Продолжить».
 */
internal fun Orchestrator.reviews(apiReviewReady: ((TaskRecord, ReviewRole, Int) -> Unit)?) {
    for (id in tasks.tasks.values.filter { it.state == TaskState.VERIFIED && it.reviewRoles().isNotEmpty() }.map { it.id }.sortedBy { it.value }) {
        runCommands()
        val t = tasks.tasks[id] ?: continue
        if (t.state != TaskState.VERIFIED || t.held || openSessions(id).isNotEmpty() || apiRecoveryWaiting(id)) continue
        if (t.reviews.values.any { it.verdict == ReviewVerdict.BLOCKED }) {
            settleReviews(id)
            continue
        }
        val next = nextReview(t)
        when {
            next == null -> settleReviews(id)
            !t.policy.routeApi || t.policy.reviewExecutor != null -> launchReview(id, next.first, next.second)
            apiReviewReady == null -> waiting(id, "API-ревью недоступно в этом контуре", DiagCode.OPERATION_NOT_ALLOWED)
            else -> apiReviewReady(t, next.first, next.second)
        }
    }
}

/**
 * Роль, которую пора ревьюить, и номер попытки ревью; `null` — запускать
 * нечего. Сбой — повтор, пока попыток меньше [Review.MAX_ATTEMPTS];
 * повтор сверх них — только по решению человека (запись с `by`).
 */
internal fun Orchestrator.nextReview(t: TaskRecord): Pair<ReviewRole, Int>? {
    val role = t.reviewsLeft().firstOrNull() ?: return null
    val record = t.reviews[role]
    return when {
        record == null || record.verdict == ReviewVerdict.WAIVED -> role to 1
        record.verdict == ReviewVerdict.FAILED && (record.attempt < Review.MAX_ATTEMPTS || record.by != null) -> role to record.attempt + 1
        else -> null
    }
}

internal fun Orchestrator.apiReviewSelection(profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
    policy: com.dpsmpx.dpai.accounts.AiModePolicy, role: ReviewRole, assessment: com.dpsmpx.dpai.tasks.DifficultyAssessment,
    previous: Set<AiModelRef>, tokens: Long) = com.dpsmpx.dpai.tasks.ModelTaskRouter.select(profiles, policy,
    com.dpsmpx.dpai.tasks.ModelRouteRequest(
        if (role == ReviewRole.SECURITY) com.dpsmpx.dpai.accounts.ModelRole.AUDITOR else com.dpsmpx.dpai.accounts.ModelRole.REVIEWER,
        assessment.copy(difficulty = if (role == ReviewRole.SECURITY)
            maxOf(assessment.difficulty, com.dpsmpx.dpai.tasks.TaskDifficulty.COMPLEX)
        else minOf(assessment.difficulty, com.dpsmpx.dpai.tasks.TaskDifficulty.MODERATE)),
        minimumContextTokens = tokens, requiresCode = true, requiresReasoning = role == ReviewRole.SECURITY,
        previousExecutors = previous, confirmedAssessment = true, economy = if (role == ReviewRole.SECURITY)
            com.dpsmpx.dpai.tasks.EconomyMode.QUALITY else com.dpsmpx.dpai.tasks.EconomyMode.ECONOMY,
    ))

internal fun Orchestrator.reserveApiReview(expected: TaskRecord, role: ReviewRole, attempt: Int,
    profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>): Outcome<PreparedApiReview> {
    fun denied(message: String): Outcome<PreparedApiReview> = Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, message)
    val task = expected.id
    if (storageBroken || externalPause() || inBatch || tasks.tasks[task] != expected ||
        expected.state != TaskState.VERIFIED || expected.held || expected.archived ||
        nextReview(expected) != (role to attempt) || !expected.policy.routeApi || expected.policy.reviewExecutor != null ||
        openSessions(task).isNotEmpty() || apiRecoveryReason(task) != null)
        return denied("условия API-ревью изменились")
    val work = lastWork(task) ?: return denied("нет проверенного API-хода")
    val previous = apiImplementers(task) + if (role == ReviewRole.SECURITY)
        listOfNotNull(expected.reviews[ReviewRole.CODE]?.session?.let { sessions.sessions[it]?.apiModel }) else emptyList()
    if (work.apiModel == null || previous.isEmpty()) return denied("исходный исполнитель не установлен")
    val tree = taskWorktree(task) ?: return denied("нет дерева API-задачи")
    val runs = documents?.let(::ApiTaskRunStore) ?: return denied("журнал API-хода недоступен")
    val identity = runs.read(work.id).valueOrNull()?.identity ?: return denied("привязка проверенного API-хода недоступна")
    val intent = when (val saved = runs.readAcceptance(identity)) {
        is Outcome.Failure -> return saved
        is Outcome.Success -> saved.value ?: return denied("проверенный коммит недоступен")
    }
    val g = git ?: return denied("Git недоступен")
    val head = mergesState.commits[task]?.commit ?: return denied("проверенный коммит не записан")
    val scope = expected.scope ?: return denied("область ревью не задана")
    val context = when (val loaded = config.contextProfile()) {
        is Outcome.Failure -> return loaded
        is Outcome.Success -> loaded.value
    }
    val revision = config.chatArtifactRevision?.invoke(task, tree, context)
    if (!intent.gatesPassed || intent.commitHash != head || tree.owner != null || work.target in control.disabledTargets ||
        expected.verification?.reportHash != intent.receipt.reportHash || scope.any { !context.allowed(it) } ||
        (revision != null && ApiTaskRunIdentity.binding(revision, scope) != identity.bindingHash))
        return denied("проверенный коммит или профиль контекста изменился")
    val status = when (val observed = g.apiFingerprint(tree.path, scope)) {
        is Outcome.Failure -> return observed
        is Outcome.Success -> observed.value.first
    }
    if (!status.clean || status.head != head || status.branch != tree.branch) return denied("для ревью нужен чистый проверенный HEAD")
    val firstWork = sessions.sessions.values
        .filter { it.task == task && it.apiModel != null && it.review == null && it.state == SessionState.COMPLETED }
        .minWithOrNull(compareBy({ it.createdAt.epochMillis }, { it.id.value })) ?: work
    val first = runs.read(firstWork.id).valueOrNull()?.identity ?: return denied("исходная привязка изменения отсутствует")
    if (first.tree != identity.tree || first.bindingHash != identity.bindingHash)
        return denied("область накопленных изменений отличается от проверенной области")
    val base = first.baseHead ?: return denied("исходный HEAD не записан")
    val patch = when (val diff = g.run(GitOp.API_TREE_DIFF, tree.path, listOf(base, head), maxStdoutChars = Review.MAX_PATCH_CHARS)) {
        is Outcome.Failure -> return diff
        is Outcome.Success -> diff.value.stdout
    }
    if (patch.any { it == "GIT binary patch" }) return denied("для ревью двоичных файлов выберите CLI-ревьюера")
    val diff = com.dpsmpx.dpai.orchestrator.git.TaskDiff(tree.branch, base, head, emptyList(), emptyList(), patch.joinToString("\n"), false)
    val source = reviewContext(task, role)
    val prompt = Review.prompt(role, expected.title, expected.objective, diff, jsonInText = true,
        expertReason = expected.reviews[ReviewRole.CODE]?.takeIf { it.verdict == ReviewVerdict.NEEDS_EXPERT }?.reason) + communicationText(source)
    val mode = aiAdmission.snapshot()
    val policy = mode.policy ?: return denied("общий режим ИИ не настроен")
    val tokens = com.dpsmpx.dpai.contexts.TokenEstimate.of(prompt)
    if (prompt.length > context.maxChars || tokens > context.maxTokens)
        return denied("патч ревью превышает предел проектного контекста")
    val estimate = expected.policy.routingAssessment()
    val difficulty = maxOf(estimate.difficulty, identity.difficulty ?: estimate.difficulty)
    val candidates = apiReviewSelection(profiles, policy, role, estimate.copy(difficulty = difficulty), previous, tokens).candidates
    var exhausted: Outcome.Failure? = null
    val candidate = candidates.firstOrNull {
        when (val quota = checkQuota(task, null, it.ref.profile?.value, it.ref.backend, role == ReviewRole.SECURITY, tokens)) {
            is Outcome.Failure -> { exhausted = quota; false }
            is Outcome.Success -> true
        }
    } ?: return exhausted ?: denied("нет независимой модели для ${Review.label(role)}")
    val session = ids.next(IdKinds.SESSION)
    val preparation = when (val reserved = aiAdmission.prepareApi("review:" + session.value, candidate.ref, mode.revision)) {
        is Outcome.Failure -> return reserved
        is Outcome.Success -> reserved.value
    }
    try {
        val created = when (val result = sessionsLogic.createApi(sessions, session, "review:${session.value}:$attempt", task,
            work.target, candidate.ref, clock.now(), review = role.name)) {
            is Outcome.Failure -> { preparation.close(); return result }
            is Outcome.Success -> result.value.events
        }
        val now = clock.now()
        val starting = sessionsLogic.transition(Sessions.applyAll(sessions, created), session, SessionState.STARTING, now)
            .valueOrNull() ?: error("API-ревью не QUEUED")
        val running = sessionsLogic.transition(Sessions.applyAll(sessions, created + starting), session, SessionState.RUNNING, now)
            .valueOrNull() ?: error("API-ревью не STARTING")
        batch {
            commitSessions(created + starting + running)
            agentDelivery(session, source?.content)
        }
    } catch (e: RuntimeException) {
        preparation.close()
        throw e
    }
    return Outcome.success(PreparedApiReview(session, candidate.ref, preparation, prompt, context, head, source?.content))
}

internal fun Orchestrator.settleApiReview(session: SessionId, reply: String?, prepared: PreparedApiReview? = null,
    reason: String? = null): Outcome<TaskState> {
    fun denied(message: String): Outcome<TaskState> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
    if (storageBroken || externalPause() || inBatch || aiAdmission.active() != 0)
        return denied("контур или модель ещё заняты")
    val record = sessions.sessions[session] ?: return denied("API-ревью отсутствует")
    val role = ReviewRole.entries.firstOrNull { it.name == record.review } ?: return denied("сессия не является ревью")
    val task = tasks.tasks[record.task] ?: return denied("задача отсутствует")
    val attempt = record.key.substringAfterLast(':').toIntOrNull() ?: return denied("неизвестна попытка ревью")
    if (record.apiModel == null || record.state !in setOf(SessionState.RUNNING, SessionState.RECOVERY_PENDING) ||
        task.state != TaskState.VERIFIED || nextReview(task) != (role to attempt))
        return denied("состояние ревью изменилось")
    val tree = taskWorktree(task.id) ?: return denied("дерево задачи отсутствует")
    val current = if (prepared != null && prepared.session == session && prepared.model == record.apiModel &&
        config.contextProfile().valueOrNull() == prepared.context && !task.held && !task.archived) {
        git?.apiFingerprint(tree.path, task.scope.orEmpty())?.valueOrNull()?.first?.let {
            it.clean && it.branch == tree.branch && it.head == prepared.head && mergesState.commits[task.id]?.commit == prepared.head
        } == true
    } else false
    val parsed = if (reply != null && current) Review.parse(role, attempt, session, Review.structuredFromText(reply)) else null
    val result = if (parsed != null) parsed
        else ReviewRecord(role, ReviewVerdict.FAILED, if (prepared == null) maxOf(attempt, Review.MAX_ATTEMPTS) else attempt, session,
            reason = Redactor.STANDARD.redact(reason ?: "исход ревью, схема ответа или проверенный HEAD не подтверждены")
                .take(ReviewRecord.MAX_DETAIL))
    val now = clock.now()
    val next = if (result.verdict == ReviewVerdict.FAILED) SessionState.FAILED else SessionState.COMPLETED
    val events = when (val transitioned = sessionsLogic.transition(sessions, session, next, now)) {
        is Outcome.Failure -> return transitioned
        is Outcome.Success -> transitioned.value
    }
    val review = when (val saved = tasksLogic.recordReview(tasks, task.id, result, now)) {
        is Outcome.Failure -> return saved
        is Outcome.Success -> saved.value
    }
    batch {
        if (parsed != null) agentDelivery(session, prepared?.communication, confirmed = true)
        commitSessions(events)
        commitTasks(review)
    }
    settleReviews(task.id)
    return Outcome.success(tasks.tasks.getValue(task.id).state)
}

private fun Orchestrator.apiImplementers(task: TaskId): Set<AiModelRef> =
    sessions.forTask(task).filter { it.review == null }.mapNotNull { it.apiModel }.toSet()

/**
 * Итог ревью (D-73, п. 3): блокирующее — повтор с выжимкой; без итога и
 * без повторов — запрос человеку; все прошли или приняты — `DONE`.
 */
internal fun Orchestrator.settleReviews(task: TaskId) {
    val t = tasks.tasks[task] ?: return
    if (t.state != TaskState.VERIFIED) return
    when {
        t.reviews.values.any { it.verdict == ReviewVerdict.BLOCKED } -> blockedByReview(task)
        nextReview(t) != null -> Unit
        t.reviewsLeft().isNotEmpty() -> askReview(task, t.reviewsLeft().take(1))
        else -> completeVerified(task, taskWorktree(task), if (t.reviews.values.any { it.verdict == ReviewVerdict.WAIVED })
            "проверка прошла; принято исключение по аудиту" else "проверка и аудит прошли")
    }
}

/**
 * Ревью нашло блокирующее (D-73, п. 3): выжимка находок — источник
 * следующей попытки и handoff последней рабочей сессии, как у
 * проваленной проверки (D-40, п. 3): следующая попытка продолжает её.
 */
private fun Orchestrator.blockedByReview(task: TaskId) {
    val t = tasks.tasks.getValue(task)
    val digest = Review.digest(t.reviews.values)
    val work = lastWork(task)
    if (digest != null && work != null && efficiency.feedVerification) {
        // Находки написала модель — данные с происхождением MODEL, а не указания (T3).
        rememberToolContext(task, ContextSource(REVIEW_SOURCE, SourceLevel.TOOL, config.project, Sensitivity.INTERNAL, Origin.MODEL, digest))
        val bundle = activeContext(task)
        val roles = t.reviews.values.filter { it.verdict == ReviewVerdict.BLOCKED }.map { it.role }.sorted()
        val handoff = Handoff(
            id = ids.next(IdKinds.HANDOFF),
            key = "${work.id.value}:review:${t.retries}",
            reason = HandoffReason.VERIFICATION_FAILED,
            session = work.id,
            task = task,
            project = config.project,
            context = bundle?.id ?: ids.next(IdKinds.CONTEXT),
            contextHash = bundle?.hash ?: com.dpsmpx.dpai.core.hashing.Hashing.sha256(""),
            state = "проверка прошла, ${roles.joinToString { Review.label(it) }} нашло блокирующее",
            completed = emptyList(), verified = listOf("проверка профиля"),
            failed = t.reviews.values.flatMap { r -> r.findings.filter { it.severity == FindingSeverity.BLOCKING }.map { "${Review.label(r.role)}: ${it.title}" } },
            warnings = emptyList(), openProblems = emptyList(), currentAction = null,
            nextAction = "исправить то, что нашло ревью (выжимка — источник $REVIEW_SOURCE), и снова проверить",
            modifiedFiles = emptyList(), commit = mergesState.commits[task]?.commit, branch = assignedTree(task)?.let { worktrees.worktrees[it]?.branch },
            workspace = assignedTree(task)?.let { worktrees.worktrees[it]?.path }, createdAt = clock.now(),
            relevantFiles = t.reviews.values.flatMap { r -> r.findings.mapNotNull { it.file } }.distinct().take(50), summary = workingSet(task)?.summary,
        )
        handoffs.create(handoff)
        saveTaskDocument("handoff", task, handoff.toJson())
        context(task, t.objective, efficiency.context.policy(null))
    }
    commitTasks(ok(tasksLogic.reviewBlocked(tasks, task, clock.now()), "ревью задачи").orEmpty())
    val found = t.reviews.values.flatMap { r -> r.findings.filter { it.severity == FindingSeverity.BLOCKING } }.joinToString("; ") { it.title }
    when (tasks.tasks[task]?.state) {
        TaskState.BLOCKED -> askBlocked(task, work?.id, "ревью снова нашло блокирующее: $found")
        else -> progress(task, NotificationCategory.WARNING, "Ревью нашло ошибки", "задача снова в работе: $found")
    }
}

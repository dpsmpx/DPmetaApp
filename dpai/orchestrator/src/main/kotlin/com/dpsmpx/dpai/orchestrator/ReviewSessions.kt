package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.contexts.ContextSource
import com.dpsmpx.dpai.contexts.PromptRenderer
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.execution.claude.ClaudeCodeCli
import com.dpsmpx.dpai.execution.claude.ClaudeRequest
import com.dpsmpx.dpai.notifications.NotificationCategory
import com.dpsmpx.dpai.notifications.OptionRole
import com.dpsmpx.dpai.notifications.RequestKind
import com.dpsmpx.dpai.notifications.RequestOption
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.LATER
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.RETRY
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.WAIVE
import com.dpsmpx.dpai.orchestrator.requests.RequestPurpose
import com.dpsmpx.dpai.orchestrator.review.Review
import com.dpsmpx.dpai.sessions.PromptFacts
import com.dpsmpx.dpai.sessions.PromptMode
import com.dpsmpx.dpai.sessions.SessionEvent
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.tasks.ReviewRecord
import com.dpsmpx.dpai.tasks.ReviewRole
import com.dpsmpx.dpai.tasks.ReviewVerdict
import java.math.BigDecimal

/**
 * Сессия ревью роли (D-73, п. 2): на target последней рабочей сессии
 * (там дерево или маршрут к нему, D-50), слот — по правилам аренды
 * (D-30), только чтение, ответ по схеме. Нет target, слота или места —
 * задача ждёт с причиной; изменения не получены — ревью без итога.
 */
internal fun Orchestrator.launchReview(task: TaskId, role: ReviewRole, attempt: Int) =
    launchReview(task, role, attempt, CliEnvironmentAdmission())

internal fun Orchestrator.launchReview(task: TaskId, role: ReviewRole, attempt: Int, environment: CliEnvironmentAdmission) {
    if (modelAdmissionWaiting(task)) return
    val t = tasks.tasks.getValue(task)
    val work = lastWork(task) ?: return recordReviewFailure(task, role, attempt, null, "у задачи нет рабочей сессии — неизвестно, где её дерево")
    val order = if (work.apiModel != null && config.remote != null) {
        targets.filter { it.id !in control.disabledTargets && activeOn(it.id) < it.maxSessions }.map { it.id }
    } else listOf(work.target)
    val first = order.firstOrNull() ?: return waiting(task, "${Review.label(role)} ждёт настроенный CLI-target")
    if (first in control.disabledTargets) return waiting(task, "${Review.label(role)} ждёт: ${targetName(first)} не принимает новые задачи")
    if (activeOn(first) >= (targets.firstOrNull { it.id == first }?.maxSessions ?: 0)) return waiting(task, "${Review.label(role)} ждёт места на ${targetName(first)}")
    control.maxSessions?.let { max -> if (activeTotal() >= max) return waiting(task, "${Review.label(role)} ждёт: предел сессий контура $max") }
    val candidates = CliRouteCandidates.select(order, environment)
    val selected = candidates.accepted.firstOrNull() ?: return waiting(task,
        "${Review.label(role)} ждёт: ${candidates.firstFailure?.errors?.firstOrNull()?.message ?: "нет допустимого target"}",
        DiagCode.OPERATION_NOT_ALLOWED)
    val target = selected.target
    val reviewer = t.policy.reviewer
    val tree = taskWorktree(task) ?: return waiting(task, "для аудита нужно дерево задачи", DiagCode.STATE_CONFLICT)
    val workspace = when (val bound = selected.bindWorkspace(config.repository, config.remote != null, tree, null)) {
        is Outcome.Failure -> return waiting(task, bound.errors.first().message, bound.errors.first().code)
        is Outcome.Success -> bound.value
    }
    if (verifiedHead(task, tree) == null)
        return waiting(task, "для аудита нужен чистый проверенный HEAD", DiagCode.STATE_CONFLICT)
    if (config.remote != null && reviewer != Executor.CLAUDE) return waiting(task, "${Review.label(role)} с деревом на другом target ведёт только Claude Code")
    if (reviewer == Executor.CLAUDE && "--json-schema" in unsupportedOptions(target)) return recordReviewFailure(task, role, attempt, null, "Claude Code на target $target не знает --json-schema: ответ ревью по схеме невозможен")
    val session = ids.next(IdKinds.SESSION)
    val lease = accountsLogic.lease(accounts, session, task, clock.now(), target, urgent = t.priority.ordinal <= Priority.HIGH.ordinal, executor = reviewer)
    if (lease is Outcome.Failure) return waiting(task, "${Review.label(role)} ждёт слот ${reviewer.title}: ${lease.errors.first().message}")
    val slot = lease.valueOrNull()!!.slot
    val quota = checkQuota(task, null, lease.valueOrNull()!!.subscription.value, AiModelRef.native(reviewer, null).backend, role == ReviewRole.SECURITY)
    if (quota is Outcome.Failure) return waiting(task, quota.errors.first().message, DiagCode.RUN_BUDGET_EXHAUSTED)
    val proposed = if (reviewer == Executor.CLAUDE) {
        router.route(t, budgetMode(slot))
    } else {
        com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision(
            model = t.policy.model.takeIf { t.policy.executor == reviewer }, effort = null, fallbackModel = null, subagents = true, route = "executor:${reviewer.key}",
        )
    }
    val gate = aiAdmission
    val workModel = work.apiModel
    val expert = role == ReviewRole.SECURITY && t.expertAuditRequired
    val independent = if (workModel != null || expert) {
        val baseline = AiModelRef.native(reviewer, null).backend
        val prior = sessions.sessions.values.filter {
            it.task == task && (it.review == null || expert && it.id == t.reviews[ReviewRole.CODE]?.session)
        }
        val previous = prior.flatMap { s ->
            listOfNotNull(s.apiModel?.model, s.usage.lastPrompt?.model) + s.usage.models.keys
        }
        if (prior.any { s -> s.turn > 0 && s.apiModel == null && s.usage.lastPrompt?.model == null && s.usage.models.isEmpty() })
            return waiting(task, "${Review.label(role)} требует известные модели предыдущих ходов", DiagCode.OPERATION_NOT_ALLOWED)
        val allowed = gate.snapshot().policy?.allowed.orEmpty().firstOrNull {
            it.backend == baseline && it.model != null && previous.none { model -> it.model.equals(model, ignoreCase = true) }
        } ?: return waiting(task, "${Review.label(role)} требует другую точную модель", DiagCode.OPERATION_NOT_ALLOWED)
        proposed.copy(model = allowed.model, fallbackModel = null, subagents = false)
    } else proposed
    val route = TaskLaunchAdmission.resolve(gate, reviewer, independent)
    val evidence = workspace?.let { CliLaunchEvidence(selected, it, session, null) { taskWorktree(task) } }
    val prepared = when (val admitted = TaskLaunchAdmission.prepareSelected(gate, session, reviewer, route, selected, evidence)) {
        is Outcome.Failure -> return waiting(task, "${Review.label(role)} ждёт: ${admitted.errors.first().message}", DiagCode.OPERATION_NOT_ALLOWED)
        is Outcome.Success -> admitted.value
    }
    try {
        val boundWorkspace = workspace?.recheck(taskWorktree(task), null, tree.path)
        if (boundWorkspace is Outcome.Failure)
            return waiting(task, boundWorkspace.errors.first().message, boundWorkspace.errors.first().code)
        val diff = when (val d = taskDiff(task, Review.MAX_PATCH_CHARS)) {
            is Outcome.Failure -> return recordReviewFailure(task, role, attempt, null, "изменения задачи не получены: ${d.errors.first().message}")
            is Outcome.Success -> d.value
        }
        batch {
            commitAccounts(lease.valueOrNull()!!.events)
            ok(sessionsLogic.create(sessions, accounts, session, "task:${task.value}:review:${role.name}:${t.retries}:$attempt", task, slot, target, ProviderSessionId.newUuid(random), clock.now(), review = role.name), "сессия ревью $task не создана")
                ?.also { commitSessions(it.events) }
        } ?: return releaseLease(session)
        val workDir = treePath(task) ?: config.worktreeRoot
        val source = reviewContext(task, role)
        val prompt = Review.prompt(role, t.title, t.objective, diff, jsonInText = reviewer != Executor.CLAUDE,
            expertReason = t.reviews[ReviewRole.CODE]?.takeIf { it.verdict == ReviewVerdict.NEEDS_EXPERT }?.reason) + communicationText(source)
        val unknown = unsupportedOptions(target)
        val local = if (reviewer != Executor.CLAUDE) {
            // Только чтение (D-73): песочница read-only у Codex, режим plan у Gemini; вердикт — JSON в ответе (D-100).
            ClaudeRequest(prompt, model = route.model, workDir = workDir, timeout = t.policy.turnTimeout, executor = reviewer, readOnly = true)
        } else ClaudeRequest(
            prompt, model = route.model,
            effort = route.effort.takeIf { "--effort" !in unknown },
            fallbackModel = route.fallbackModel.takeIf { "--fallback-model" !in unknown },
            permissionMode = ClaudeCodeCli.TURN_PERMISSION_MODE,
            tools = Review.TOOLS, disallowedTools = listOf(ClaudeCodeCli.SUBAGENT_TOOL), jsonSchema = Review.SCHEMA,
            workDir = workDir, timeout = t.policy.turnTimeout, maxBudgetUsd = t.policy.maxBudgetUsdCents?.let { BigDecimal(it).movePointLeft(2) },
        )
        // Дерево на другом target (D-50): его MCP-сервер умеет и писать — у ревью эти инструменты запрещены.
        val request = config.remote?.let { r ->
            ok(r.apply(local, workDir ?: "."), "ревью с деревом на другом target")?.let { it.copy(disallowedTools = it.disallowedTools + Review.remoteWriteTools()) }
                ?: return failReviewLaunch(task, role, attempt, session, "маршрут к дереву на другом target не собран")
        } ?: local
        val facts = PromptFacts(
            PromptMode.FULL, prompt.length.toLong(), com.dpsmpx.dpai.contexts.TokenEstimate.of(prompt), 1,
            context = "review:${role.name}", taskClass = t.policy.taskClass.name, model = route.model, effort = route.effort, route = route.route,
            why = "${Review.label(role)}, попытка $attempt",
        )
        batch {
            commitSessions(listOf(SessionEvent.PromptPrepared(session, facts, clock.now())))
            agentDelivery(session, source?.content)
        }
        val finalWorkspace = workspace?.recheck(taskWorktree(task), null, request.workDir)
        if (finalWorkspace is Outcome.Failure)
            return failReviewLaunch(task, role, attempt, session, finalWorkspace.errors.first().message)
        when (val verified = prepared.recheck()) {
            is Outcome.Failure -> return failReviewLaunch(task, role, attempt, session, verified.errors.first().message)
            is Outcome.Success -> Unit
        }
        val step = ok(driver.launch(sessions, accounts, session, request), "ревью $session не запущено") ?: return failReviewLaunch(task, role, attempt, session, "сессия ревью не запущена")
        batch {
            commitSessions(step.events)
            applyFacts(step.facts)
        }
        clearWaiting(task)
        val after = sessions.sessions.getValue(session)
        if (after.state != SessionState.RUNNING && after.state != SessionState.STARTING) react(task, session, after.state)
        else progress(task, NotificationCategory.PROGRESS, "Ревью начато", "${Review.label(role)}, попытка $attempt")
    } finally {
        gate.abandonPreparation(session.value)
    }
}

/** Ревью не запустилось после создания сессии: сессия снята, итог — без ревью с причиной. */
private fun Orchestrator.failReviewLaunch(task: TaskId, role: ReviewRole, attempt: Int, session: SessionId, why: String) {
    if (sessions.sessions[session]?.terminal == false) {
        commitSessions(sessionsLogic.transition(sessions, session, SessionState.FAILED, clock.now(), DiagCode.REVIEW_FAILED).valueOrNull().orEmpty())
    }
    releaseLease(session)
    recordReviewFailure(task, role, attempt, session, why)
}

/** Ревью роли без итога (D-73, п. 3): записать с причиной — повтор или запрос решит [settleReviews]. */
private fun Orchestrator.recordReviewFailure(task: TaskId, role: ReviewRole, attempt: Int, session: SessionId?, why: String) {
    problems += Diagnostic.warning(DiagCode.REVIEW_FAILED, "${Review.label(role)}: $why", "task $task")
    val record = ReviewRecord(role, ReviewVerdict.FAILED, attempt, session, reason = why.take(ReviewRecord.MAX_DETAIL))
    commitTasks(ok(tasksLogic.recordReview(tasks, task, record, clock.now()), "итог ревью").orEmpty())
    settleReviews(task)
}

internal fun Orchestrator.reviewContext(task: TaskId, role: ReviewRole): ContextSource? =
    agentContext(task, if (role == ReviewRole.SECURITY) "AUDITOR" else "REVIEWER", 3_000)

internal fun Orchestrator.communicationText(source: ContextSource?): String {
    if (source == null) return ""
    return "\n${PromptRenderer.OPEN} source=task:communication level=HANDOFF origin=MODEL>>>\n" +
        PromptRenderer.neutralize(source.content) + "\n${PromptRenderer.CLOSE}\n"
}

/**
 * Сессия ревью дошла до конечного или ждущего состояния: итог по схеме
 * из ответа хода — или ревью без итога с причиной. Ждущая (предел,
 * вход) снимается: ревью не продолжается, а запускается заново.
 */
internal fun Orchestrator.reactReview(task: TaskId, session: SessionId, roleName: String, state: SessionState) {
    val role = ReviewRole.entries.firstOrNull { it.name == roleName } ?: return
    val attempt = sessions.sessions[session]?.key?.substringAfterLast(':')?.toIntOrNull() ?: 1
    when (state) {
        SessionState.COMPLETED -> {
            val parsed = Review.parse(role, attempt, session, takeReviewOutput(session))
            val tree = taskWorktree(task)
            val record = if (tree == null || verifiedHead(task, tree) == null)
                ReviewRecord(role, ReviewVerdict.FAILED, attempt, session, reason = "проверенный HEAD изменился во время аудита")
            else parsed
            if (record.verdict == ReviewVerdict.FAILED) problems += Diagnostic.warning(DiagCode.REVIEW_FAILED, "${Review.label(role)}: ${record.reason}", "task $task")
            commitTasks(ok(tasksLogic.recordReview(tasks, task, record, clock.now()), "итог ревью").orEmpty())
            settleReviews(task)
        }
        SessionState.FAILED, SessionState.BLOCKED, SessionState.PAUSED -> {
            val reason = sessions.sessions[session]?.lastReason
            if (sessions.sessions[session]?.terminal == false) closeSession(task, session)
            takeReviewOutput(session)
            recordReviewFailure(task, role, attempt, session, "сессия ревью ${Words.session(state.name)}" + (reason?.let { " ($it)" } ?: ""))
        }
        else -> Unit
    }
}

internal fun Orchestrator.askReview(task: TaskId, roles: List<ReviewRole>) {
    val required = tasks.tasks[task]?.expertAuditRequired == true && ReviewRole.SECURITY in roles
    val why = roles.joinToString("; ") { r -> "${Review.label(r)}: ${tasks.tasks[task]?.reviews?.get(r)?.reason ?: "без итога"}" }
    ask(
        RequestPurpose.TASK_REVIEW, RequestKind.USER_RESOLUTION, "task:${task.value}:review",
        "Ревью без итога: ${taskTitle(task)}", "Проверка прошла, исход ревью не подтверждён ($why).",
        listOfNotNull(
            RequestOption(RETRY, "Повторить ревью", OptionRole.ACCEPT),
            RequestOption(WAIVE, "Принять без ревью", OptionRole.DESTRUCTIVE).takeUnless { required },
            RequestOption(LATER, "Решу позже", OptionRole.NEUTRAL),
        ),
        task, null,
    )
}

/** Ответ на запрос ревью (D-73, п. 3): повтор — запись с решением человека; принять — исключение по ролям без итога. */
internal fun Orchestrator.resolveReview(task: TaskId, option: String, by: String): Outcome<String> {
    val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
    if (t.state != TaskState.VERIFIED) return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "задача уже не VERIFIED: ${t.state}", "task $task")
    val failed = t.reviewsLeft().filter { t.reviews[it]?.verdict == ReviewVerdict.FAILED }
    return when (option) {
        RETRY -> {
            val es = failed.flatMap { r ->
                val last = t.reviews.getValue(r)
                ok(tasksLogic.recordReview(tasks, task, last.copy(by = by.take(ReviewRecord.MAX_TITLE), reason = "повтор по решению человека"), clock.now()), "повтор ревью").orEmpty()
            }
            commitTasks(es)
            Outcome.success("ревью будет повторено")
        }
        WAIVE -> {
            if (t.expertAuditRequired && ReviewRole.SECURITY in failed)
                return Outcome.failure(DiagCode.REVIEW_REQUIRED, "обязательное независимое ревью безопасности ждёт результата")
            for (r in failed) {
                when (val w = tasksLogic.waiveReview(tasks, task, r, by, "принято без ревью ответом на запрос", clock.now())) {
                    is Outcome.Failure -> return w
                    is Outcome.Success -> commitTasks(w.value)
                }
            }
            settleReviews(task)
            Outcome.success("принято без ревью")
        }
        LATER -> Outcome.success("решение отложено")
        else -> Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "вариант «$option» не к этому запросу")
    }
}

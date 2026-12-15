package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AccountEvent
import com.dpsmpx.dpai.accounts.Accounts
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.contexts.ContextAssembler
import com.dpsmpx.dpai.contexts.ContextBundle
import com.dpsmpx.dpai.contexts.ContextPolicy
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.ContextSource
import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.contexts.PromptRenderer
import com.dpsmpx.dpai.contexts.SourceLevel
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.execution.claude.ClaudeCodeCli
import com.dpsmpx.dpai.execution.claude.ClaudeRequest
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.git.Worktrees
import com.dpsmpx.dpai.notifications.NotificationCategory
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.RETRY
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.TASK_BRANCH
import com.dpsmpx.dpai.orchestrator.efficiency.BudgetMode
import com.dpsmpx.dpai.orchestrator.efficiency.Continuation
import com.dpsmpx.dpai.orchestrator.efficiency.ContinuationPlan
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.security.Sensitivity
import com.dpsmpx.dpai.sessions.PromptFacts
import com.dpsmpx.dpai.sessions.PromptMode
import com.dpsmpx.dpai.sessions.SessionEvent
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.tasks.TaskRecord
import java.math.BigDecimal

internal fun Orchestrator.launch(task: TaskId, planned: ExecutionTargetId) =
    launch(task, planned, CliEnvironmentAdmission())

/** Источник локального снимка передаётся явно; строгий профиль ещё не подключён к настройкам. */
internal fun Orchestrator.launch(task: TaskId, planned: ExecutionTargetId, environment: CliEnvironmentAdmission) {
    if (modelAdmissionWaiting(task)) return
    val t = tasks.tasks.getValue(task)
    val worktreeBase = when (val base = taskPlanBase(t)) {
        is Outcome.Success -> base.value
        is Outcome.Failure -> {
            val reason = base.errors.first()
            waiting(task, reason.message, reason.code)
            return
        }
    }
    val session = ids.next(IdKinds.SESSION)
    val pollOrigin = if (t.lastReason == DiagCode.CHAT_POLL_WAITING) lastWork(task) ?: return else null
    val poll = if (pollOrigin != null) {
        val saved = latestPoll(task, pollOrigin.id)?.poll?.takeIf { it.answer != null } ?: return
        if (!pollSlotMatches(pollOrigin, saved.executor)) {
            waiting(task, "исходный слот опроса недоступен", DiagCode.CHAT_POLL_WAITING)
            return
        }
        val admitted = aiAdmission.check(AiModelRef.native(saved.executor, pollOrigin.usage.lastPrompt?.model))
        if (admitted is Outcome.Failure) {
            waiting(task, admitted.errors.first().message, DiagCode.CHAT_POLL_WAITING)
            return
        }
        saved
    } else null
    // План выбирает target по месту, не по пределам: его подписка могла упереться в предел пяти часов
    // или недели — тогда задача уходит на свободный слот другой подписки, если та принимает (D-56).
    var target = planned
    var lease: Outcome<Accounts.Lease> = Outcome.failure(DiagCode.ACCOUNT_NONE_AVAILABLE, "нет target", "task $task")
    var first: Outcome.Failure? = null
    // Перенос человеком (D-66): только выбранный слот; занят или недоступен — задача ждёт его.
    val pin = pollOrigin?.target ?: pinned(task)
    val order = if (pin != null) {
        listOf(pin).filter { p -> p !in control.disabledTargets && targets.any { it.id == p } && activeOn(p) < (targets.first { it.id == p }.maxSessions) }
    } else {
        launchOrder(task, planned)
    }
    if (pin != null && order.isEmpty()) {
        waiting(task, "ждёт слот ${slotLabel(pin)}, выбранный человеком")
        return
    }
    // Дерево на другом target (D-50) — маршрут MCP есть только у Claude Code.
    if (config.remote != null && (poll?.executor ?: t.policy.executor) != Executor.CLAUDE) {
        waiting(task, "ход с деревом на другом target ведёт только Claude Code, а исполнитель задачи — ${t.policy.executor.title}")
        return
    }
    // Исполнитель задачи, а у всех его слотов предел — следующий по кругу (D-100), но только по
    // настройке человека (D-165): без неё задача ждёт своего исполнителя, а человек решает, кому передать.
    val executors = when {
        poll != null -> listOf(poll.executor)
        config.remote != null -> listOf(Executor.CLAUDE)
        control.autoExecutorSwitch -> listOf(t.policy.executor) + com.dpsmpx.dpai.accounts.ExecutorHandover.after(Executor.entries, t.policy.executor)
        else -> listOf(t.policy.executor)
    }
    val candidates = CliRouteCandidates.select(order, environment)
    if (candidates.accepted.isEmpty() && candidates.firstFailure != null) {
        val reason = candidates.firstFailure.errors.first()
        return waiting(task, reason.message, if (poll != null) DiagCode.CHAT_POLL_WAITING else reason.code)
    }
    executors@ for (x in executors) {
        for (candidate in candidates.accepted) {
            lease = accountsLogic.lease(
                accounts, session, task, clock.now(), candidate.target, urgent = t.priority.ordinal <= Priority.HIGH.ordinal, exclude = t.excludedSlot.takeIf { poll == null },
                executor = x, requiredSlot = pollOrigin?.slot,
            )
            if (lease is Outcome.Success) {
                target = candidate.target
                break@executors
            }
            if (first == null || candidate.target == planned) first = lease as Outcome.Failure
        }
        // К следующему исполнителю — только когда у этого предел, а не занятость или вход.
        if (!accountsLogic.exhausted(accounts, x, clock.now())) break
    }
    if (lease is Outcome.Failure) {
        if (pollOrigin != null) {
            waiting(task, "ждёт исходный слот опроса ${slotLabel(pollOrigin.target)}", DiagCode.CHAT_POLL_WAITING)
            return
        }
        // Свободного слота нет: задача ждёт следующего такта и сообщает причину.
        val moved = t.excludedSlot?.let { "задача перенесена со слота $it — другого слота нет: " }.orEmpty()
        val offer = handoverOffer(task)?.let { "; $it" }.orEmpty()
        waiting(task, moved + (first ?: lease).errors.first().message + offer)
        return
    }
    val slot = lease.valueOrNull()!!.slot
    // Кому передана задача (D-56): подписка и каталог слота — в уведомлении и журнале приложения.
    val leased = lease.valueOrNull()!!
    val slotExec = accounts.slots[slot]?.executor ?: Executor.CLAUDE
    val slotName = (if (slotExec == Executor.CLAUDE) "" else "${slotExec.title} · ") + accounts.subscriptions[leased.subscription]?.label.orEmpty() +
        (accounts.slots[slot]?.configDir?.substringAfterLast('/')?.let { " · $it" } ?: "")
    val switched = leased.events.filterIsInstance<AccountEvent.SubscriptionSwitched>().firstOrNull()
    val budgetMode = budgetMode(slot)
    if (budgetMode == BudgetMode.FRUGAL && efficiency.budget.deferBelow?.let { t.priority.ordinal > it.ordinal } == true) {
        // Подписка у предела (D-30): несрочное ждёт сброса окна (D-40, п. 5). Аренда не записана — снимать нечего.
        taskNotify(task, "deferred", NotificationCategory.INFO, "Задача ждёт", "подписка у предела: приоритет «${Words.priority(t.priority.name)}» ждёт сброса окна")
        return
    }
    // Лестница моделей и класс задачи (D-40) — у Claude; у Codex и Gemini — модель и усилие политики,
    // если задача и шла к этому исполнителю (после перехода у предела они не переносятся, D-100).
    val proposed = if (pollOrigin != null) {
        val prior = pollOrigin.usage.lastPrompt
        com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision(
            model = prior?.model, effort = prior?.effort, fallbackModel = null, subagents = router.route(t, budgetMode).subagents,
            route = "poll:${slotExec.key}",
        )
    } else if (slotExec == Executor.CLAUDE) {
        router.route(t, budgetMode, config.economy.mode)
    } else {
        val own = t.policy.executor == slotExec
        com.dpsmpx.dpai.orchestrator.efficiency.RouteDecision(
            model = t.policy.model.takeIf { own }, effort = t.policy.effort.takeIf { own && slotExec == Executor.CODEX },
            fallbackModel = null, subagents = true, route = "executor:${slotExec.key}",
        )
    }
    // Резерв до записи аренды, сессии и подготовки дерева. В раннере он
    // атомарно становится долговечным намерением до внешнего запуска.
    val gate = aiAdmission
    val route = TaskLaunchAdmission.resolve(gate, slotExec, proposed)
    val selected = candidates.accepted.first { it.target == target }
    val workspace = when (val bound = selected.bindWorkspace(config.repository, config.remote != null, taskWorktree(task), null)) {
        is Outcome.Failure -> return waiting(task, bound.errors.first().message,
            if (poll != null) DiagCode.CHAT_POLL_WAITING else bound.errors.first().code)
        is Outcome.Success -> bound.value
    }
    val evidence = workspace?.let { CliLaunchEvidence(selected, it, session, session) { taskWorktree(task) } }
    val prepared = when (val admitted = TaskLaunchAdmission.prepareSelected(gate, session, slotExec, route, selected, evidence)) {
        is Outcome.Failure -> {
            waiting(task, admitted.errors.first().message, if (poll != null) DiagCode.CHAT_POLL_WAITING else DiagCode.OPERATION_NOT_ALLOWED)
            return
        }
        is Outcome.Success -> admitted.value
    }
    try {
        if (pin != null && poll == null) setPin(task, null)
        clearWaiting(task)
        // Продолжение — прерванная сессия той же задачи или сессия, чья работа не прошла проверку (D-40).
        // Последняя сессия задачи: продолжение создаётся в ту же миллисекунду, что и handoff, — при равном
        // времени решает id (монотонен), а не порядок обхода (разница при `--resume` теряла бы версию).
        // Сессии ревью (D-73) не продолжаются работой: у них свой prompt и только чтение.
        val previous = pollOrigin ?: lastWork(task)
        val handoff = handoffs.latest(task)
        val continues = previous?.takeIf {
            poll != null || (it.state == SessionState.CANCELLED && it.lastReason == DiagCode.SESSION_HANDED_OFF) ||
                // Запрос человека в эту сессию (D-42): новый ход той же сессии провайдера или свежая с handoff.
                (handoff?.session == it.id && (handoff.reason == HandoffReason.MANUAL || handoff.reason == HandoffReason.TURN_FINISHED)) ||
                (efficiency.feedVerification && it.state == SessionState.COMPLETED && handoff?.session == it.id && handoff.reason == HandoffReason.VERIFICATION_FAILED)
        }
        val plan = if (poll != null) ContinuationPlan(PromptMode.FULL, true, "ответ на опрос исходной сессии")
        else Continuation.plan(
            continues, handoff?.takeIf { it.session == continues?.id }, sessions, slot, target, efficiency.resume, efficiency.context.defaultWindow,
        )
        val provider = continues?.provider?.takeIf { plan.reuseProvider } ?: ProviderSessionId.newUuid(random)
        val quota = checkQuota(task, provider.value, leased.subscription.value, AiModelRef.native(slotExec, null).backend)
        if (quota is Outcome.Failure) {
            waiting(task, quota.errors.first().message, DiagCode.RUN_BUDGET_EXHAUSTED)
            return
        }
        val attempt = sessions.countForTask(task) + 1
        // Пачка 1 — до вызова target: аренда и сессия с id провайдера (сверка после сбоя узнаёт поток).
        batch {
            commitAccounts(lease.valueOrNull()!!.events)
            ok(sessionsLogic.create(sessions, accounts, session, "task:${task.value}:attempt:$attempt", task, slot, target, provider, clock.now(), continues?.id), "сессия задачи $task не создана")
                ?.also { commitSessions(it.events) }
        } ?: return releaseLease(session)
        val workDir = prepareWorktree(task, session, worktreeBase) ?: return failLaunch(task, session, DiagCode.WORKTREE_MISSING)
        val boundWorkspace = workspace?.recheck(taskWorktree(task), session, workDir)
        if (boundWorkspace is Outcome.Failure) {
            failLaunch(task, session, boundWorkspace.errors.first().code, countAttempt = false)
            return waiting(task, boundWorkspace.errors.first().message, boundWorkspace.errors.first().code)
        }
        val window = sessions.forTask(task).asSequence().filter { it.review == null }.mapNotNull { it.usage.contextWindow }.maxOrNull()
        // Версия, которую видела продолжаемая сессия (а не последняя собранная); неизвестна — полный prompt.
        val seen = if (plan.mode == PromptMode.DELTA) continues?.let { sentContext(task, it) } else null
        val promptMode = if (plan.mode == PromptMode.DELTA && seen == null) PromptMode.FULL else plan.mode
        val why = if (promptMode != plan.mode) "версия, которую видела сессия, неизвестна — полный prompt" else plan.why
        val profile = when (val r = config.contextProfile()) {
            is Outcome.Success -> r.value
            is Outcome.Failure -> return contextFailed(task, session, r)
        }
        // Сессия провайдера продолжается — рабочий набор и итог хода она помнит сама (D-41).
        val pollReply = poll?.answer?.let { poll.question.replyText(it) }
        val bundle = when (val c = context(task, t.objective, efficiency.context.policy(window, budgetMode),
            workingSet = !plan.reuseProvider, launchProfile = profile, pollReply = pollReply)) {
            is Outcome.Success -> c.value
            is Outcome.Failure -> return contextFailed(task, session, c)
        }
        val composed = PromptRenderer.compose(bundle, seen?.sources?.associate { it.key to it.hash }.orEmpty(),
            artifactLinks = bindChatArtifacts(task, session, profile), chatPolls = documents != null)
        markContextSent(task, bundle)
        val budget = t.policy.maxBudgetUsdCents?.let { BigDecimal(it).movePointLeft(2) }
        val unknown = unsupportedOptions(target)
        val local = if (slotExec != Executor.CLAUDE) {
            ClaudeRequest(composed.text, model = route.model, effort = route.effort, workDir = workDir, timeout = t.policy.turnTimeout, executor = slotExec)
        } else {
            ClaudeRequest(
                composed.text, model = route.model,
                effort = route.effort.takeIf { "--effort" !in unknown },
                fallbackModel = route.fallbackModel.takeIf { "--fallback-model" !in unknown },
                shareSystemPromptCache = efficiency.shareSystemPromptCache && "--exclude-dynamic-system-prompt-sections" !in unknown,
                permissionMode = ClaudeCodeCli.TURN_PERMISSION_MODE,
                disallowedTools = if (route.subagents) emptyList() else listOf(ClaudeCodeCli.SUBAGENT_TOOL),
                workDir = workDir, timeout = t.policy.turnTimeout, maxBudgetUsd = budget,
            )
        }
        // Дерево на target проекта, ход — на target слота: файлы и команды — через MCP-сервер дерева (D-50).
        val request = config.remote?.let { r -> ok(r.apply(local, workDir), "ход с деревом на другом target") ?: return failLaunch(task, session, DiagCode.SESSION_FAILED) } ?: local
        val facts = PromptFacts(
            promptMode, composed.text.length.toLong(), composed.estimatedTokens, composed.sources, composed.omitted, composed.omittedTokens,
            composed.reusedTokens, tag(bundle), t.policy.taskClass.name, route.model, route.effort, route.route, why,
        )
        batch {
            commitSessions(listOf(SessionEvent.PromptPrepared(session, facts, clock.now())))
            if ("source=task:communication " in composed.text)
                agentDelivery(session, bundle.sources.firstOrNull { it.key == "task:communication" }?.content)
        }
        if (route.downgraded) {
            taskNotify(task, "budget", NotificationCategory.WARNING, "Задача удешевлена", "подписка у предела: ${Words.taskClass(t.policy.taskClass.name)} — ${route.model ?: "модель аккаунта"}, усилие ${route.effort ?: "по умолчанию"}")
        }
        val finalWorkspace = workspace?.recheck(taskWorktree(task), session, request.workDir)
        if (finalWorkspace is Outcome.Failure) {
            failLaunch(task, session, finalWorkspace.errors.first().code, countAttempt = false)
            return waiting(task, finalWorkspace.errors.first().message, finalWorkspace.errors.first().code)
        }
        when (val verified = prepared.recheck()) {
            is Outcome.Failure -> {
                failLaunch(task, session, verified.errors.first().code, countAttempt = false)
                return waiting(task, verified.errors.first().message, verified.errors.first().code)
            }
            is Outcome.Success -> Unit
        }
        val step = ok(driver.launch(sessions, accounts, session, request), "сессия $session не запущена") ?: return failLaunch(task, session, DiagCode.SESSION_FAILED)
        // Пачка 2 — после вызова: состояние сессии, факты аккаунтов, задача в работе.
        batch {
            commitSessions(step.events)
            applyFacts(step.facts)
            commitTasks(tasksLogic.start(tasks, task, clock.now()).valueOrNull().orEmpty())
        }
        // Сессия могла умереть уже при старте (target недоступен): задача не должна остаться
        // RUNNING без живой сессии — реакция как при опросе (прогон выносливости 7 октября 2026).
        val after = sessions.sessions.getValue(session)
        val started = after.state == SessionState.RUNNING || after.state == SessionState.STARTING
        if (!started) react(task, session, after.state)
        else progress(task, NotificationCategory.PROGRESS, "Задача начата", "попытка $attempt · $slotName")
        val launch = TaskChat.entry(clock.now(), ChatRole.EVENT,
            "попытка $attempt · $slotName" + (switched?.let { " · передана с подписки у предела" } ?: ""), session)
        val received = if (started && poll == null && handoff != null && handoff.session == previous?.id &&
            bundle.nextAction == handoff.nextAction) {
            chat(task).lastOrNull { it.session == handoff.session && it.request?.handoff == handoff.id }
                ?.request?.copy(part = 0)
        } else null
        say(task, listOf(launch.copy(request = received)))
        switched?.let { sw ->
            val from = accounts.subscriptions[sw.from]?.label ?: "прежняя подписка"
            val other = if (slotExec != t.policy.executor) " (исполнитель ${slotExec.title} вместо ${t.policy.executor.title}, D-100)" else ""
            notify("task:${task.value}:switch", NotificationCategory.WARNING, "Задача передана другой подписке: ${taskTitle(task)}", "«$from» у предела — продолжает «$slotName» с handoff$other")
        }
    } finally {
        // Ошибка подготовки не удерживает допуск; внешний запуск уже
        // передал резерв раннеру и здесь его освободить невозможно.
        gate.abandonPreparation(session.value)
    }
}

/** Метка версии контекста в `SESSION_PROMPT_PREPARED`: по ней узнаётся, что видела сессия. */
private fun Orchestrator.tag(b: ContextBundle) = "${b.id.value}@v${b.version}"

/**
 * Версия контекста, которую получила сессия [prev]: последняя посланная
 * задачей или записанная в документе — если её метка совпала с меткой
 * prompt сессии. Иначе `null`: что видела сессия, неизвестно.
 */
private fun Orchestrator.sentContext(task: TaskId, prev: com.dpsmpx.dpai.sessions.SessionRecord): ContextBundle? {
    val want = prev.usage.lastPrompt?.context ?: return null
    return sentContextFor(task)?.takeIf { tag(it) == want } ?: (activeContext(task) ?: storedContext(task, report = false))?.takeIf { tag(it) == want }
}

/** Режим бюджета (D-40, п. 5): подписка слота у предела — `FRUGAL`. */
internal fun Orchestrator.budgetMode(slot: com.dpsmpx.dpai.core.ids.AccountId): BudgetMode {
    if (!efficiency.budget.enabled) return BudgetMode.NORMAL
    val sub = accounts.slots[slot]?.subscriptionId?.let { accounts.subscriptions[it] } ?: return BudgetMode.NORMAL
    return if (sub.nearAt(clock.now())) BudgetMode.FRUGAL else BudgetMode.NORMAL
}

/**
 * Контекст не собрался. Критичное не влезает в бюджет — задача
 * `BLOCKED` с уведомлением: повтор того же отказ не изменит (D-40);
 * иначе — как прежде, запуск не идёт.
 */
private fun Orchestrator.contextFailed(task: TaskId, session: SessionId, failure: Outcome.Failure) {
    problems += Diagnostic.of(DiagCode.INTERNAL_ERROR, "контекст задачи $task не собран", causes = failure.errors)
    val reason = failure.errors.firstOrNull { it.code in setOf(DiagCode.CONTEXT_BUDGET_EXCEEDED, DiagCode.OPERATION_NOT_ALLOWED,
        DiagCode.STATE_CONFLICT, DiagCode.STORAGE_CORRUPTED) }?.code ?: return failLaunch(task, session, DiagCode.VALUE_INVALID)
    failLaunch(task, session, reason, countAttempt = false)
    commitTasks(tasksLogic.move(tasks, task, TaskState.BLOCKED, clock.now(), reason).valueOrNull().orEmpty())
    askBlocked(task, null, failure.errors.joinToString("; ") { it.message })
}

/**
 * Запуск не удался до хода. [countAttempt] — это неудачная попытка
 * задачи (A-47): повтор — с паузой по классу причины, та же причина
 * снова — петля и запрос человеку; иначе такт повторял бы запуск без
 * паузы, а сбои копились бы без предела.
 */
internal fun Orchestrator.failLaunch(task: TaskId, session: SessionId, code: DiagCode, countAttempt: Boolean = true) {
    commitSessions(sessionsLogic.transition(sessions, session, SessionState.CANCELLED, clock.now(), code).valueOrNull().orEmpty())
    releaseLease(session)
    // Дерево могло быть уже захвачено этой сессией: завершённая сессия его не держит (инвариант worktree-owner).
    releaseTree(task, session)
    problems += Diagnostic.error(code, "запуск задачи $task не удался", "task $task")
    if (!countAttempt || tasks.tasks[task]?.state != TaskState.READY) return
    commitTasks(tasksLogic.start(tasks, task, clock.now()).valueOrNull().orEmpty())
    commitTasks(ok(tasksLogic.attemptFailed(tasks, task, code, code.retry, "${task.value}:launch:${code.name}", clock.now()), "повтор задачи").orEmpty())
    when (tasks.tasks[task]?.state) {
        TaskState.BLOCKED -> askBlocked(task, null, "запуск не удался: ${Words.reason((tasks.tasks[task]?.lastReason ?: code).name)}")
        TaskState.FAILED -> progress(task, NotificationCategory.FAILURE, "Задача не выполнена", "попытки кончились: ${Words.reason(code.name)}")
        else -> Unit
    }
}

/**
 * Вход слота восстановлен (A-45): задача, остановленная из‑за входа,
 * продолжается сама — как ответ «Повторить»: сессия передаёт handoff,
 * аренда, место target и дерево свободны, запрос снимается.
 */
internal fun Orchestrator.resumeAfterLogin() {
    for (s in sessions.sessions.values.filter { it.state == SessionState.BLOCKED && it.lastReason == DiagCode.CLAUDE_AUTH_REQUIRED }.sortedBy { it.id.value }) {
        if (accounts.slots[s.slot]?.state.let { it == null || it == com.dpsmpx.dpai.core.state.AccountState.AUTH_REQUIRED }) continue
        if (tasks.tasks[s.task]?.state != TaskState.BLOCKED) continue
        resolveBlocked(s.task, RETRY, null)
        progress(s.task, NotificationCategory.PROGRESS, "Задача продолжается", "вход в Claude восстановлен")
    }
}

internal fun Orchestrator.releaseLease(session: SessionId) = commitAccounts(accountsLogic.release(accounts, session, clock.now()).valueOrNull().orEmpty())

/** Проверяет фактическую историю Git, в том числе если ветку интеграции обновили вне студии. */
internal fun Orchestrator.taskPlanBase(task: TaskRecord): Outcome<String?> {
    if (!task.policy.integrateDependencies) return Outcome.success(null)
    fun denied(message: String) = Outcome.failure(DiagCode.STATE_CONFLICT, message, "task ${task.id}")
    val root = config.repository?.root ?: return denied("для шага плана нужен репозиторий")
    val branch = config.integrationBranch ?: return denied("для шага плана нужна ветка интеграции")
    val g = git ?: return denied("Git проекта сейчас недоступен")
    val head = g.run(GitOp.REV_PARSE, root, listOf("refs/heads/$branch")).valueOrNull()
        ?.stdout?.singleOrNull()?.trim()?.takeIf(TaskCommit.HASH::matches)
        ?: return denied("ветка интеграции $branch недоступна")
    val existing = taskWorktree(task.id)
    val treeHead = existing?.let { tree ->
        g.run(GitOp.HEAD, tree.path).valueOrNull()?.stdout?.singleOrNull()?.trim()?.takeIf(TaskCommit.HASH::matches)
            ?: return denied("не удалось сверить рабочее дерево шага")
    }
    fun contains(tip: String, commit: String): Boolean = tip == commit ||
        g.run(GitOp.MERGE_BASE, root, listOf(tip, commit)).valueOrNull()?.stdout?.singleOrNull()?.trim() == commit
    for (dependency in task.dependencies.sortedBy { it.value }) {
        val commit = mergesState.commits[dependency]?.commit
        if (commit == null) {
            if (taskWorktree(dependency) != null) return denied("у задачи «${taskTitle(dependency)}» нет записанного коммита")
            continue
        }
        if (!contains(head, commit)) return denied("шаг ждёт результата задачи «${taskTitle(dependency)}» в ветке $branch")
        if (treeHead != null && !contains(treeHead, commit)) {
            return denied("рабочее дерево шага не содержит проверенный коммит задачи «${taskTitle(dependency)}»")
        }
    }
    return Outcome.success(head)
}

/** Дерево задачи: своё, одно на задачу, захвачено сессией (ТЗ, §29, §118). Без репозитория — каталог проекта. */
internal fun Orchestrator.prepareWorktree(task: TaskId, session: SessionId, startRef: String? = null): String? {
    val repo = config.repository ?: return config.worktreeRoot ?: "."
    val g = git ?: return null
    val tree = assignedTree(task) ?: run {
        val id = ids.next(IdKinds.WORKTREE)
        val path = "${config.worktreeRoot}/${task.value}"
        val branch = "$TASK_BRANCH${task.value}"
        val ev = ok(Worktrees.create(worktrees, id, repo.id, path, branch, clock.now()), "дерево задачи не зарегистрировано") ?: return null
        if (ok(g.run(GitOp.WORKTREE_ADD, repo.root, listOf(path, branch) + listOfNotNull(startRef)), "git worktree add")
                .also { recordGitStatus(it != null) } == null) return null
        commitWorktrees(ev)
        bindTree(task, id)
        id
    }
    commitWorktrees(ok(Worktrees.claim(worktrees, tree, session, clock.now()), "дерево занято") ?: return null)
    return worktrees.worktrees.getValue(tree).path
}

/** Контекст хода (`docs/CONTEXT_MODEL.md`, §2; `docs/EFFICIENCY.md`, §3): источники проекта, handoff, итог проверки. */
internal fun Orchestrator.context(task: TaskId, objective: String, policy: ContextPolicy, workingSet: Boolean = true,
                    launchProfile: ContextProfile? = null, pollReply: String? = null): Outcome<ContextBundle> {
    val profile = launchProfile ?: when (val r = config.contextProfile()) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
    if (profile.restricted) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нативный исполнитель не обеспечивает область ограниченного профиля; используйте API-чат")
    val record = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "задача контекста удалена")
    val path = treePath(task)
    val head = path?.let { git?.status(it)?.valueOrNull()?.head }
    val material = when (val r = config.contextSources(record, path)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
    if (path?.let { git?.status(it)?.valueOrNull()?.head } != head)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "HEAD изменился во время подготовки контекста")
    val stamp = ContextSource("context:binding", SourceLevel.PROJECT, config.project, Sensitivity.INTERNAL, Origin.REPOSITORY,
        "Профиль: ${profile.mode}, ревизия ${profile.revision}. HEAD: ${head ?: "UNKNOWN"}; root: ${path ?: "UNKNOWN"}. Снимок файлов не атомарен.")
    val previous = activeContext(task) ?: storedContext(task)
    val handoff = handoffs.latest(task).takeIf { pollReply == null }
    val binding = handoff?.fileBinding
    if (binding != null) {
        val checked = checkFileBinding(task, profile, binding)
        if (checked is Outcome.Failure) return Outcome.failure(Diagnostic.error(DiagCode.STATE_CONFLICT,
            "живые ссылки недоступны; выберите файлы заново").withCauses(checked.errors))
    }
    val handoffSource = handoff?.asSource(workingSet)?.let { source ->
        if (binding == null) source else source.copy(content = source.content + "\n" +
            "Явно приложенные живые ссылки (не снимки): прочитай нужные части только в текущем рабочем дереве.\n" +
            binding.paths.joinToString("\n") { com.dpsmpx.dpai.core.serialization.CanonicalJson.write(JsonString(it)) })
    }
    // Свежая сессия после прошлых (другой слот, перенос, контрольная точка — D-66): переписка и фоновые процессы.
    val fresh = workingSet && sessions.countForTask(task) > 1
    val carried = if (fresh) listOfNotNull(transcriptSource(task), backgroundSource(task)) else emptyList()
    val sources = config.sources(task) + material + stamp + listOfNotNull(environment(), handoffSource, toolContext(task),
        codeMapSource(task), agentContext(task, record.policy.apiRole.name, 6_000)) + carried
    val out = ContextAssembler.assemble(
        previous?.id ?: ids.next(IdKinds.CONTEXT), task, config.project, objective, pollReply ?: handoff?.nextAction, sources, clock.now(), previous, profile.policy(policy),
    )
    val bundle = out.valueOrNull() ?: return out
    rememberContext(task, bundle)
    return out
}

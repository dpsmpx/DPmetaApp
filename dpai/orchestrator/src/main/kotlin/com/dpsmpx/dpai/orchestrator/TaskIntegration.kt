package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.AgentEvidenceKind
import com.dpsmpx.dpai.contexts.AgentMessageStatus
import com.dpsmpx.dpai.contexts.AgentMessageType
import com.dpsmpx.dpai.contexts.ContextSource
import com.dpsmpx.dpai.contexts.Handoff
import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.contexts.SourceLevel
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.git.Worktrees
import com.dpsmpx.dpai.notifications.OptionRole
import com.dpsmpx.dpai.notifications.RequestKind
import com.dpsmpx.dpai.notifications.RequestOption
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.CODE_MAP_SOURCE
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.DECLINE
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.ENVIRONMENT_SOURCE
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.MAX_HANDOFF_FILES
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.MAX_MAP_PATHS
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.MERGE
import com.dpsmpx.dpai.orchestrator.Orchestrator.Companion.committable
import com.dpsmpx.dpai.orchestrator.git.GitService
import com.dpsmpx.dpai.orchestrator.requests.RequestPurpose
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.security.Proposal
import com.dpsmpx.dpai.security.Sensitivity

/**
 * Что среда делает после хода сама (D-40, п. 1; `docs/EFFICIENCY.md`,
 * §1): модель принимает решения, а механическую работу — проверку,
 * список изменений, коммит, handoff — делает оркестратор. Источник
 * одинаков для всех задач проекта — устойчивое начало prompt.
 */
internal fun Orchestrator.environment(): ContextSource? {
    if (!efficiency.environmentFacts) return null
    val steps = config.profile?.levels?.get(config.level).orEmpty()
    val text = buildString {
        appendLine("После хода оркестратор сам:")
        if (steps.isNotEmpty()) {
            appendLine("- запустит проверку (${config.level}): ${steps.joinToString("; ") { "${it.name} — `${it.command.joinToString(" ")}`" }};")
            appendLine("  не прошла — следующий ход получит выжимку того, что упало;")
        }
        if (config.repository != null) appendLine("- узнает изменённые файлы из `git status` и закоммитит их после проверки;")
        appendLine("- сохранит handoff, если ход прервётся.")
        appendLine("Долгий фоновый процесс (сервер, сборка, наблюдение) запускай отвязанным — `nohup setsid <команда> > <лог в дереве> 2>&1 &` — и назови в итоге хода его PID и лог: он переживёт конец хода и смену аккаунта.")
        appendLine("Поэтому полный прогон проверки ради подтверждения и коммит не нужны: запускай то, что нужно для решения.")
        append("Итог хода — коротко: что сделано, что нет и почему.")
    }
    return ContextSource(ENVIRONMENT_SOURCE, SourceLevel.PROJECT, config.project, Sensitivity.INTERNAL, Origin.ORCHESTRATOR, text)
}

/**
 * Карта кода (D-171): объявления и импорты области задачи из `git grep` её дерева
 * (области нет — всё дерево), источник уровня кода — под давлением бюджета уходит
 * первым и называется. Нет дерева, Git или совпадений — без карты; отказ Git —
 * в проблемы, ход идёт без карты.
 */
internal fun Orchestrator.codeMapSource(task: TaskId): ContextSource? {
    val policy = efficiency.codeMap
    val g = git ?: return null
    if (!policy.enabled) return null
    val path = treePath(task) ?: return null
    val scope = tasks.tasks[task]?.scope.orEmpty().sorted().take(MAX_MAP_PATHS)
    val done = when (val r = g.grep(path, com.dpsmpx.dpai.contexts.CodeMap.WORDS, scope, policy.maxGrepChars, policy.timeout)) {
        is Outcome.Success -> r.value
        is Outcome.Failure -> { problems += r.errors; return null }
    }
    val text = com.dpsmpx.dpai.contexts.CodeMap.render(done.stdout, done.truncated, policy.limits) ?: return null
    val head = if (scope.isEmpty()) "Карта кода рабочего дерева" else "Карта кода области задачи (${scope.joinToString(", ")})"
    return ContextSource(
        CODE_MAP_SOURCE, SourceLevel.CODE, config.project, Sensitivity.INTERNAL, Origin.REPOSITORY,
        "$head: файл — импорты; строка: объявление. Собрана по тексту, без компилятора — сверяй с файлами.\n$text",
    )
}

/** Путь рабочего дерева задачи; дерева нет — `null`. */
internal fun Orchestrator.treePath(task: TaskId): String? = assignedTree(task)?.let { worktrees.worktrees[it]?.path }

/** Рабочий набор для handoff (D-41): без файлов, уже названных изменёнными. */
internal fun Orchestrator.relevantFiles(task: TaskId, modified: List<String>): List<String> =
    if (!efficiency.workingSet.enabled) emptyList() else workingSet(task)?.files(efficiency.workingSet.maxFiles, modified).orEmpty()

/** Изменённые и новые файлы рабочего дерева — факт `git status`, а не заявление хода (D-23). */
internal fun Orchestrator.changedFiles(path: String): List<String> {
    if (!efficiency.enrichHandoff) return emptyList()
    val st = git?.status(path)?.valueOrNull() ?: return emptyList()
    return (st.changed + st.untracked).distinct().sorted().take(MAX_HANDOFF_FILES)
}

/** Коммит работы задачи; отказ — его причина (A-52: раньше молча), `null` — закоммичено или нечего. */
internal fun Orchestrator.commitWork(task: TaskId, session: SessionId, path: String): String? {
    val g = git ?: return null
    val status = ok(g.status(path), "git status") ?: return "git status не удался"
    val all = (status.changed + status.untracked).distinct().sorted()
    // Кеши и артефакты (их создаёт и сама проверка: `python -m unittest` — `__pycache__`) — не работа хода:
    // не коммитятся, и это видно, а не молча (D-05; проверка на Redmi Note 13, 9 октября 2026).
    val files = committable(all)
    (all - files.toSet()).takeIf { it.isNotEmpty() }?.let { skipped ->
        problems += Diagnostic.warning(
            DiagCode.VALUE_INVALID, "не закоммичены артефакты: ${skipped.take(5).joinToString()}${if (skipped.size > 5) " и ещё ${skipped.size - 5}" else ""}", "task $task",
        )
    }
    if (status.conflicted.isNotEmpty()) return "в дереве задачи есть конфликты"
    if (files.isEmpty()) {
        if (mergesState.commits[task]?.commit != status.head) recordCommit(task, session, path, emptyList())
        return null
    }
    val tree = requireTreeId(task)
    ok(g.write(worktrees, tree, session, GitOp.ADD, files), "git add") ?: return "git add не удался"
    recordGitStatus(ok(g.write(worktrees, tree, session, GitOp.COMMIT, listOf("dpai: ${tasks.tasks.getValue(task).title}")), "git commit") != null)
    if (gitOk != true) return "git commit не удался"
    recordCommit(task, session, path, files)
    return null
}

internal fun Orchestrator.automationBefore(trigger: com.dpsmpx.dpai.automation.AutomationTrigger, task: TaskId, path: String): String? {
    if (automationGate === com.dpsmpx.dpai.automation.AutomationGate.NONE) return null
    val event = trigger.name + ":" + task.value + ":" + tasks.tasks.getValue(task).updatedAt.epochMillis
    val request = com.dpsmpx.dpai.automation.AutomationGateRequest(trigger, config.project, task, path, event,
        com.dpsmpx.dpai.core.hashing.Hashing.sha256(event).hex)
    val result = automationGate.before(request) { level -> verifier.verify(config.profile, level, path, null) }
    return when (result) {
        is Outcome.Success -> null
        is Outcome.Failure -> {
            problems += result.diagnostics
            result.errors.joinToString("; ") { it.message }
        }
    }
}

/**
 * Хеш коммита задачи — событие `GIT_COMMIT_CREATED` в её потоке (поиск,
 * ТЗ, §75) и поле `commit` следующих handoff. Хеш не прочитан — коммит
 * есть, но хеш неизвестен: это видно в журнале приложения, а не
 * записано выдуманным (D-13).
 */
private fun Orchestrator.recordCommit(task: TaskId, session: SessionId, path: String, files: List<String>) {
    val branch = assignedTree(task)?.let { worktrees.worktrees[it]?.branch } ?: return
    val head = git?.run(GitOp.HEAD, path)?.valueOrNull()?.stdout?.firstOrNull()?.trim()?.lowercase()
    if (head == null || !TaskCommit.HASH.matches(head)) {
        problems += Diagnostic.warning(DiagCode.GIT_COMMAND_FAILED, "коммит задачи сделан, хеш не прочитан: ${head ?: "git rev-parse не удался"}", "task $task")
        return
    }
    batch {
        implementationMessage(task, session, head, files)
        commitMerges(listOf(MergeEvent.Committed(task, TaskCommit(head, branch, clock.now()))))
    }
}

/**
 * Слияние ждёт ответа — в журнал; сам запрос задаёт вызывающий после пачки (askMerges в такте — после перезапуска).
 * В предложении — ветка и коммит, прошедший проверку (аудит O-02): сливается он, а не то, что в ветке
 * к моменту ответа. Прежнее предложение задачи с другим коммитом (задача снова была в работе) снимается.
 */
internal fun Orchestrator.recordMergeRequest(task: TaskId, branch: String, path: String, verifiedHead: String? = null) {
    val repo = config.repository ?: return
    val target = config.integrationBranch ?: return
    val head = verifiedHead ?: git?.run(GitOp.HEAD, path)?.valueOrNull()?.stdout?.firstOrNull()?.trim()?.lowercase()
    if (head == null || !TaskCommit.HASH.matches(head)) {
        problems += Diagnostic.warning(DiagCode.GIT_COMMAND_FAILED, "слияние не предложено: коммит проверенной работы не прочитан (${head ?: "git rev-parse не удался"})", "task $task")
        return
    }
    val proposal = Proposal("git.merge", "${repo.root}#$target", listOf(branch, head))
    val prior = mergesState.pending.values.filter { it.task == task }
    if (prior.any { it.proposal == proposal }) return
    commitMerges(prior.map { MergeEvent.Declined(task, it.approval, clock.now()) })
    commitMerges(listOf(MergeEvent.Requested(PendingMerge(task, ids.next(IdKinds.APPROVAL), proposal, clock.now() + requestTtl), clock.now())))
}

/** Ветка и проверенный коммит предложения; у предложения до аудита O-02 коммита нет — `null`. */
private fun Orchestrator.mergeParts(p: Proposal): Pair<String, String?> = p.arguments.first() to p.arguments.getOrNull(1)

/**
 * Запрос «Слить?» (D-49) — обычный запрос человеку (D-44): уведомление,
 * окно поверх приложений, вкладка «Запросы», `dpai answer`. Ветка и
 * цель — в тексте, под хешем запроса: ответ на другое предложение не
 * пройдёт. [failure] — почему прошлое слияние не удалось (A-30).
 */
internal fun Orchestrator.askMerge(m: PendingMerge, failure: String? = null) {
    val target = m.proposal.subject.substringAfterLast('#')
    val (branch, commit) = mergeParts(m.proposal)
    val what = commit?.let { "Ветка задачи $branch, проверенный коммит ${it.take(12)} → $target." } ?: "Ветка задачи $branch → $target."
    val body = (failure?.let { "Слияние не удалось: $it. " } ?: if (tasks.tasks[m.task]?.policy?.integrateDependencies == true)
        "Проверка шага прошла. Перед продвижением ветки проверю объединённый результат во временном дереве. " else "Проверка прошла. ") + what
    ask(
        RequestPurpose.TASK_MERGE, RequestKind.CONFIRMATION, "task:${m.task.value}:merge",
        "Слить в $target: ${taskTitle(m.task)}", body,
        listOf(RequestOption(MERGE, if (failure == null) "Слить" else "Повторить слияние", OptionRole.ACCEPT), RequestOption(DECLINE, "Не сливать", OptionRole.REJECT)),
        m.task, null,
    )
}

/** Ждущие слияния без ждущего запроса (истёк, перезапуск, прежний механизм одобрений) — спросить снова (A-51). */
internal fun Orchestrator.askMerges() {
    for (m in mergesState.pending.values.sortedBy { it.approval.value }) {
        // Задача снова в работе (аудит O-02) — не спрашивать: новая проверка заменит предложение.
        if (tasks.tasks[m.task]?.state != TaskState.DONE) continue
        if (requests.pendingFor("task:${m.task.value}:merge") == null) askMerge(m)
    }
}

/** Ответ на запрос слияния: «Слить» — `git merge` предложения из журнала, «Не сливать» — отказ в журнал. */
internal fun Orchestrator.resolveMerge(task: TaskId, option: String): Outcome<String> {
    val pending = mergesState.pending.values.firstOrNull { it.task == task }
        ?: return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "слияние задачи уже не ждёт ответа", "task $task")
    return when (option) {
        DECLINE -> Outcome.success("слияние отклонено").also {
            commitMerges(listOf(MergeEvent.Declined(task, pending.approval, clock.now())))
            retireTree(task)
        }
        MERGE -> {
            val repo = config.repository ?: return Outcome.failure(DiagCode.UNSUPPORTED, "у проекта нет репозитория")
            val g = git ?: return Outcome.failure(DiagCode.UNSUPPORTED, "нет Git")
            val target = pending.proposal.subject.substringAfterLast('#')
            // Аудит O-02: сливается проверенное — задача всё ещё `DONE`, ветка указывает на коммит из предложения.
            if (tasks.tasks[task]?.state != TaskState.DONE) {
                return Outcome.failure(DiagCode.STATE_CONFLICT, "задача снова в работе — слияние будет предложено после новой проверки", "task $task")
            }
            val (branch, commit) = mergeParts(pending.proposal)
            // Старое предложение после обновления читается, но не разрешает слияние непроверенной вершины ветки.
            if (commit == null) {
                return Outcome.failure(DiagCode.STATE_CONFLICT, "предложение без проверенного коммита — повторите проверку задачи", "task $task")
            }
            val now = g.run(GitOp.REV_PARSE, repo.root, listOf(branch)).valueOrNull()?.stdout?.firstOrNull()?.trim()?.lowercase()
            if (now != commit) {
                return Outcome.failure(DiagCode.STATE_CONFLICT, "ветка $branch изменилась после проверки (${now?.take(12) ?: "нет ветки"} вместо ${commit.take(12)}) — не сливаю", "task $task")
            }
            mergeBlocker(g, repo.root, target)?.let { return it }
            if (tasks.tasks.getValue(task).policy.integrateDependencies)
                return integratePlanStep(task, pending, g, repo.root, target, branch, commit)
            val what = listOf(commit)
            when (val m = g.run(GitOp.MERGE, repo.root, what)) {
                is Outcome.Failure -> m.also {
                    // A-54: конфликт оставил бы рабочую копию автора посреди слияния, и повтор упал бы
                    // на нём же. До слияния копия была чистой (mergeBlocker), так что отмена ничего не теряет.
                    g.run(GitOp.MERGE_ABORT, repo.root)
                }
                is Outcome.Success -> Outcome.success("слито в $target").also {
                    commitMerges(listOf(MergeEvent.Merged(task, pending.approval, clock.now())))
                    retireTree(task)
                }
            }
        }
        else -> Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "вариант «$option» не к этому запросу")
    }
}

/** D-228: текущий участник плана проверяется вместе с уже принятой веткой, без нового ИИ-хода. */
private fun Orchestrator.integratePlanStep(task: TaskId, pending: PendingMerge, git: GitService, root: String,
    target: String, branch: String, commit: String): Outcome<String> {
    val trees = config.worktreeRoot ?: return Outcome.failure(DiagCode.WORKTREE_MISSING, "не задан каталог временных деревьев")
    if (documents == null) return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "свидетельство проверки интеграции негде сохранить")
    val consent = requests.pendingFor("task:${task.value}:merge")
        ?: return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "запрос слияния больше не действует")
    if (!beginIntegration(task)) return Outcome.failure(DiagCode.WORKTREE_OWNED, "проверка интеграции задачи уже выполняется")
    try {
        val id = ids.next(IdKinds.WORKTREE)
        val request = com.dpsmpx.dpai.orchestrator.git.PlanIntegration.Request(config.project, task, pending.approval,
            root, target, branch, commit, "${trees.trimEnd('/')}/.integration/${id.value}",
            "refs/dpai/integration/${task.value}/${id.value}")
        val result = com.dpsmpx.dpai.orchestrator.git.PlanIntegration(git, verifier, clock).apply(request, config.profile, config.level,
            persist = { saveTaskDocument("integration", task, it) }, authorize = {
                if (storageBroken || externalPause() || consent.expired(clock.now()) || requests.requests[consent.id] != consent ||
                    mergesState.pending[pending.approval] != pending || tasks.tasks[task]?.state != TaskState.DONE)
                    Outcome.failure(DiagCode.STATE_CONFLICT, "одобрение или состояние интеграции изменилось")
                else Outcome.success(Unit)
            })
        problems += result.warnings
        return when (result) {
            is Outcome.Failure -> result
            is Outcome.Success -> {
                commitMerges(listOf(MergeEvent.Merged(task, pending.approval, clock.now())))
                say(task, ChatRole.EVENT, "Объединённый результат проверен: ${result.value.commit}; отчёт ${result.value.report.hash}; ${result.value.reference}")
                retireTree(task)
                Outcome.success("слито в $target после проверки объединённого результата")
            }
        }
    } finally { endIntegration(task) }
}

/**
 * Дерево задачи после слияния или отказа от него (ревью A-65): работа —
 * в ветке задачи, её коммиты не трогаются, а дерево больше не нужно и
 * иначе копилось бы на диске target. Только `git worktree remove` без
 * `--force`: в дереве незакоммиченное или неотслеживаемое (кеши проверки
 * и т. п.) — git откажет, дерево останется, и автор увидит, что убрать
 * его — за ним. Разрушительного без одобрения нет (T10).
 */
private fun Orchestrator.retireTree(task: TaskId) {
    val id = assignedTree(task) ?: return
    val w = worktrees.worktrees[id]?.takeIf { !it.removed && it.owner == null } ?: return
    val repo = config.repository ?: return
    val g = git ?: return
    when (val r = g.run(GitOp.WORKTREE_REMOVE, repo.root, listOf(w.path))) {
        is Outcome.Failure -> problems += Diagnostic.warning(
            DiagCode.GIT_COMMAND_FAILED,
            "дерево задачи оставлено: ${r.errors.first().message}; ветка ${w.branch} цела, удалить дерево — `git worktree remove --force ${w.path}`",
            "task $task",
        )
        is Outcome.Success -> {
            commitWorktrees(Worktrees.remove(worktrees, id, clock.now()).valueOrNull().orEmpty())
            unbindTree(task)
        }
    }
}

/**
 * Почему слить в [target] сейчас нельзя, или `null`. `git merge` сливает в
 * выгруженную ветку, а одобрено слияние в [target] (ревью A-68, A-53):
 * переключать ветку в рабочей копии автора молча нельзя — отказ с
 * причиной, и запрос «Повторить слияние» (A-30). Изменения и конфликты
 * в копии — тоже отказ: слияние поверх них нельзя чисто отменить (A-54).
 */
private fun Orchestrator.mergeBlocker(g: GitService, root: String, target: String): Outcome.Failure? {
    val s = when (val st = g.status(root)) {
        is Outcome.Failure -> return st
        is Outcome.Success -> st.value
    }
    return when {
        s.branch != target -> Outcome.failure(
            DiagCode.MERGE_TARGET_NOT_READY,
            "в рабочей копии выгружена ${s.branch?.let { "ветка $it" } ?: "не ветка (detached HEAD)"}, а слияние — в $target: выгрузите $target",
            root,
        )
        s.changed.isNotEmpty() || s.conflicted.isNotEmpty() -> Outcome.failure(
            DiagCode.MERGE_TARGET_NOT_READY,
            "в рабочей копии ${if (s.conflicted.isNotEmpty()) "незавершённое слияние" else "незакоммиченные изменения"}: закоммитьте или уберите их",
            root,
        )
        else -> null
    }
}

/** Ход прерван: handoff, прежняя сессия снята, задача ждёт продолжения (сценарий V1 2). */
internal fun Orchestrator.handOff(task: TaskId, session: SessionId, by: HandoffReason? = null, next: String? = null) {
    writeHandoff(task, session, by, next)
    completeHandoff(task, session)
}

internal fun Orchestrator.completeHandoff(task: TaskId, session: SessionId) {
    commitSessions(sessionsLogic.transition(sessions, session, SessionState.CANCELLED, clock.now(), DiagCode.SESSION_HANDED_OFF).valueOrNull().orEmpty())
    releaseLease(session)
    releaseTree(task, session)
    commitTasks(ok(tasksLogic.continueLater(tasks, task, clock.now()), "продолжение задачи").orEmpty())
}

/**
 * Handoff сессии: что сделано и изменено, что дальше. Причина по
 * умолчанию — по коду остановки хода; от человека — своя, и ключ
 * уникален: второй запрос в ту же сессию — второй handoff, а не повтор.
 */
internal fun Orchestrator.writeHandoff(task: TaskId, session: SessionId, by: HandoffReason?, next: String?,
                         fileBinding: com.dpsmpx.dpai.contexts.CliFileBinding? = null, requireSaved: Boolean = false): Handoff? {
    val s = sessions.sessions.getValue(session)
    val bundle = activeContext(task)
    val modified = treePath(task)?.let(::changedFiles).orEmpty()
    val id = ids.next(IdKinds.HANDOFF)
    val handoff = Handoff(
        id = id,
        key = if (by == null) "${session.value}:handoff" else "${session.value}:user:${id.value}",
        reason = by ?: when (s.lastReason) {
            DiagCode.CLAUDE_RATE_LIMITED -> HandoffReason.ACCOUNT_EXHAUSTED
            DiagCode.CLAUDE_CONTEXT_OVERFLOW -> if (efficiency.resume.enabled) HandoffReason.CONTEXT_OVERFLOW else HandoffReason.NEAR_LIMIT
            else -> HandoffReason.NEAR_LIMIT
        },
        session = session,
        task = task,
        project = config.project,
        context = bundle?.id ?: ids.next(IdKinds.CONTEXT),
        contextHash = bundle?.hash ?: com.dpsmpx.dpai.core.hashing.Hashing.sha256(""),
        state = "ход ${s.turn} прерван: ${s.lastReason ?: "без причины"}",
        completed = emptyList(), verified = emptyList(), failed = emptyList(),
        warnings = listOfNotNull(s.lastReason?.name), openProblems = emptyList(), currentAction = null,
        nextAction = next ?: "продолжить с места остановки в той же сессии",
        modifiedFiles = modified,
        commit = mergesState.commits[task]?.commit, branch = assignedTree(task)?.let { worktrees.worktrees[it]?.branch },
        workspace = treePath(task), createdAt = clock.now(),
        relevantFiles = relevantFiles(task, modified), summary = workingSet(task)?.summary, fileBinding = fileBinding,
    )
    // Передача очереди и ссылки требуют долговечного handoff до планирования.
    val durable = fileBinding != null || requireSaved
    if (durable && (documents == null || saveTaskDocument("handoff", task, handoff.toJson()) is Outcome.Failure)) return null
    handoffs.create(handoff)
    if (!durable) saveTaskDocument("handoff", task, handoff.toJson())
    recordAgentMessage(task, AgentMessageFields(AgentMessageType.IMPLEMENTATION_RESULT, AgentMessageStatus.INCOMPLETE,
        sender = session.value, origin = Origin.MODEL, data = JsonObject.of("reason" to JsonString(handoff.reason.name),
            "files" to JsonArray(modified.map { JsonString(TaskCommunication.clean(it, 160)) })),
        evidence = listOfNotNull(TaskCommunication.ref(AgentEvidenceKind.HANDOFF, handoff.hash.hex),
            TaskCommunication.ref(AgentEvidenceKind.CONTEXT, handoff.contextHash.hex))))
    return handoff
}

internal fun Orchestrator.releaseTree(task: TaskId, session: SessionId) {
    val tree = assignedTree(task) ?: return
    commitWorktrees(Worktrees.release(worktrees, tree, session, clock.now()).valueOrNull().orEmpty())
}

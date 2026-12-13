package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.automation.AutomationTrigger
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.git.Worktrees
import com.dpsmpx.dpai.tasks.Tasks

internal fun Orchestrator.acceptApiResult(session: SessionId, bindingHash: String): Outcome<TaskState> {
    fun denied(message: String): Outcome<TaskState> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
    if (storageBroken || inBatch || externalPause() || aiAdmission.active() != 0 || aiAdmission.failure() != null)
        return denied("контур или модель ещё заняты либо не сверены")
    val store = documents ?: return denied("нет хранилища API-намерений")
    val runs = ApiTaskRunStore(store)
    val run = when (val saved = runs.read(session)) {
        is Outcome.Failure -> return saved
        is Outcome.Success -> saved.value ?: return denied("API-ход не записан")
    }
    val identity = run.identity
    val base = identity.baseHead ?: return denied("исходный HEAD не записан")
    val task = tasks.tasks[identity.task] ?: return denied("задача отсутствует")
    val record = sessions.sessions[session] ?: return denied("API-сессия отсутствует")
    val tree = taskWorktree(task.id) ?: return denied("дерево задачи отсутствует")
    val repository = config.repository ?: return denied("репозиторий отсутствует")
    val settled = task.state in setOf(TaskState.VERIFIED, TaskState.DONE) && record.state == SessionState.COMPLETED
    if (run.phase != ApiTaskRunPhase.REPORTED || config.project != identity.project || bindingHash != identity.bindingHash ||
        record.apiModel != identity.model || record.target != identity.target || record.task != task.id ||
        (!settled && (task.state != TaskState.RUNNING || record.state !in setOf(SessionState.RUNNING, SessionState.RECOVERY_PENDING))) ||
        task.held || task.archived || tree.removed ||
        tree.id != identity.tree || tree.repository != repository.id || record.target != repository.target ||
        tree.path == repository.root || tree.branch == config.integrationBranch ||
        (tree.owner != session && !(settled && tree.owner == null)))
        return denied("задача, сессия или рабочая ветка изменились после API-хода")
    val scope = task.scope ?: return denied("нет области записи")
    val g = git ?: return denied("Git недоступен")
    val stored = when (val saved = runs.readAcceptance(identity)) {
        is Outcome.Failure -> return saved
        is Outcome.Success -> saved.value
    }
    val intent = if (stored != null) stored else when (val prepared = prepareApiAcceptance(session, bindingHash)) {
        is Outcome.Failure -> return prepared
        is Outcome.Success -> prepared.value
    }
    if (intent.branch != tree.branch) return denied("ветка изменилась после подготовки коммита")
    val profile = config.profile ?: return denied("профиль проверки удалён")
    val steps = when (val plan = verifier.plan(profile, config.level)) {
        is Outcome.Failure -> return plan
        is Outcome.Success -> plan.value
    }
    if (profile.project != identity.project || config.level != intent.receipt.level ||
        apiVerificationProfileHash(profile.project, config.level, steps) != intent.receipt.profileHash)
        return denied("профиль проверки изменён после подготовки коммита")
    val status = when (val observed = g.apiFingerprint(tree.path, scope)) {
        is Outcome.Failure -> return observed
        is Outcome.Success -> observed.value.first
    }
    if (status.branch != tree.branch || status.head !in setOf(base, intent.commitHash))
        return denied("ветка или HEAD изменились; требуется ручная сверка")
    val approved = if (status.head == base && !settled) {
        val active = inspectVerifiedApiTask(session, bindingHash, requireStaged = true)
        if (active is Outcome.Failure) return active
        if (active.valueOrNull() != intent.receipt) return denied("свидетельство изменилось перед продвижением ветки")
        apiAdvanceBranch(runs, intent, tree, bindingHash).let {
            when (it) {
                is Outcome.Failure -> return it
                is Outcome.Success -> it.value
            }
        }
    } else intent
    if (!approved.gatesPassed) return denied("продвижение ветки не подтверждено автоматизациями")
    when (val shape = g.checkApiCommit(tree.path, approved.commitHash, approved.treeHash, base)) {
        is Outcome.Failure -> return shape
        is Outcome.Success -> Unit
    }
    val final = when (val checked = g.apiFingerprint(tree.path, scope)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value.first
    }
    if (final.branch != tree.branch || final.head != approved.commitHash || !final.clean)
        return denied("после продвижения нужны точный HEAD и чистое рабочее дерево")
    if (!settled) {
        val marker = when (val saved = runs.readTask(task.id)) {
            is Outcome.Failure -> return saved
            is Outcome.Success -> saved.value
        }
        if (marker != run) return denied("сессия больше не владеет маркером API-задачи")
        val now = clock.now()
        val implemented = tasksLogic.move(tasks, task.id, TaskState.IMPLEMENTED, now)
        if (implemented is Outcome.Failure) return implemented
        val claimed = implemented.valueOrNull().orEmpty()
        val verified = tasksLogic.recordVerification(Tasks.applyAll(tasks, claimed), task.id, "PASSED", approved.receipt.reportHash, now)
        if (verified is Outcome.Failure) return verified
        val taskEvents = claimed + verified.valueOrNull().orEmpty()
        val completion = if (task.reviewRoles().isEmpty()) {
            when (val completed = tasksLogic.complete(Tasks.applyAll(tasks, taskEvents), task.id, now)) {
                is Outcome.Failure -> return completed
                is Outcome.Success -> completed.value
            }
        } else emptyList()
        val sessionEvents = sessionsLogic.transition(sessions, session, SessionState.COMPLETED, now)
        if (sessionEvents is Outcome.Failure) return sessionEvents
        val released = Worktrees.release(worktrees, tree.id, session, now)
        if (released is Outcome.Failure) return released
        batch {
            implementationMessage(task.id, session, approved.commitHash,
                status.changed.takeIf { status.head == base })
            commitMerges(listOf(MergeEvent.Committed(task.id, TaskCommit(approved.commitHash, tree.branch, now))))
            commitSessions(sessionEvents.valueOrNull().orEmpty())
            commitTasks(taskEvents + completion)
            commitWorktrees(released.valueOrNull().orEmpty())
            if (completion.isNotEmpty()) recordMergeRequest(task.id, tree.branch, tree.path, approved.commitHash)
        }
    } else if (tree.owner != null || task.verification?.reportHash != approved.receipt.reportHash) {
        return denied("журнал завершения API-задачи требует сверки")
    }
    return when (val cleared = runs.clearAcceptedTaskFence(approved)) {
        is Outcome.Failure -> cleared
        is Outcome.Success -> Outcome.success(tasks.tasks.getValue(task.id).state, cleared.diagnostics)
    }
}

private fun Orchestrator.prepareApiAcceptance(session: SessionId, bindingHash: String): Outcome<ApiTaskAcceptanceIntent> {
    val reported = when (val evidence = inspectReportedApiTask(session, bindingHash)) {
        is Outcome.Failure -> return evidence
        is Outcome.Success -> evidence.value
    }
    val staged = when (val result = stageReportedApiTask(reported)) {
        is Outcome.Failure -> return result
        is Outcome.Success -> result.value
    }
    val report = when (val result = verifyReportedApiTask(staged)) {
        is Outcome.Failure -> return result
        is Outcome.Success -> result.value
    }
    if (report.verdict != com.dpsmpx.dpai.verification.Verdict.PASSED) {
        val code = if (report.verdict == com.dpsmpx.dpai.verification.Verdict.INCOMPLETE)
            DiagCode.VERIFICATION_STEP_UNAVAILABLE else DiagCode.VERIFICATION_FAILED
        return Outcome.failure(Diagnostic.error(code, "приёмка API-задачи — ${report.verdict}; правки сохранены")
            .withCauses(report.diagnostics))
    }
    val receipt = when (val result = inspectVerifiedApiTask(session, bindingHash, requireStaged = true)) {
        is Outcome.Failure -> return result
        is Outcome.Success -> result.value
    }
    return when (val commit = prepareVerifiedApiCommit(receipt)) {
        is Outcome.Failure -> commit
        is Outcome.Success -> recordVerifiedApiAcceptance(receipt, commit.value)
    }
}

private fun Orchestrator.apiAdvanceBranch(runs: ApiTaskRunStore, intent: ApiTaskAcceptanceIntent,
    tree: com.dpsmpx.dpai.git.Worktree, bindingHash: String): Outcome<ApiTaskAcceptanceIntent> {
    val identity = intent.receipt.identity
    val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "Git недоступен")
    val base = identity.baseHead ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "исходный HEAD не записан")
    for (trigger in listOf(AutomationTrigger.BEFORE_ACCEPT, AutomationTrigger.BEFORE_COMMIT)) {
        automationBefore(trigger, identity.task, tree.path)?.let { return Outcome.failure(DiagCode.VERIFICATION_FAILED, it) }
    }
    val current = when (val receipt = inspectVerifiedApiTask(identity.session, bindingHash, requireStaged = true)) {
        is Outcome.Failure -> return receipt
        is Outcome.Success -> receipt.value
    }
    if (current != intent.receipt) return Outcome.failure(DiagCode.STATE_CONFLICT, "автоматизация изменила проверенный результат")
    when (val shape = g.checkApiCommit(tree.path, intent.commitHash, intent.treeHash, base)) {
        is Outcome.Failure -> return shape
        is Outcome.Success -> Unit
    }
    if (!intent.gatesPassed) when (val saved = runs.approveAcceptance(intent)) {
        is Outcome.Failure -> return saved
        is Outcome.Success -> Unit
    }
    return when (val advanced = g.write(worktrees, tree.id, identity.session, GitOp.API_ADVANCE_BRANCH,
        listOf("refs/heads/" + tree.branch, intent.commitHash, base))) {
        is Outcome.Failure -> advanced
        is Outcome.Success -> Outcome.success(intent.copy(gatesPassed = true))
    }
}

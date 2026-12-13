package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.tasks.TaskEvent
import com.dpsmpx.dpai.verification.VerificationReport

internal fun Orchestrator.readApiEvidence(session: SessionId, expectedBindingHash: String, requireStaged: Boolean): Outcome<ApiTaskResultEvidence> {
    fun denied(message: String): Outcome<ApiTaskResultEvidence> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
    if (storageBroken || inBatch || externalPause() || aiAdmission.active() != 0)
        return denied("контур или модель ещё заняты")
    val record = sessions.sessions[session] ?: return denied("API-сессия отсутствует")
    val model = record.apiModel ?: return denied("сессия не API")
    val task = tasks.tasks[record.task] ?: return denied("задача отсутствует")
    if (task.state != TaskState.RUNNING || task.held || task.archived ||
        record.state !in setOf(SessionState.RUNNING, SessionState.RECOVERY_PENDING) ||
        openSessions(task.id).any { it.id != session })
        return denied("состояние задачи не допускает сверку")
    val repository = config.repository ?: return denied("репозиторий отсутствует")
    val tree = taskWorktree(task.id) ?: return denied("дерево отсутствует")
    if (tree.removed || tree.owner != session || tree.repository != repository.id ||
        record.target != repository.target || tree.path == repository.root || tree.branch == config.integrationBranch)
        return denied("дерево больше не принадлежит исходной API-сессии")
    val store = documents ?: return denied("нет хранилища намерений")
    val run = when (val result = ApiTaskRunStore(store).readTask(task.id)) {
        is Outcome.Failure -> return result
        is Outcome.Success -> result.value ?: return denied("намерение API-сессии отсутствует")
    }
    val identity = run.identity
    if (identity.project != config.project || identity.task != task.id || identity.session != session ||
        identity.tree != tree.id || identity.target != record.target || identity.model != model ||
        identity.bindingHash != expectedBindingHash)
        return denied("долговечное намерение не соответствует исходной привязке")
    val scope = task.scope ?: return denied("нет области записи")
    val g = git ?: return denied("Git недоступен")
    if (run.phase != ApiTaskRunPhase.REPORTED) return denied("нормальный ответ API не подтверждён")
    val (status, fingerprint) = when (val observed = g.apiFingerprint(tree.path, scope, requireStaged)) {
        is Outcome.Failure -> return observed
        is Outcome.Success -> observed.value
    }
    return ApiTaskResultEvidence.inspect(run, tree.branch, scope, status, fingerprint)
}

internal fun Orchestrator.stageApiEvidence(expected: ApiTaskResultEvidence): Outcome<ApiTaskResultEvidence> {
    val identity = expected.run.identity
    val current = when (val checked = inspectReportedApiTask(identity.session, identity.bindingHash)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (current != expected || current.fingerprint == null || current.observedPaths.isEmpty() || aiAdmission.failure() != null)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "нет актуального набора изменений для индекса API-задачи")
    val tree = taskWorktree(identity.task) ?: return Outcome.failure(DiagCode.WORKTREE_MISSING, "нет дерева API-задачи")
    val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "Git недоступен")
    val store = documents ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет хранилища намерений")
    when (val invalidated = ApiTaskRunStore(store).invalidateVerification(identity)) {
        is Outcome.Failure -> return invalidated
        is Outcome.Success -> Unit
    }
    when (val staged = g.write(worktrees, tree.id, identity.session, GitOp.API_ADD, current.observedPaths)) {
        is Outcome.Failure -> return staged
        is Outcome.Success -> Unit
    }
    val after = when (val checked = inspectReportedApiTask(identity.session, identity.bindingHash, requireStaged = true)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (after.observedPaths != current.observedPaths)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "набор изменений при подготовке индекса изменился; требуется сверка")
    return Outcome.success(after)
}

internal fun Orchestrator.verifyApiEvidence(expected: ApiTaskResultEvidence): Outcome<VerificationReport> {
    val identity = expected.run.identity
    val current = when (val checked = inspectReportedApiTask(identity.session, identity.bindingHash)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (current != expected || current.fingerprint == null) return Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство API-результата устарело")
    val profile = config.profile ?: return Outcome.failure(DiagCode.VERIFICATION_PROFILE_MISSING, "нет профиля проверки API-задачи")
    if (profile.project != identity.project)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "профиль проверки другого проекта")
    val steps = when (val p = verifier.plan(profile, config.level)) {
        is Outcome.Failure -> return p
        is Outcome.Success -> p.value
    }
    if (steps.none { it.required })
        return Outcome.failure(DiagCode.VERIFICATION_PROFILE_MISSING, "нет обязательных проверок API-задачи")
    val tree = taskWorktree(identity.task)
        ?: return Outcome.failure(DiagCode.WORKTREE_MISSING, "нет дерева API-задачи")
    val store = documents ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет хранилища намерений")
    val runs = ApiTaskRunStore(store)
    // Даже если проверка изменит файлы, упадёт или процесс завершится,
    // прежний PASSED уже не может быть принят после её запуска.
    when (val invalidated = runs.invalidateVerification(identity)) {
        is Outcome.Failure -> return invalidated
        is Outcome.Success -> Unit
    }
    val report = verifier.verify(profile, config.level, tree.path, current.head)
    val after = when (val checked = inspectReportedApiTask(identity.session, identity.bindingHash)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (after != current)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "наблюдаемое состояние дерева изменилось во время проверки")
    return when (val saved = runs.recordVerification(identity, report, current.fingerprint, apiVerificationProfileHash(profile.project, config.level, steps))) {
        is Outcome.Failure -> saved
        is Outcome.Success -> {
            batch {
                testMessage(identity.task, report)
                commitTasks(listOf(TaskEvent.VerificationRecorded(identity.task,
                    com.dpsmpx.dpai.tasks.VerificationRecord(report.verdict.name, report.hash.hex), clock.now())))
            }
            Outcome.success(report, saved.diagnostics)
        }
    }
}

internal fun Orchestrator.readVerificationReceipt(session: SessionId, expectedBindingHash: String, requireStaged: Boolean): Outcome<ApiTaskVerificationReceipt> {
    val evidence = when (val checked = inspectReportedApiTask(session, expectedBindingHash, requireStaged)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    val identity = evidence.run.identity
    val fingerprint = evidence.fingerprint ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет отпечатка Git")
    val profile = config.profile ?: return Outcome.failure(DiagCode.VERIFICATION_PROFILE_MISSING, "нет профиля проверки API-задачи")
    if (profile.project != identity.project)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "профиль проверки другого проекта")
    val steps = when (val p = verifier.plan(profile, config.level)) {
        is Outcome.Failure -> return p
        is Outcome.Success -> p.value
    }
    if (steps.none { it.required })
        return Outcome.failure(DiagCode.VERIFICATION_PROFILE_MISSING, "нет обязательных проверок API-задачи")
    val store = documents ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет хранилища намерений")
    val receipt = when (val saved = ApiTaskRunStore(store).readVerification(identity, fingerprint,
        apiVerificationProfileHash(profile.project, config.level, steps))) {
        is Outcome.Failure -> return saved
        is Outcome.Success -> saved.value ?: return Outcome.failure(DiagCode.VERIFICATION_FAILED, "нет свидетельства проверки API-задачи")
    }
    if (receipt.level != config.level || receipt.verdict != com.dpsmpx.dpai.verification.Verdict.PASSED)
        return Outcome.failure(DiagCode.VERIFICATION_FAILED, "нет успешной проверки текущего уровня")
    return Outcome.success(receipt)
}

internal fun Orchestrator.materializeApiTree(session: SessionId, expectedBindingHash: String): Outcome<String> {
    val before = when (val checked = inspectVerifiedApiTask(session, expectedBindingHash, requireStaged = true)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (aiAdmission.failure() != null)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "контур допуска не сверён")
    val tree = taskWorktree(before.identity.task)
        ?: return Outcome.failure(DiagCode.WORKTREE_MISSING, "нет дерева API-задачи")
    val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "Git недоступен")
    val hash = when (val written = g.apiWriteTree(worktrees, tree.id, session)) {
        is Outcome.Failure -> return written
        is Outcome.Success -> written.value
    }
    val after = when (val checked = inspectVerifiedApiTask(session, expectedBindingHash, requireStaged = true)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (before != after)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство изменилось при материализации индекса")
    // Сверяем содержимое неизменяемого объекта с отпечатком отчёта.
    // Повтор одного хеша write-tree сам по себе не доказывает эту связь.
    val scope = tasks.tasks[before.identity.task]?.scope
        ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет области записи")
    val base = before.identity.baseHead
        ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет исходного HEAD")
    when (val matched = g.checkApiTree(tree.path, scope, base, hash, before.fingerprint)) {
        is Outcome.Failure -> return matched
        is Outcome.Success -> Unit
    }
    val final = when (val checked = inspectVerifiedApiTask(session, expectedBindingHash, requireStaged = true)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (final != before)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство изменилось при проверке объекта")
    return Outcome.success(hash)
}

internal fun Orchestrator.prepareApiCommit(expected: ApiTaskVerificationReceipt): Outcome<String> {
    val identity = expected.identity
    val store = documents ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет хранилища намерений")
    when (val pendingAcceptance = ApiTaskRunStore(store).readAcceptance(identity)) {
        is Outcome.Failure -> return pendingAcceptance
        is Outcome.Success -> if (pendingAcceptance.value != null)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "намерение принятия уже записано; требуется его сверка")
    }
    val before = when (val checked = inspectVerifiedApiTask(identity.session, identity.bindingHash, requireStaged = true)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (before != expected)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство проверенного индекса устарело")
    val hash = when (val captured = materializeVerifiedApiTree(identity.session, identity.bindingHash)) {
        is Outcome.Failure -> return captured
        is Outcome.Success -> captured.value
    }
    val tree = taskWorktree(identity.task) ?: return Outcome.failure(DiagCode.WORKTREE_MISSING, "нет дерева API-задачи")
    val task = tasks.tasks[identity.task] ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет задачи")
    val base = identity.baseHead ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет исходного HEAD")
    val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "Git недоступен")
    val commit = when (val created = g.apiCommitTree(worktrees, tree.id, identity.session, hash, base, "dpai: ${task.title}")) {
        is Outcome.Failure -> return created
        is Outcome.Success -> created.value
    }
    val after = when (val checked = inspectVerifiedApiTask(identity.session, identity.bindingHash, requireStaged = true)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (after != before)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство изменилось при создании объекта коммита")
    return Outcome.success(commit)
}

internal fun Orchestrator.recordApiAcceptance(expected: ApiTaskVerificationReceipt, commitHash: String): Outcome<ApiTaskAcceptanceIntent> {
    val identity = expected.identity
    val store = documents ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет хранилища намерений")
    val before = when (val checked = inspectVerifiedApiTask(identity.session, identity.bindingHash, requireStaged = true)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (before != expected || aiAdmission.failure() != null || !ApiTaskRunIdentity.validHead(commitHash))
        return Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство или объект коммита не подтверждены")
    val hash = when (val captured = materializeVerifiedApiTree(identity.session, identity.bindingHash)) {
        is Outcome.Failure -> return captured
        is Outcome.Success -> captured.value
    }
    val tree = taskWorktree(identity.task) ?: return Outcome.failure(DiagCode.WORKTREE_MISSING, "нет дерева API-задачи")
    val base = identity.baseHead ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет исходного HEAD")
    val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "Git недоступен")
    when (val shape = g.checkApiCommit(tree.path, commitHash, hash, base)) {
        is Outcome.Failure -> return shape
        is Outcome.Success -> Unit
    }
    val after = when (val checked = inspectVerifiedApiTask(identity.session, identity.bindingHash, requireStaged = true)) {
        is Outcome.Failure -> return checked
        is Outcome.Success -> checked.value
    }
    if (after != before) return Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство изменилось при записи намерения")
    val intent = try { ApiTaskAcceptanceIntent(before, tree.branch, hash, commitHash) }
        catch (_: IllegalArgumentException) { return Outcome.failure(DiagCode.STATE_CONFLICT, "неверная привязка намерения принятия") }
    return when (val saved = ApiTaskRunStore(store).beginAcceptance(intent)) {
        is Outcome.Failure -> saved
        is Outcome.Success -> Outcome.success(intent, saved.diagnostics)
    }
}

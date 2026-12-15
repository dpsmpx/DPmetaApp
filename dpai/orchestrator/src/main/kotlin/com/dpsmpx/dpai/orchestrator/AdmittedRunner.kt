package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.events.EventType
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.execution.agent.RunState
import com.dpsmpx.dpai.execution.claude.ClaudeCodeCli
import com.dpsmpx.dpai.execution.claude.ClaudeRequest
import com.dpsmpx.dpai.execution.claude.ClaudeRunner
import com.dpsmpx.dpai.execution.claude.RunnerState
import com.dpsmpx.dpai.execution.claude.RunnerUpdate

/** Допуск перед реальным CLI; журнал намерения переживает смерть процесса Android. */
class AdmittedRunner internal constructor(
    private val delegate: ClaudeRunner,
    private val agent: AgentClient,
    private val target: ExecutionTargetId,
    private val admission: AiAdmission,
    private val location: String,
    private val strictEvidence: (SessionId) -> CliLaunchEvidence?,
) : ClaudeRunner by delegate {
    /** Штатная сборка пока не имеет источника подтверждений строгого контроллера. */
    constructor(delegate: ClaudeRunner, agent: AgentClient, target: ExecutionTargetId,
                admission: AiAdmission = AiAdmission.global,
                location: String = Hashing.sha256(target.value).hex) :
        this(delegate, agent, target, admission, location, { null })

    @Synchronized
    override fun start(session: SessionId, request: ClaudeRequest, provider: ProviderSessionId?, resume: Boolean): Outcome<RunnerState> =
        turn(session, request) { delegate.start(session, it, provider, resume) }

    @Synchronized
    override fun send(session: SessionId, request: ClaudeRequest): Outcome<RunnerState> = turn(session, request) { delegate.send(session, it) }

    @Synchronized
    override fun resume(session: SessionId, request: ClaudeRequest): Outcome<RunnerState> = turn(session, request) { delegate.resume(session, it) }

    private fun turn(session: SessionId, request: ClaudeRequest, launch: (ClaudeRequest) -> Outcome<RunnerState>): Outcome<RunnerState> {
        val fingerprint = when (val binding = checkPendingLocation(session, request.workDir, true)) {
            is Outcome.Failure -> return binding
            is Outcome.Success -> binding.value
        }
        // Дополнительные каталоги и внешний MCP пока не входят в свидетельство.
        if (fingerprint != null && (request.addDirs.isNotEmpty() || request.mcpConfig != null))
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "строгий запуск не подтверждает дополнительные каталоги или MCP")
        val effective = controlled(request)
        val model = try {
            AiModelRef.native(effective.executor, effective.model)
        } catch (_: IllegalArgumentException) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "недопустимый идентификатор CLI-модели")
        }
        val previous = delegate.inspect(session).valueOrNull()?.run?.turn ?: 0
        if (previous < 0 || previous == Int.MAX_VALUE) return Outcome.failure(DiagCode.VALUE_INVALID, "недопустимый номер предыдущего ИИ-хода")
        val nextTurn = previous + 1
        when (val r = admission.acquireNativeTurn(session.value, model, target, nextTurn, location, fingerprint)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> Unit
        }
        // Сохранение намерения могло занять время. Снова проверяем до внешнего эффекта.
        if (fingerprint != null) {
            when (val fresh = checkPendingLocation(session, effective.workDir, true)) {
                is Outcome.Failure -> return fresh // долговечный резерв остаётся для сверки
                is Outcome.Success -> if (fresh.value != fingerprint)
                    return Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство изменилось перед запуском")
            }
        }
        // Даже исключение транспорта не доказывает, что процесс не запустился.
        val result = launch(effective)
        reconcile(session)
        return result
    }

    private fun controlled(request: ClaudeRequest): ClaudeRequest {
        if (!admission.configured()) return request
        val selected = request.model ?: admission.snapshot().policy?.allowed
            ?.firstOrNull { it.backend == AiModelRef.native(request.executor, null).backend }?.model
        return request.copy(model = selected, fallbackModel = null, singleModel = true,
            disallowedTools = (request.disallowedTools + listOf(ClaudeCodeCli.SUBAGENT_TOOL, "Task")).distinct())
    }

    /** Только подтверждённый выход; LOST и потерянный ответ сохраняют резерв. */
    @Synchronized
    fun reconcile(session: SessionId): Outcome<Unit> {
        val binding = checkPendingLocation(session)
        if (binding is Outcome.Failure) return binding
        val pending = admission.snapshot().pending.firstOrNull { it.owner == session.value } ?: return Outcome.success(Unit)
        if (pending.target != target || pending.location != location || pending.environmentFingerprint != binding.valueOrNull())
            return Outcome.failure(DiagCode.STATE_CONFLICT, "привязка ИИ-запуска изменилась: требуется сверка")
        return when (val r = agent.status(session)) {
            is Outcome.Failure -> if (r.errors.any { it.code == DiagCode.ENTITY_NOT_FOUND }) {
                // Исключаем запоздавший первый start. ID больше не используется, новый запуск получит новый ID.
                when (val fenced = agent.fenceStop(session)) { is Outcome.Failure -> fenced; is Outcome.Success -> admission.release(pending) }
            } else r
            is Outcome.Success -> {
                val expectedTurn = pending.turn
                if (expectedTurn != null && r.value.turn > expectedTurn)
                    return Outcome.failure(DiagCode.STATE_CONFLICT, "агент сообщает более поздний ход; требуется сверка исходного резерва")
                if (r.value.state != RunState.EXITED || r.value.turn < (pending.turn ?: 1)) return Outcome.success(Unit)
                val page = when (val read = agent.events(session, (r.value.lastSequence - 16).coerceAtLeast(0), 32)) {
                    is Outcome.Failure -> return read
                    is Outcome.Success -> read.value
                }
                val exit = page.events.lastOrNull { it.type == EventType.TARGET_PROCESS_EXITED &&
                    (it.payload["turn"] as? JsonNumber)?.toLongExact() == r.value.turn.toLong() }
                    ?: return Outcome.failure(DiagCode.AGENT_STOP_PENDING, "нет подтверждённого события выхода ИИ-хода")
                val survivors = exit.payload["survivors"]
                if (survivors != null && survivors !is JsonArray)
                    return Outcome.failure(DiagCode.AGENT_REPLY_INVALID, "повреждён список оставшихся процессов; резерв сохранён")
                if (survivors?.items?.isNotEmpty() == true) {
                    Outcome.failure(DiagCode.PROCESS_ORPHANS_LEFT, "после ИИ-хода остались процессы; резерв сохранён")
                } else admission.release(pending)
            }
        }
    }

    /** Не обращаемся к другому хосту даже для чтения или остановки прежней сессии. */
    private fun checkPendingLocation(session: SessionId, workDir: String? = null, requirePath: Boolean = false): Outcome<String?> {
        val pending = admission.snapshot().pending.firstOrNull { it.owner == session.value }
        if (pending != null && (pending.target != target || pending.location != location))
            return Outcome.failure(DiagCode.STATE_CONFLICT, "адрес ИИ-запуска изменён: исходный target ещё не сверен")
        val evidence = strictEvidence(session)
        val fingerprint = if (evidence == null) null else when (val fresh = evidence.verify(target, session, workDir, requirePath)) {
            is Outcome.Failure -> return fresh
            is Outcome.Success -> fresh.value
        }
        return when (val checked = admission.checkNativeEnvironment(session.value, fingerprint)) {
            is Outcome.Failure -> checked
            is Outcome.Success -> Outcome.success(fingerprint)
        }
    }

    private fun <T> onBoundTarget(session: SessionId, operation: () -> Outcome<T>): Outcome<T> {
        val binding = checkPendingLocation(session)
        if (binding is Outcome.Failure) return binding
        return operation().also { reconcile(session) }
    }

    @Synchronized override fun stream(session: SessionId): Outcome<List<RunnerUpdate>> = onBoundTarget(session) { delegate.stream(session) }
    @Synchronized override fun inspect(session: SessionId): Outcome<RunnerState> = onBoundTarget(session) { delegate.inspect(session) }
    @Synchronized override fun pause(session: SessionId): Outcome<RunnerState> = onBoundTarget(session) { delegate.pause(session) }
    @Synchronized override fun cancel(session: SessionId): Outcome<RunnerState> = onBoundTarget(session) { delegate.cancel(session) }
    @Synchronized override fun terminate(session: SessionId): Outcome<RunnerState> = onBoundTarget(session) { delegate.terminate(session) }

    @Synchronized override fun position(session: SessionId): Long? =
        if (checkPendingLocation(session) is Outcome.Failure) null else delegate.position(session)

    @Synchronized override fun adopt(session: SessionId, provider: ProviderSessionId, afterSequence: Long, turnRunning: Boolean, executor: Executor): Outcome<RunnerState> {
        val binding = checkPendingLocation(session)
        if (binding is Outcome.Failure) return binding
        // Даже при подхвате завершённого хода нельзя подменять backend незавершённого намерения.
        val pending = admission.snapshot().pending.firstOrNull { it.owner == session.value }
        if (pending != null && pending.model.backend != AiModelRef.native(executor, null).backend)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "исполнитель прежнего ИИ-запуска изменён")
        if (turnRunning) {
            when (val r = admission.recover(session.value, AiModelRef.native(executor, null), target, location, binding.valueOrNull())) {
                is Outcome.Failure -> return r
                is Outcome.Success -> Unit
            }
        }
        return delegate.adopt(session, provider, afterSequence, turnRunning, executor).also { reconcile(session) }
    }
}

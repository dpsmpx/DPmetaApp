package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.orchestrator.ApiTaskRunIdentity
import com.dpsmpx.dpai.orchestrator.ApiTaskRunStore
import com.dpsmpx.dpai.orchestrator.PreparedApiTask
import com.dpsmpx.dpai.ui.WorkspaceLocation
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.ChatReply
import com.dpsmpx.dpai.providers.ChatRequest
import com.dpsmpx.dpai.providers.ContextInputBudget
import com.dpsmpx.dpai.providers.PreparedToolChat
import com.dpsmpx.dpai.providers.StopKind
import com.dpsmpx.dpai.providers.ToolCall
import com.dpsmpx.dpai.providers.ToolResult
import com.dpsmpx.dpai.providers.ToolSpec
import com.dpsmpx.dpai.ui.ApiTaskBinding
import com.dpsmpx.dpai.ui.ApiTaskFileRuntime

/**
 * Только локальные сигналы отмены живых ходов. Сессии и владельцев
 * дерева меняет оркестратор после долговечной сверки, не этот реестр.
 * Токен отдельный для каждого хода; hooks транспорта вне замка реестра.
 */
internal class ApiTaskTurns {
    private val active = mutableMapOf<SessionId, Cancel>()

    fun isActive(session: SessionId): Boolean = synchronized(active) { session in active }

    fun <T> run(session: SessionId, parent: Cancel, action: (Cancel) -> Outcome<T>): Outcome<T> {
        val token = Cancel { parent.cancelled }
        synchronized(active) {
            if (session in active) return Outcome.failure(DiagCode.STATE_CONFLICT, "API-ход этой сессии уже выполняется")
            active[session] = token
        }
        try {
            parent.onCancel { token.cancel() }
            return action(token)
        } finally {
            synchronized(active) {
                if (active[session] === token) active.remove(session)
            }
        }
    }

    /** Успех означает отправленный сигнал, а не завершённый сетевой ход. */
    fun requestCancel(session: SessionId): Outcome<Unit> {
        val token = synchronized(active) { active[session] }
            ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет активного API-хода этой сессии")
        token.cancel()
        return Outcome.success(Unit)
    }
}

/** Один инструментальный ход будущей API-сессии. Не меняет состояние задачи и не подтверждает её выполнение. */
internal object ApiTaskTurn {
    private val mutations = setOf("write_file", "replace_text", "delete_file")

    /** Принимает только подготовленную оркестратором сессию и её собственное дерево.
     * Вызывающий связывает checkRoute с живым контуром под его замком.
     */
    fun runPrepared(
        prepared: PreparedApiTask,
        binding: ApiTaskBinding,
        files: ApiTaskFileRuntime,
        provider: PreparedToolChat,
        request: ChatRequest,
        cancel: Cancel,
        checkRoute: () -> Outcome<Unit>,
        beforeMutation: (ToolCall) -> Outcome<Unit>,
        onText: (String) -> Unit = {},
        communication: ((ToolCall) -> Outcome<String>)? = null,
    ): Outcome<ChatReply> {
        val plan = prepared.plan
        if (binding.project.project != plan.project || binding.target.id != plan.target ||
            prepared.tree.repository != binding.project.repository || prepared.tree.owner != prepared.session ||
            binding.session != prepared.session ||
            binding.location != WorkspaceLocation.task(binding.project, plan.task.id, prepared.tree) ||
            binding.profile != plan.context || binding.scope != plan.task.scope ||
            prepared.preparation.model != plan.model || request.model != plan.model.model ||
            request.effort != plan.task.policy.effort) {
            prepared.close()
            return Outcome.failure(DiagCode.STATE_CONFLICT, "подготовленный API-ход не соответствует привязке рабочего дерева")
        }
        return run(binding, files, provider, prepared.preparation, request, cancel, prepared.journal,
            checkRoute, beforeMutation, onText, baseHead = prepared.baseHead,
            difficulty = plan.assessment.difficulty, communication = communication)
    }

    fun run(
        binding: ApiTaskBinding,
        files: ApiTaskFileRuntime,
        provider: PreparedToolChat,
        preparation: AiAdmission.ApiPreparation,
        request: ChatRequest,
        cancel: Cancel,
        journal: ApiTaskRunStore,
        checkRoute: () -> Outcome<Unit>,
        beforeMutation: (ToolCall) -> Outcome<Unit>,
        onText: (String) -> Unit = {},
        baseHead: String? = null,
        difficulty: com.dpsmpx.dpai.tasks.TaskDifficulty? = null,
        communication: ((ToolCall) -> Outcome<String>)? = null,
    ): Outcome<ChatReply> = preparation.use {
        if (!files.matches(binding) || preparation.owner != "task:" + binding.session.value ||
            !preparation.model.api || preparation.model.model != request.model ||
            request.image != null || request.pdf != null) {
            return@use Outcome.failure(DiagCode.STATE_CONFLICT, "API-ход не соответствует резерву и дереву задачи")
        }
        fun authorize(): Outcome<Unit> {
            if (cancel.cancelled) return Outcome.failure(DiagCode.CANCELLED_BY_USER, "ход API-задачи отменён")
            when (val route = checkRoute()) { is Outcome.Failure -> return route; is Outcome.Success -> Unit }
            when (val allowed = files.authorize()) { is Outcome.Failure -> return allowed; is Outcome.Success -> Unit }
            return request.beforeSend?.invoke() ?: Outcome.success(Unit)
        }
        (authorize() as? Outcome.Failure)?.let { return@use it }
        val bounded = request.copy(
            inputBudget = ContextInputBudget(
                minOf(request.inputBudget?.maxChars ?: binding.profile.maxChars, binding.profile.maxChars),
                minOf(request.inputBudget?.maxTokens ?: binding.profile.maxTokens, binding.profile.maxTokens)),
            beforeSend = ::authorize,
        )
        val specs = ApiTaskFileRuntime.tools().map { ToolSpec(it.first, it.second, it.third) } +
            (if (communication != null) TaskCommunicationTools.specs else emptyList())
        fun error(failure: Outcome.Failure) = ToolResult(
            Redactor.STANDARD.redact(failure.errors.joinToString("; ") { it.message }).take(20_000), true)
        val task = binding.location.task ?: return@use Outcome.failure(DiagCode.STATE_CONFLICT, "нет задачи")
        val tree = binding.location.tree ?: return@use Outcome.failure(DiagCode.STATE_CONFLICT, "нет дерева задачи")
        val identity = ApiTaskRunIdentity(binding.project.project, task, binding.session, tree, binding.target.id, preparation.model,
            binding.hash, baseHead, difficulty)
        // Намерение до любого обращения к провайдеру. Повтор той же сессии
        // после перезапуска не отправляет запрос автоматически.
        (journal.begin(identity) as? Outcome.Failure)?.let { return@use it }
        val reply = try {
            provider.chatWithPreparedTools(preparation, bounded, specs, cancel, onText) { call ->
                (authorize() as? Outcome.Failure)?.let { return@chatWithPreparedTools error(it) }
                if (specs.none { it.name == call.name }) return@chatWithPreparedTools ToolResult("инструмент запрещён", true)
                if (communication != null && TaskCommunicationTools.specs.any { it.name == call.name }) {
                    return@chatWithPreparedTools when (val result = communication(call)) {
                        is Outcome.Failure -> error(result)
                        is Outcome.Success -> ToolResult(result.value)
                    }
                }
                if (call.name in mutations) {
                    (beforeMutation(call) as? Outcome.Failure)?.let { return@chatWithPreparedTools error(it) }
                    (authorize() as? Outcome.Failure)?.let { return@chatWithPreparedTools error(it) }
                }
                when (val result = files.run(call.name, call.input)) {
                    is Outcome.Failure -> error(result)
                    is Outcome.Success -> ToolResult(result.value)
                }
            }
        } catch (_: RuntimeException) {
            Outcome.failure(DiagCode.INTERNAL_ERROR, "сбой инструментального API-хода")
        }
        val result: Outcome<ChatReply> = when (reply) {
            is Outcome.Failure -> reply
            is Outcome.Success -> {
                val checked = authorize()
                if (checked is Outcome.Failure) checked
                // END — только ответ модели, не доказательство выполнения или проверки.
                else if (reply.value.stop == StopKind.END) reply
                else Outcome.failure(DiagCode.PROVIDER_REPLY_INVALID, "API-ход закончился без нормального ответа")
            }
        }
        // Без подтверждённой записи исхода не сообщаем успешное завершение.
        when (val saved = journal.settle(identity, (result as? Outcome.Failure)?.errors?.first()?.code)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> result
        }
    }
}

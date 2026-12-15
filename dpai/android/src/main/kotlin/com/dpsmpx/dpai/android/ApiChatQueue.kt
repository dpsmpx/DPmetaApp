package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.providers.ApiChatOptions
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.EntryStatus

/**
 * Правила переходов отложенного API-сообщения. Источники сведений читаются
 * по мере необходимости; отправка, запись истории и публикация очереди
 * остаются под прежней блокировкой ModelsStore.
 */
internal object ApiChatQueue {
    class Environment(
        val policyRevision: () -> String,
        val activeProject: () -> ProjectId?,
        val profiles: () -> List<ApiProfile>,
        val access: () -> ApiChatAccess,
        val workspace: (ProjectId) -> Outcome<ChatProjectFiles>,
    )

    sealed interface Decision {
        data object Ignore : Decision
        data class Hold(val reason: String) : Decision
        data class Send(val options: ApiChatOptions) : Decision
    }

    /** Только точный живой ход может открыть очередь. Никаких запросов модели здесь нет. */
    fun advance(
        pending: ScheduledApiMessage,
        conversation: Conversation?,
        turn: Cancel,
        status: EntryStatus?,
        waitingForPoll: Boolean,
        environment: Environment,
    ): Decision {
        if (pending.after !== turn || pending.problem != null || conversation == null) return Decision.Ignore
        val message = pending.submission
        return when {
            !pending.follows(turn, status) -> Decision.Hold("предыдущий ответ прерван, отклонён или не сохранён")
            waitingForPoll -> Decision.Hold("модель задала вопрос. Отложенное сообщение сохранено")
            environment.policyRevision() != pending.policyRevision -> Decision.Hold("режим ИИ изменился")
            conversation.project != message.project -> Decision.Hold("привязка проекта изменилась")
            pending.access.files && environment.activeProject() != conversation.project -> Decision.Hold("откройте проект этого разговора")
            message.profile.id != conversation.profile || message.profile !in environment.profiles() -> Decision.Hold("API-профиль изменился")
            environment.access() != pending.access -> Decision.Hold("полномочия чата изменились")
            else -> {
                val current = conversation.project?.takeIf { pending.access.files }?.let(environment.workspace)
                when {
                    current is Outcome.Failure -> Decision.Hold(current.errors.first().message)
                    current?.valueOrNull() != pending.workspace -> Decision.Hold("рабочее дерево или профиль контекста изменились")
                    else -> when (val options = ApiChatOptions.select(message.profile, message.model, message.effort)) {
                        is Outcome.Failure -> Decision.Hold(options.errors.first().message)
                        is Outcome.Success -> Decision.Send(options.value)
                    }
                }
            }
        }
    }

    /**
     * Возврат только того же объекта сообщения. Снятие шифротекста и
     * публикация состояния — после успешной записи единого документа истории.
     */
    fun returnToDraft(
        current: ScheduledApiMessage?,
        expected: ScheduledApiMessage,
        persistRemoval: () -> Boolean,
    ): Outcome<ApiChatSubmission> {
        val pending = current?.takeIf { it.submission === expected.submission }
            ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "отложенное сообщение изменилось")
        if (!persistRemoval()) {
            return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "очередь не обновлена. Сообщение осталось на месте")
        }
        return Outcome.success(pending.submission)
    }
}

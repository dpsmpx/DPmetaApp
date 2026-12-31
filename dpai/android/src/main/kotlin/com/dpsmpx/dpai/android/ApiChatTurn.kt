package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.chat.ChatPoll
import com.dpsmpx.dpai.core.chat.PollQuestion
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.providers.AIProvider
import com.dpsmpx.dpai.providers.ApiChatFallback
import com.dpsmpx.dpai.providers.ApiChatOptions
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatMessage
import com.dpsmpx.dpai.providers.ChatReply
import com.dpsmpx.dpai.providers.ChatRequest
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.StopKind

internal data class ApiChatAttempt(val profile: ApiProfile, val options: ApiChatOptions, val provider: AIProvider)

/**
 * Один уже сохранённый ход API-чата. Выполняется в фоновой области владельца:
 * не владеет очередью, документами истории или состоянием экранов.
 */
internal object ApiChatTurn {
    class Environment(
        val clock: Clock,
        val admission: AiAdmission,
        val profiles: () -> List<ApiProfile>,
        val projectFiles: (ProjectId) -> Outcome<ChatProjectFiles>,
        val openProject: (ProjectId, String) -> Outcome<ApiProjectRuntime.Session>,
        val nextAttempt: (Conversation, AiModelRef, String, Cancel, ApiChatSubmission) -> ApiChatAttempt?,
        val handoverText: (ApiChatAttempt, ApiChatAttempt) -> String,
        val createPoll: (Conversation, ApiChatAttempt, PollQuestion) -> ChatPoll,
    )

    class Observers(
        val text: (String) -> Unit = {},
        val tools: (ChatTools?) -> Unit = {},
        val context: (String, String?) -> Unit = { _, _ -> },
        val handover: (String, String?) -> Unit = { _, _ -> },
    )

    data class Result(val entry: ChatEntry, val handover: String?)

    fun execute(
        withUser: Conversation,
        message: ApiChatSubmission,
        initial: ApiChatAttempt,
        access: ApiChatAccess,
        textScope: String?,
        cancel: Cancel,
        pending: ScheduledApiMessage?,
        pollReply: Boolean,
        environment: Environment,
        observers: Observers = Observers(),
    ): Result {
        val conversationId = withUser.id
        val text = message.text
        val image = message.image
        val pdf = message.pdf
        val modelRef = AiModelRef.api(initial.profile, initial.options.model)
        val handoverRevision = message.handoverRevision
        val started = environment.clock.monotonicNanos()
        var measured = ChatTokens()
        val activity = ChatTools.Recorder(environment.clock)
        val decisions = EnvironmentApprovalBroker.Turn()
        val owner = EnvironmentApprovalBroker.chat(conversationId.value)
        val recordUsage: (Long?, Long?) -> Unit = { input, output -> measured += ChatTokens.of(input, output) }
        val sb = StringBuilder()
        val onText: (String) -> Unit = { piece ->
            sb.append(piece)
            observers.text(sb.toString())
        }
        var contextScope: String? = textScope
        var contextSources = emptyMap<String, String?>()
        var contextCommit: String? = null
        var toolsStarted = false
        fun runAttempt(attempt: ApiChatAttempt, expectedRevision: String? = null): Outcome<ChatReply> = runCatching {
            val selectedProvider = attempt.provider
            val choice = attempt.options
            fun authorize(): Outcome<Unit> = when {
                cancel.cancelled -> Outcome.failure(DiagCode.CANCELLED_BY_USER, "ответ прерван")
                expectedRevision != null && environment.admission.snapshot().revision != expectedRevision ->
                    Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "список разрешённых моделей изменён")
                (expectedRevision != null || pollReply) && attempt.profile !in environment.profiles() ->
                    Outcome.failure(DiagCode.STATE_CONFLICT, "профиль запроса изменился")
                pollReply -> environment.admission.check(modelRef)
                else -> message.checkProjectAttachments(environment.projectFiles)
            }
            val ready = authorize()
            if (ready is Outcome.Failure) return@runCatching ready
            val project = withUser.project.takeIf { access.files }
            if (project == null) {
                val history = withUser.context(textScope)
                val request = ChatRequest(choice.model, history, PollQuestion.prompt, attempt.profile.maxOutputTokens,
                    effort = choice.effort, beforeSend = ::authorize, image = image, pdf = pdf,
                    additionalImages = message.additionalImages, additionalPdfs = message.additionalPdfs)
                // Некоторые шаблоны llama.cpp и OpenAI-совместимые модели принимают только user/assistant.
                val compatible = if (attempt.profile.kind == ProviderKind.OPENAI_COMPATIBLE && history.lastOrNull()?.role == ChatRole.USER) {
                    val prompt = ChatMessage(ChatRole.USER, "${PollQuestion.prompt}\n\nUser message:\n$text")
                    request.copy(messages = history.dropLast(1) + prompt, system = null)
                } else request
                selectedProvider.chat(compatible, cancel, onText)
            } else when (val opened = environment.openProject(project, owner)) {
                is Outcome.Failure -> opened
                is Outcome.Success -> {
                    val tools = selectedProvider as? com.dpsmpx.dpai.providers.ToolChat
                    if (tools == null) Outcome.failure(DiagCode.UNSUPPORTED, "провайдер не поддерживает проектные инструменты")
                    else opened.value.use { session ->
                        if (session.chatAccess != access || pending?.workspace?.let(session::matches) == false) {
                            return@use Outcome.failure(DiagCode.STATE_CONFLICT, "проект или профиль контекста изменились")
                        }
                        val visualTokens = ApiChatOptions.estimatedAttachmentTokens(attempt.profile, ChatRequest(choice.model, emptyList(), image = image, pdf = pdf,
                            additionalImages = message.additionalImages, additionalPdfs = message.additionalPdfs))
                        val prepared = when (val r = session.prepare(withUser, text, cancel, visualTokens)) {
                            is Outcome.Failure -> return@use r
                            is Outcome.Success -> r.value
                        }
                        observers.context(session.contextScope, session.evidenceCommit)
                        val answer = tools.chatWithTools(ChatRequest(choice.model, prepared.messages, prepared.system, attempt.profile.maxOutputTokens,
                            effort = choice.effort,
                            inputBudget = com.dpsmpx.dpai.providers.ContextInputBudget(session.contextProfile.maxChars, session.contextProfile.maxTokens),
                            onToolRoundUsage = recordUsage,
                            failedToolRoundLimit = 3,
                            image = image,
                            pdf = pdf,
                            additionalImages = message.additionalImages,
                            additionalPdfs = message.additionalPdfs,
                            continuationScope = "${conversationId.value}:${session.contextScope}",
                            refreshContext = { session.refreshContext(withUser, text, cancel, visualTokens) },
                            beforeSend = { when (val allowed = authorize()) { is Outcome.Failure -> allowed; is Outcome.Success -> session.current() } }),
                            session.tools, cancel, onText) { call ->
                            toolsStarted = true
                            val command = ApiProjectRuntime.isCommand(call)
                            val purpose = if (command) "Выполнение команды в окружении проекта"
                                else session.tools.firstOrNull { it.name == call.name }?.description
                            val observed = activity.begin(call.name, purpose, command)
                            val result = try {
                                EnvironmentApprovalBroker.shared.observe(owner, decisions) { session.run(call, cancel) }
                            } catch (failure: RuntimeException) {
                                activity.finish(observed, ChatToolState.FAILED)
                                throw failure
                            }
                            val state = when {
                                result.isError && cancel.cancelled -> ChatToolState.STOPPED
                                result.isError -> ChatToolState.FAILED
                                else -> ChatToolState.FINISHED
                            }
                            activity.finish(observed, state, result.text.toByteArray(Charsets.UTF_8).size.toLong(), result.exitCode)
                            val summary = activity.snapshot(maxRows = 20)
                            observers.tools(summary)
                            result
                        }
                        // Ошибку провайдера и отмену нельзя подменять итоговой сверкой проекта.
                        if (answer is Outcome.Failure) return@use answer
                        (session.finishContext() as? Outcome.Failure)?.let { return@use it }
                        contextScope = session.evidenceScope
                        contextSources = session.evidenceSources
                        contextCommit = session.evidenceCommit
                        answer.map { reply ->
                            if (contextScope == session.contextScope && !cancel.cancelled) reply else reply.copy(deepSeekTurn = null)
                        }
                    }
                }
            }
        }.getOrElse { e -> Outcome.failure(DiagCode.INTERNAL_ERROR, "сбой: ${e.javaClass.simpleName}", attempt.profile.kind.key) }
        val first = runAttempt(initial, pending?.policyRevision)
        val next = if (handoverRevision != null && first is Outcome.Failure &&
            ApiChatFallback.canRetry(first, sb.isNotEmpty(), toolsStarted)) {
            environment.nextAttempt(withUser, modelRef, handoverRevision, cancel, message)
        } else null
        var handover: String? = null
        val r = if (next == null) first else {
            handover = environment.handoverText(initial, next)
            observers.handover(next.options.model, handover)
            runAttempt(next, handoverRevision)
        }
        val origin = next ?: initial
        val answerModel = origin.options.model
        val elapsed = ((environment.clock.monotonicNanos() - started) / 1_000_000).coerceAtLeast(0)
        val entry = when (r) {
            is Outcome.Success -> {
                val response = ApiChatTurnResult.reply(answerModel, r.value).copy(contextScope = contextScope, contextSources = contextSources,
                    contextCommit = contextCommit, deepSeekTurn = r.value.deepSeekTurn)
                val poll = if (!cancel.cancelled && r.value.stop == StopKind.END) PollQuestion.extract(response.text) else null
                if (poll == null) response else response.copy(text = poll.first,
                    poll = environment.createPoll(withUser, origin, poll.second))
            }
            is Outcome.Failure -> ApiChatTurnResult.failure(answerModel, sb.toString(), r, cancel.cancelled)
        }.let { e ->
            val tokens = when {
                measured.empty -> ChatTokens.of(e.inputTokens, e.outputTokens)
                r is Outcome.Failure -> measured.copy(incomplete = true)
                else -> measured
            }
            val tools = if (withUser.project != null) activity.projectSummary() else activity.snapshot()
            e.copy(work = ChatWork(tokens, elapsed, tools), decisions = decisions.snapshot())
        }
        return Result(entry, handover)
    }
}

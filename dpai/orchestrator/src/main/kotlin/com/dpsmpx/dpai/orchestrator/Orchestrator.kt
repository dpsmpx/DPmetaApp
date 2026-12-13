package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AccountEvent
import com.dpsmpx.dpai.accounts.Accounts
import com.dpsmpx.dpai.accounts.AccountsState
import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.automation.AutomationTrigger
import com.dpsmpx.dpai.contexts.ContextAssembler
import com.dpsmpx.dpai.contexts.AgentEvidenceKind
import com.dpsmpx.dpai.contexts.AgentMessage
import com.dpsmpx.dpai.contexts.AgentMessageStatus
import com.dpsmpx.dpai.contexts.AgentMessageType
import com.dpsmpx.dpai.contexts.ArchitectureDecision
import com.dpsmpx.dpai.contexts.agentMessageSource
import com.dpsmpx.dpai.contexts.ContextPolicy
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.SourceLevel
import com.dpsmpx.dpai.orchestrator.efficiency.BudgetMode
import com.dpsmpx.dpai.orchestrator.efficiency.Continuation
import com.dpsmpx.dpai.orchestrator.efficiency.ContinuationPlan
import com.dpsmpx.dpai.orchestrator.efficiency.EfficiencyPolicy
import com.dpsmpx.dpai.orchestrator.efficiency.ModelRouter
import com.dpsmpx.dpai.orchestrator.efficiency.WorkingSet
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.security.Sensitivity
import com.dpsmpx.dpai.sessions.PromptFacts
import com.dpsmpx.dpai.sessions.PromptMode
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.tasks.TaskPolicy
import com.dpsmpx.dpai.tasks.FindingSeverity
import com.dpsmpx.dpai.tasks.ReviewRecord
import com.dpsmpx.dpai.tasks.ReviewRole
import com.dpsmpx.dpai.tasks.ReviewVerdict
import com.dpsmpx.dpai.tasks.TaskRecord
import com.dpsmpx.dpai.orchestrator.review.Review
import com.dpsmpx.dpai.verification.VerificationReport
import com.dpsmpx.dpai.contexts.ContextBundle
import com.dpsmpx.dpai.contexts.ContextSource
import com.dpsmpx.dpai.contexts.Handoff
import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.contexts.Handoffs
import com.dpsmpx.dpai.contexts.PromptRenderer
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.events.EventEnvelope
import com.dpsmpx.dpai.core.events.EventType
import com.dpsmpx.dpai.core.events.StreamRef
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.ApprovalId
import com.dpsmpx.dpai.core.ids.ContextId
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.ids.WorktreeId
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.withDiagnostics
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.execution.claude.ClaudeCodeCli
import com.dpsmpx.dpai.execution.claude.ClaudeRequest
import com.dpsmpx.dpai.execution.claude.ClaudeRunner
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.git.OverlapPolicy
import com.dpsmpx.dpai.git.OverlapVerdict
import com.dpsmpx.dpai.git.WorktreeEvent
import com.dpsmpx.dpai.git.Worktrees
import com.dpsmpx.dpai.git.WorktreesState
import com.dpsmpx.dpai.monitoring.Dashboard
import com.dpsmpx.dpai.monitoring.DashboardView
import com.dpsmpx.dpai.notifications.DeepLink
import com.dpsmpx.dpai.notifications.NotificationCategory
import com.dpsmpx.dpai.notifications.NotificationDecision
import com.dpsmpx.dpai.notifications.NotificationEngine
import com.dpsmpx.dpai.notifications.NotificationRequest
import com.dpsmpx.dpai.orchestrator.accounts.AccountNotifications
import com.dpsmpx.dpai.orchestrator.accounts.accountEnvelopes
import com.dpsmpx.dpai.orchestrator.git.GitService
import com.dpsmpx.dpai.orchestrator.sessions.sessionEnvelopes
import com.dpsmpx.dpai.orchestrator.tasks.taskEnvelopes
import com.dpsmpx.dpai.orchestrator.tasks.TaskPlanRecord
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import com.dpsmpx.dpai.orchestrator.verification.CompletionFlow
import com.dpsmpx.dpai.security.Proposal
import com.dpsmpx.dpai.sessions.AccountFact
import com.dpsmpx.dpai.orchestrator.accounts.AccountsProjection
import com.dpsmpx.dpai.orchestrator.recovery.OrphanScan
import com.dpsmpx.dpai.orchestrator.recovery.Reconciler
import com.dpsmpx.dpai.orchestrator.recovery.Resolution
import com.dpsmpx.dpai.orchestrator.sessions.SessionsProjection
import com.dpsmpx.dpai.orchestrator.tasks.TasksProjection
import com.dpsmpx.dpai.orchestrator.git.WorktreesProjection
import com.dpsmpx.dpai.orchestrator.git.worktreeEnvelopes
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.contexts.ContextCodec
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.document.StoredDocument
import com.dpsmpx.dpai.storage.snapshot.Projection
import com.dpsmpx.dpai.storage.snapshot.SnapshotStore
import com.dpsmpx.dpai.storage.snapshot.StateRecovery
import com.dpsmpx.dpai.sessions.SessionDriver
import com.dpsmpx.dpai.sessions.SessionEvent
import com.dpsmpx.dpai.sessions.Sessions
import com.dpsmpx.dpai.sessions.SessionsState
import com.dpsmpx.dpai.storage.journal.EventJournal
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.tasks.TaskEvent
import com.dpsmpx.dpai.tasks.Tasks
import com.dpsmpx.dpai.tasks.TasksState
import com.dpsmpx.dpai.verification.VerificationProfile
import com.dpsmpx.dpai.verification.Verifier
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.core.ids.RequestId
import com.dpsmpx.dpai.core.hashing.ContentHash
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.operation.Actor
import com.dpsmpx.dpai.core.operation.ActorKind
import com.dpsmpx.dpai.core.operation.OperationResult
import com.dpsmpx.dpai.core.operation.Provenance
import com.dpsmpx.dpai.notifications.AnswerCheck
import com.dpsmpx.dpai.notifications.OptionRole
import com.dpsmpx.dpai.notifications.RequestAction
import com.dpsmpx.dpai.notifications.RequestAnswer
import com.dpsmpx.dpai.notifications.RequestEvent
import com.dpsmpx.dpai.notifications.RequestKind
import com.dpsmpx.dpai.notifications.RequestNotifications
import com.dpsmpx.dpai.notifications.RequestOption
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpai.notifications.UserRequests
import com.dpsmpx.dpai.notifications.UserRequestsState
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.orchestrator.commands.CommandInbox
import com.dpsmpx.dpai.orchestrator.commands.TaskCommand
import com.dpsmpx.dpai.orchestrator.commands.OperationRecord
import com.dpsmpx.dpai.orchestrator.commands.OperationsProjection
import com.dpsmpx.dpai.orchestrator.commands.OperationsState
import com.dpsmpx.dpai.orchestrator.commands.operationEnvelopes
import com.dpsmpx.dpai.orchestrator.commands.executorSwitchEnvelope
import com.dpsmpx.dpai.orchestrator.commands.sessionLimitEnvelope
import com.dpsmpx.dpai.orchestrator.commands.targetEnabledEnvelope
import com.dpsmpx.dpai.orchestrator.requests.RequestPurpose
import com.dpsmpx.dpai.orchestrator.requests.UserRequestsProjection
import com.dpsmpx.dpai.orchestrator.requests.requestEnvelopes
import java.math.BigDecimal
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** Target для планировщика: его возможности (ТЗ, §51) и предел одновременных сессий. */
/** Target контура; [label] — его подпись для человека (в уведомлениях и причинах вместо id). */
data class TargetSlot(val id: ExecutionTargetId, val capabilities: Set<String>, val maxSessions: Int = 4, val label: String? = null)

/**
 * Проект под оркестратором: репозиторий (необязателен), каталог рабочих
 * деревьев, профиль проверки, ветка интеграции — слияние в неё
 * чувствительно и ждёт одобрения (ТЗ, §68).
 */
data class ProjectConfig(
    val project: ProjectId,
    val repository: Repository?,
    val worktreeRoot: String?,
    val profile: VerificationProfile?,
    val level: VerifyLevel = VerifyLevel.NORMAL,
    val integrationBranch: String? = "main",
    val sources: (TaskId) -> List<ContextSource> = { emptyList() },
    /** Деревья — на другом target, чем ход Claude: ход работает с ними по MCP (D-50). `null` — на том же target. */
    val remote: RemoteWorkspace? = null,
    val contextProfile: () -> Outcome<com.dpsmpx.dpai.contexts.ContextProfile> = { Outcome.success(com.dpsmpx.dpai.contexts.ContextProfile()) },
    val contextSources: (com.dpsmpx.dpai.tasks.TaskRecord, String?) -> Outcome<List<ContextSource>> = { _, _ -> Outcome.success(emptyList()) },
    val chatArtifactRevision: ((TaskId, com.dpsmpx.dpai.git.Worktree, ContextProfile) -> String)? = null,
    /** Место файлов API-задачи может работать без CLI-аккаунта. */
    val apiTarget: TargetSlot? = null,
    val economy: com.dpsmpx.dpai.tasks.TaskEconomy = com.dpsmpx.dpai.tasks.TaskEconomy.DEFAULT,
    val chatFileReferences: ((TaskId, com.dpsmpx.dpai.git.Worktree, ContextProfile, com.dpsmpx.dpai.contexts.CliFileBinding) -> Outcome<Unit>)? = null,
)

/**
 * Полуавтономный контур (ТЗ, §19, §28, §139, Phase 14; `docs/ARCHITECTURE.md`,
 * §3.1): такт [tick] продвигает очередь, назначает готовые задачи на слоты
 * и targets, запускает сессии с контекстом, опрашивает их и разбирает
 * исходы:
 *
 * - ход завершён → проверка (D-23) → коммит → `DONE` → запрос одобрения
 *   на слияние в ветку интеграции;
 * - ход прерван (предел, тайм-аут, предел ходов) → handoff → задача снова
 *   `READY` → продолжение той же сессии провайдера в новой сессии;
 * - ход упал → повтор по классу причины (D-05), петли останавливаются;
 * - нужен вход пользователя → `BLOCKED` и уведомление.
 *
 * Каждое изменение — событие в журнале (D-12, D-24). Решения
 * детерминированы при одинаковом входе (D-22).
 */
class Orchestrator(
    private val clock: Clock,
    private val ids: IdGenerator,
    private val random: RandomSource,
    private val journal: EventJournal,
    private val runner: ClaudeRunner,
    private val config: ProjectConfig,
    private val targets: List<TargetSlot>,
    private val git: GitService?,
    private val verifier: Verifier,
    initialAccounts: AccountsState = AccountsState.EMPTY,
    /**
     * Снимки проекций (D-37): после перезапуска состояние — из снимка и
     * хвоста журнала, а не из всей истории. `null` — без снимков.
     */
    private val snapshots: SnapshotStore? = null,
    private val snapshotEvery: Long = 20_000,
    /**
     * Документы задач: последняя версия контекста и последний handoff
     * (`dpai.context`, `dpai.handoff`) — чтобы продолжение после перезапуска
     * шло с тем же контекстом и следующим действием. `null` — только в памяти.
     */
    private val documents: DocumentStore? = null,
    /** Слой экономии контекста и токенов (D-40); [EfficiencyPolicy.LEGACY] — как до него. */
    private val efficiency: EfficiencyPolicy = EfficiencyPolicy.DEFAULT,
    /** Срок запроса человеку (D-44): не ответили — `EXPIRED`, предмет остаётся видным на экране. */
    val requestTtl: Duration = 24.hours,
    /**
     * Записанные в журнал события — наружу, после записи (D-43: строки
     * журнала приложения через `EventLog`). Сбой получателя контур не
     * останавливает.
     */
    private val onEvents: (List<EventEnvelope>) -> Unit = {},
    /** Новая проблема контура — наружу (D-43: строка журнала приложения с причинами); сбой получателя контур не трогает. */
    private val onProblem: (Diagnostic) -> Unit = {},
    private val externalPause: () -> Boolean = { false },
    /** Сессии соседних контуров на общих target (D-179): места делятся между проектами. */
    private val neighbours: NeighbourLoad = NeighbourLoad.NONE,
    private val automationGate: com.dpsmpx.dpai.automation.AutomationGate = com.dpsmpx.dpai.automation.AutomationGate.NONE,
    private val aiAdmission: AiAdmission = AiAdmission.global,
) {
    private val recorder = EventRecorder(ids, clock)

    /** Занято на [target]: свои незавершённые сессии и соседей (D-179). */
    private fun activeOn(target: ExecutionTargetId): Int = sessions.sessions.values.count { !it.terminal && it.target == target } + neighbours.sessions(target)

    /** Занято всего: свои незавершённые сессии и соседей — для предела контура (D-42, п. 6; D-179). */
    private fun activeTotal(): Int = sessions.sessions.values.count { !it.terminal } + neighbours.total()
    private var lastSnapshotAt = 0L
    private val accountsLogic = Accounts()
    private val sessionsLogic = Sessions()
    private val tasksLogic = Tasks()
    private val driver = SessionDriver(sessionsLogic, runner, clock)
    private val completion = CompletionFlow(tasksLogic, verifier, git, clock)
    private val router = ModelRouter(efficiency.routing)
    val handoffs = Handoffs()
    private val overlap = OverlapPolicy()
    val notifications = NotificationEngine()
    /**
     * Решения об уведомлениях — последние [POSTED_KEEP]: раньше список рос
     * с каждым уведомлением без предела (гистограммы кучи `EnduranceTest`,
     * 18 октября 2026), а оболочка читала его из своего потока без замка.
     * Новое оболочка берёт по сквозному номеру ([postedSince]).
     */
    private val postedLog = RecentLog<NotificationDecision>(POSTED_KEEP)

    /** Сколько решений было всего — сквозной номер следующего. */
    val postedTotal: Long get() = postedLog.total

    /** Последние решения (копия): для проверок и экрана. */
    val posted: List<NotificationDecision> get() = postedLog.toList()

    /**
     * Решения после сквозного номера [seen] и новый номер. Отставшая
     * оболочка (больше [POSTED_KEEP] за раз) получает последние — старые
     * уведомления к тому времени уже неактуальны.
     */
    fun postedSince(seen: Long): Pair<List<NotificationDecision>, Long> = postedLog.since(seen)

    private fun post(d: NotificationDecision) = postedLog.add(d)

    var accounts: AccountsState = initialAccounts
        private set
    var sessions: SessionsState = SessionsState.EMPTY
        private set
    var tasks: TasksState = TasksState.EMPTY
        private set
    var worktrees: WorktreesState = WorktreesState.EMPTY
        private set
    private val treeOf = HashMap<TaskId, WorktreeId>()
    private val communication = TaskCommunication(config.project, journal)
    private val contextOf = HashMap<TaskId, ContextBundle>()
    /** Выжимка проваленной проверки задачи — источник `TOOL` следующей попытки (D-40); восстанавливается из версии контекста. */
    private val toolOf = HashMap<TaskId, ContextSource>()

    /** Ответ по схеме последнего хода сессии ревью (D-73) — до её реакции на конец хода. */
    private val reviewOutput = HashMap<SessionId, com.dpsmpx.dpai.core.serialization.JsonValue?>()
    /** Флаги, которых не знает Claude Code target (D-40): следующие ходы идут без них. */
    private val unsupportedFlags = HashMap<ExecutionTargetId, MutableSet<String>>()

    /** Рабочий набор задачи: файлы её сессий и итог хода — для handoff свежей сессии (D-41); только в памяти. */
    private val workingOf = HashMap<TaskId, WorkingSet>()

    /** Версия контекста, ушедшая в последний ход задачи, — основа разницы при `--resume` (D-40). */
    private val sentOf = HashMap<TaskId, ContextBundle>()
    /** Ожидающие и выполненные слияния — из журнала (`MergesProjection`). */
    var mergesState: MergesState = MergesState.EMPTY
        private set

    /** Слитые задачи по порядку. */
    val merged: List<TaskId> get() = mergesState.merged.keys.toList()

    /** Одобрение каждого слияния — запись для инварианта «разрушительное — с одобрением» (ТЗ, §118). */
    val mergeApprovals: Map<TaskId, ApprovalId> get() = mergesState.merged

    /**
     * Последние [KEPT_PROBLEMS] отказов контура — для самодиагностики экрана.
     * Каждый сразу уходит в `onProblem` (журнал приложения, D-43), поэтому
     * старые отбрасываются: при недоступном target отказы шли каждый такт, и
     * список рос без предела (ревью 8 октября 2026, A-33, A-83).
     */
    val problems: MutableList<Diagnostic> = object : ArrayList<Diagnostic>() {
        private fun trim() {
            if (size > KEPT_PROBLEMS) removeRange(0, size - KEPT_PROBLEMS)
        }

        private fun tell(d: Diagnostic) {
            try {
                onProblem(d)
            } catch (_: Exception) {
                // Журнал приложения — наблюдение: его сбой контур не останавливает (D-43).
            }
        }

        override fun add(element: Diagnostic): Boolean = super.add(element).also {
            trim()
            tell(element)
        }

        override fun addAll(elements: Collection<Diagnostic>): Boolean = super.addAll(elements).also {
            trim()
            elements.forEach(::tell)
        }
    }

    /** Запросы человеку (D-44) — из журнала. */
    var requests: UserRequestsState = UserRequestsState.EMPTY
        private set

    /** Настройки контура от человека (D-42, п. 5, 6): выключенные targets, общий предел сессий — из журнала. */
    var control: com.dpsmpx.dpai.orchestrator.commands.ControlState = com.dpsmpx.dpai.orchestrator.commands.ControlState.EMPTY
        private set

    /** Исполненные команды с ключами идемпотентности (D-42) — из журнала. */
    var operations: OperationsState = OperationsState.EMPTY
        private set

    /** Очередь команд (D-42, п. 1): кладёт любой поток, исполняет поток такта ([runCommands]). */
    val inbox = CommandInbox()

    /** Принятые и не исполненные команды (D-94) — из журнала; меняется только под [acceptLock]. */
    var accepted: com.dpsmpx.dpai.orchestrator.commands.AcceptedState = com.dpsmpx.dpai.orchestrator.commands.AcceptedState.EMPTY
        private set

    /**
     * Приём команды ([accept]) идёт из чужого потока, а снимок и отметка
     * исполнения — из потока такта: замок держит их порознь, чтобы снимок не
     * лёг между номером события в потоке и его записью (D-94).
     */
    private val acceptLock = Any()

    // Хранилища документов задач — выше `init`: его `loadTaskDocuments` пишет в них при перезапуске, а свойство,
    // объявленное ниже `init`, в этот миг ещё null (NullPointerException на устройстве, 11 октября 2026).

    /** Итоги ходов задач в памяти — до завершения задачи; дальше — из документа. Читает и поток экрана. */
    private val messagesOf = java.util.concurrent.ConcurrentHashMap<TaskId, List<TurnMessage>>()

    /** Ленты чата задач в памяти (D-59); дальше — из документа `chat`. Читает и поток экрана. */
    private val chatOf = java.util.concurrent.ConcurrentHashMap<TaskId, List<ChatEntry>>()

    /** Сообщения в сессию, ждущие конца хода (D-60); дальше — из документа `queued`. */
    private val queuedOf = java.util.concurrent.ConcurrentHashMap<TaskId, List<QueuedMessage>>()
    // Недоступная очередь — не пустая: не доставляем и не заменяем её до сверки.
    private val unavailableQueues = java.util.concurrent.ConcurrentHashMap<TaskId, String>()
    private val queueRecoveryReviews = java.util.concurrent.ConcurrentHashMap<TaskId, QueueRecoveryReview>()

    /** Фоновые команды прошлых сессий задач (D-66); дальше — из документа `background`. */
    private val backgroundOf = java.util.concurrent.ConcurrentHashMap<TaskId, List<BackgroundJob>>()

    /** Слот следующего хода по выбору человека (D-66); дальше — из документа `pin`. */
    private val pinOf = java.util.concurrent.ConcurrentHashMap<TaskId, ExecutionTargetId>()

    init {
        // Перезапуск (ТЗ, §54; D-24): состояние — из журнала. [initialAccounts] —
        // исходное состояние до журнала (его регистрация в журнал не пишется),
        // поэтому события аккаунтов проигрываются поверх него, а не поверх пустого.
        if (journal.position > 0) {
            accounts = restore(AccountsProjection, initialAccounts)
            sessions = restore(SessionsProjection, SessionsState.EMPTY)
            tasks = restore(TasksProjection, TasksState.EMPTY)
            worktrees = restore(WorktreesProjection, WorktreesState.EMPTY)
            recorder.resumeFromLast(restore(StreamsProjection, emptyMap()))
            mergesState = restore(MergesProjection, MergesState.EMPTY)
            requests = restore(UserRequestsProjection, UserRequestsState.EMPTY)
            operations = restore(OperationsProjection, OperationsState.EMPTY)
            accepted = restore(com.dpsmpx.dpai.orchestrator.commands.AcceptedProjection, com.dpsmpx.dpai.orchestrator.commands.AcceptedState.EMPTY)
            control = restore(com.dpsmpx.dpai.orchestrator.commands.ControlProjection, com.dpsmpx.dpai.orchestrator.commands.ControlState.EMPTY)
            lastSnapshotAt = journal.position
            // Дерево задачи узнаётся по её ветке (`prepareWorktree`): владельцы и пути — из журнала.
            for (w in worktrees.worktrees.values.filter { !it.removed }) {
                w.branch.removePrefix(TASK_BRANCH).takeIf { it != w.branch }?.let { IdKinds.TASK.parse(it).valueOrNull() }?.let { treeOf[it] = w.id }
            }
        }
        documents?.let(::loadTaskDocuments)
        config.repository?.let { repo -> commitWorktrees(Worktrees.register(worktrees, repo, clock.now()).valueOrNull().orEmpty()) }
        // Принятые до перезапуска и не исполненные команды (D-94) — снова в очередь, по порядку приёма.
        for (a in accepted.pending.values) {
            when (val parsed = com.dpsmpx.dpai.orchestrator.control.CommandCodec.decode(a.command, a.by)) {
                is Outcome.Success -> inbox.submit(parsed.value.command, a.id)
                is Outcome.Failure -> {
                    problems += Diagnostic.of(DiagCode.STORAGE_CORRUPTED, "принятая команда ${a.id} не читается — не исполнена", causes = parsed.errors)
                    settleAccepted(a.id, "UNREADABLE")
                }
            }
        }
    }

    /** Ключ документа задачи: id в нижнем регистре — ключи документов строчные. */
    private fun docKey(kind: String, task: TaskId) = "$kind-${task.value.lowercase()}"

    /**
     * Документ задачи с находками чтения (D-87). «Основная версия испорчена или
     * недописана — прочитана прежняя» (`STORAGE_RECOVERED_LKG`) — это откат
     * последней правки слота, проекта, контекста или handoff; раньше такое
     * предупреждение терялось в `.valueOrNull()`, и человек не узнавал о потере.
     */
    private fun storedDocument(store: DocumentStore, key: String): StoredDocument? =
        when (val read = store.read(key)) {
            is Outcome.Success -> {
                problems += read.warnings
                read.value
            }
            is Outcome.Failure -> {
                problems += read.errors
                null
            }
        }

    /** Контексты и handoff незавершённых задач — из документов (после перезапуска). */
    private fun loadTaskDocuments(store: DocumentStore) {
        // Очереди сообщений (D-60) — и у завершённых задач: сообщение их продолжит.
        for (t in tasks.tasks.values.filter { !it.archived }) {
            when (val queue = readQueued(store, t.id)) {
                is Outcome.Success -> {
                    problems += queue.warnings
                    if (queue.value.isNotEmpty()) queuedOf[t.id] = queue.value
                }
                is Outcome.Failure -> markQueueUnavailable(t.id, queue)
            }
        }
        for (t in tasks.tasks.values.filter { !it.terminal }) {
            storedDocument(store, docKey("context", t.id))?.let { d ->
                when (val c = ContextCodec.readContext(d.content, t.id, config.project)) {
                    is Outcome.Success -> {
                        contextOf[t.id] = c.value
                        c.value.sources.firstOrNull { it.key == VERIFICATION_SOURCE || it.key == REVIEW_SOURCE }?.let { s ->
                            toolOf[t.id] = ContextSource(s.key, s.level, config.project, s.sensitivity, s.origin, s.content)
                        }
                    }
                    is Outcome.Failure -> problems += Diagnostic.of(DiagCode.STORAGE_CORRUPTED, "контекст задачи ${t.id} не читается", causes = c.errors)
                }
            }
            storedDocument(store, docKey("handoff", t.id))?.let { d ->
                when (val h = ContextCodec.readHandoff(d.content, t.id, config.project)) {
                    is Outcome.Success -> problems += handoffs.create(h.value).errors
                    is Outcome.Failure -> problems += Diagnostic.of(DiagCode.STORAGE_CORRUPTED, "handoff задачи ${t.id} не читается", causes = h.errors)
                }
            }
        }
    }

    /**
     * Прежний контекст задачи из её документа — когда в памяти его нет: задача
     * была завершена и открыта снова явной операцией (`commitTasks`) или
     * приложение перезапускалось. Так у повтора — новая версия того же
     * контекста, а не новый контекст (`docs/CONTEXT_MODEL.md`).
     */
    private fun storedContext(task: TaskId, report: Boolean = true): ContextBundle? {
        val d = documents?.let { store ->
            when (val read = store.read(docKey("context", task))) {
                is Outcome.Success -> {
                    if (report) problems += read.warnings
                    read.value
                }
                is Outcome.Failure -> null.also { if (report) problems += read.errors }
            }
        } ?: return null
        return when (val c = ContextCodec.readContext(d.content, task, config.project)) {
            is Outcome.Success -> c.value
            is Outcome.Failure -> null.also {
                if (report) problems += Diagnostic.of(DiagCode.STORAGE_CORRUPTED, "контекст задачи $task не читается", causes = c.errors)
            }
        }
    }

    /** Свидетельство проверки объединения — для просмотра, не замена TASK_MERGED. */
    fun integrationCheck(task: TaskId): Outcome<com.dpsmpx.dpai.core.serialization.JsonObject?> {
        if (task !in tasks.tasks) return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "задача не найдена")
        val store = documents ?: return Outcome.success(null)
        return when (val r = store.read(docKey("integration", task))) {
            is Outcome.Failure -> r
            is Outcome.Success -> {
                val value = r.value?.content ?: return Outcome.success(null)
                com.dpsmpx.dpai.orchestrator.git.PlanIntegration.readEvidence(value, config.project, task)
                    .withDiagnostics(r.diagnostics)
            }
        }
    }

    /** Документ задачи — до события, которое на него опирается. */
    private fun saveTaskDocument(kind: String, task: TaskId, json: com.dpsmpx.dpai.core.serialization.JsonObject): Outcome<Unit> {
        val r = documents?.write(docKey(kind, task), json)
        if (r is Outcome.Failure) {
            problems += Diagnostic.of(DiagCode.STORAGE_IO_FAILED, "документ $kind задачи $task не записан", causes = r.errors)
            return r
        }
        return Outcome.success(Unit)
    }

    /**
     * Проекция из снимка и хвоста журнала, а без снимка — из всей истории потоком (D-37).
     * Снимок, который не сошёлся с журналом (`SNAPSHOT_INVALID`), — не тишина (D-87):
     * состояние пересчитано заново, и об этом стоит знать, если пересчёт окажется дорогим.
     */
    private fun <S> restore(p: Projection<S>, initial: S): S {
        val snapshots = this.snapshots ?: return StateRecovery(p).replayAll(journal, initial)
        return when (val recovered = StateRecovery(p).recover(journal, snapshots, initial)) {
            is Outcome.Success -> {
                problems += recovered.warnings
                recovered.value.state
            }
            is Outcome.Failure -> {
                problems += recovered.errors
                StateRecovery(p).replayAll(journal, initial)
            }
        }
    }

    /**
     * Снимки всех проекций, если с прошлого прошло [snapshotEvery] записей.
     * Зовётся между шагами, когда память совпадает с журналом (пачек нет).
     */
    private fun maybeSnapshot(): Unit = synchronized(acceptLock) {
        val store = snapshots ?: return
        if (pending != null || journal.position - lastSnapshotAt < snapshotEvery) return
        fun <S> save(p: Projection<S>, state: S) {
            val r = store.save(StateRecovery(p).snapshotOf(journal, state))
            if (r is Outcome.Failure) problems += Diagnostic.of(DiagCode.STORAGE_IO_FAILED, "снимок ${p.name} не записан", causes = r.errors)
        }
        save(AccountsProjection, accounts)
        save(SessionsProjection, sessions)
        save(TasksProjection, tasks)
        save(WorktreesProjection, worktrees)
        save(StreamsProjection, recorder.lastSequences())
        save(MergesProjection, mergesState)
        save(UserRequestsProjection, requests)
        save(OperationsProjection, operations)
        save(com.dpsmpx.dpai.orchestrator.commands.AcceptedProjection, accepted)
        save(com.dpsmpx.dpai.orchestrator.commands.ControlProjection, control)
        lastSnapshotAt = journal.position
    }

    // ---- журнал ----

    /** Конверты, ждущие записи внутри [batch]; вне пачки — `null`, запись сразу. */
    private var pending: MutableList<EventEnvelope>? = null

    /** Пачка событий одного шага — одна групповая запись: один fsync (этап 17, `docs/PERFORMANCE.md`). */
    private fun write(envs: List<EventEnvelope>) {
        if (envs.isEmpty()) return
        pending?.let { it += envs; return }
        val r = journal.appendAll(envs)
        check(r.isSuccess) { "журнал не принял пачку: ${r.diagnostics}" }
        try {
            onEvents(envs)
        } catch (_: Exception) {
            // Журнал приложения — наблюдение, а не состояние: его сбой контур не останавливает (D-43).
        }
    }

    fun agentMessages(task: TaskId, before: Long? = null): Outcome<List<AgentMessage>> {
        if (task !in tasks.tasks) return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "задача не найдена в этом проекте")
        return communication.page(task, sessions.sessions.values.toList(), requests.requests.values.toList(), before)
    }

    fun agentContext(task: TaskId, role: String = "NEXT", maxChars: Int = 8_000): ContextSource? {
        if (task !in tasks.tasks) return null
        val own = sessions.forTask(task)
        val inquiries = requests.requests.values.filter { it.task == task }
        // Первая сессия без решений и предварительных шагов не перечитывает общий журнал.
        if (own.none { it.terminal } && inquiries.isEmpty() && tasks.tasks[task]?.verification == null) return null
        val messages = when (val history = communication.page(task, own, inquiries, limit = 16, usefulOnly = true)) {
            is Outcome.Failure -> { problems += history.errors; return null }
            is Outcome.Success -> history.value
        }
        val profile = config.contextProfile().valueOrNull() ?: return null
        return agentMessageSource(config.project, communication.packet(task, messages, maxChars.coerceIn(0, 12_000), "role:$role", profile))
    }

    fun agentDelivery(session: SessionId, packet: String?, confirmed: Boolean = false) {
        val owner = sessions.sessions[session] ?: return
        if (packet == null || owner.terminal || journal.isBroken) return
        val list = com.dpsmpx.dpai.core.serialization.JsonParser().parse(packet).valueOrNull() as? JsonArray ?: return
        val hints = list.items.mapNotNull { AgentMessage.read(it).valueOrNull() }
        if (hints.size != list.items.size || hints.isEmpty() || hints.size > 10 ||
            agentMessageSource(config.project, hints) == null || hints.any { it.task != owner.task }) return
        val links = hints.mapNotNull { TaskCommunication.ref(AgentEvidenceKind.JOURNAL, it.id.value) }
        val data = JsonObject.of("turn" to JsonNumber.of(if (owner.apiModel != null) 1 else owner.turn + 1))
        recordAgentMessage(owner.task, AgentMessageFields(AgentMessageType.DELIVERY,
            if (confirmed) AgentMessageStatus.COMPLETED else AgentMessageStatus.QUEUED,
            sender = if (confirmed) session.value else "orchestrator", recipient = if (confirmed) "orchestrator" else session.value,
            data = data, evidence = links))
    }

    fun requestAgentContext(session: SessionId, reason: String, evidence: String? = null): Outcome<JsonObject> {
        val s = sessions.sessions[session]
        if (s == null || s.apiModel == null || s.review != null || s.state != SessionState.RUNNING)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "контекст может запросить только действующая API-сессия задачи")
        val why = TaskCommunication.clean(reason, 400)
        if (why.isBlank()) return Outcome.failure(DiagCode.VALUE_INVALID, "укажите, зачем нужен контекст")
        if (evidence != null && IdKinds.EVENT.parse(evidence).valueOrNull() == null && !TaskCommit.HASH.matches(evidence))
            return Outcome.failure(DiagCode.VALUE_INVALID, "нужен идентификатор события или точный хеш")
        val page = when (val history = communication.page(s.task, listOf(s) + sessions.forTask(s.task).filter { it.id != session },
            requests.requests.values.filter { it.task == s.task }, limit = 16, usefulOnly = true, evidence = evidence)) {
            is Outcome.Failure -> return history
            is Outcome.Success -> history.value
        }
        val role = tasks.tasks[s.task]?.policy?.apiRole?.name ?: "NEXT"
        val profile = when (val loaded = config.contextProfile()) {
            is Outcome.Failure -> return loaded
            is Outcome.Success -> loaded.value
        }
        val selected = communication.packet(s.task, page, minOf(8_000, profile.maxChars), "role:$role", profile)
        if (evidence != null && selected.isEmpty())
            return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "доказательство недоступно в контексте этой задачи")
        val data = JsonObject.of("reason" to JsonString(why), "requested" to (evidence?.let(::JsonString) ?: JsonNull),
            "messages" to JsonArray(selected.map { JsonString(it.id.value) }))
        val duplicate = communication.page(s.task, emptyList(), emptyList(), limit = 1,
            sameRequest = Triple(AgentMessageType.CONTEXT_REQUEST, session.value, data))
        if (duplicate is Outcome.Failure) return duplicate
        if (duplicate.valueOrNull().isNullOrEmpty())
            recordAgentMessage(s.task, AgentMessageFields(AgentMessageType.CONTEXT_REQUEST, AgentMessageStatus.REPORTED,
                sender = session.value, recipient = "orchestrator", origin = Origin.MODEL, data = data))
        return Outcome.success(JsonObject.of("messages" to JsonArray(selected.map(AgentMessage::json))))
    }

    fun reportAgentResult(session: SessionId, requirements: List<String>, remaining: List<String>,
        decisions: List<String>): Outcome<Unit> {
        val s = sessions.sessions[session]
        if (s == null || s.apiModel == null || s.review != null || s.state != SessionState.RUNNING)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "итог может передать только действующая API-сессия задачи")
        val groups = listOf(requirements, remaining, decisions)
        if (groups.all { it.isEmpty() } || groups.any { list -> list.size > 12 || list.any { it.isBlank() || it.length > 300 } })
            return Outcome.failure(DiagCode.VALUE_INVALID, "нужен содержательный итог, до 12 коротких строк в каждом поле")
        fun lines(list: List<String>) = JsonArray(list.map { JsonString(TaskCommunication.clean(it, 300)) })
        val data = JsonObject.of("requirements" to lines(requirements), "remaining" to lines(remaining), "decisions" to lines(decisions))
        val prior = communication.page(s.task, emptyList(), emptyList(), limit = 1,
            sameRequest = Triple(AgentMessageType.IMPLEMENTATION_RESULT, session.value, data))
        if (prior is Outcome.Failure) return prior
        if (prior.valueOrNull().isNullOrEmpty())
            recordAgentMessage(s.task, AgentMessageFields(AgentMessageType.IMPLEMENTATION_RESULT, AgentMessageStatus.REPORTED,
                sender = session.value, origin = Origin.MODEL, data = data))
        return Outcome.success(Unit)
    }

    private fun recordAgentMessage(task: TaskId, fields: AgentMessageFields) =
        write(listOf(recorder.envelope(EventType.TASK_COMMUNICATION_RECORDED, StreamRef.of(task), clock.now(),
            fields.json(), AgentMessage.correlationFor(task))))

    private fun testMessage(task: TaskId, report: VerificationReport) {
        val data = JsonObject.of("level" to JsonString(report.level.name), "verdict" to JsonString(report.verdict.name),
            "reportHash" to JsonString(report.hash.hex),
            "steps" to JsonArray(report.steps.take(40).map { s -> JsonObject.of(
                "name" to JsonString(TaskCommunication.clean(s.name, 120)), "status" to JsonString(s.result.name),
                "stage" to JsonString(s.stage.name), "required" to JsonBool(s.required),
                "exitCode" to (s.exitCode?.let { JsonNumber.of(it) } ?: JsonNull),
                "outputHash" to (s.outputHash?.let { JsonString(it.hex) } ?: JsonNull),
                "durationMs" to JsonNumber.of(s.duration.inWholeMilliseconds),
            ) }),
            "totalSteps" to JsonNumber.of(report.steps.size),
            "codes" to JsonArray(report.diagnostics.map { it.code.name }.distinct().take(24).map(::JsonString)))
        recordAgentMessage(task, AgentMessageFields(AgentMessageType.TEST_RESULT, TaskCommunication.verdict(report.verdict.name),
            data = data, evidence = listOfNotNull(TaskCommunication.ref(AgentEvidenceKind.VERIFICATION, report.hash.hex),
                TaskCommunication.ref(AgentEvidenceKind.COMMIT, report.commit))))
    }

    private fun implementationMessage(task: TaskId, session: SessionId, commit: String, changed: List<String>?) {
        val paths = changed?.distinct()?.sorted()
        val data = JsonObject.of("commit" to JsonString(commit),
            "files" to (paths?.take(64)?.map { JsonString(TaskCommunication.clean(it, 160)) }?.let(::JsonArray) ?: JsonNull),
            "totalFiles" to (paths?.size?.let { JsonNumber.of(it) } ?: JsonNull))
        recordAgentMessage(task, AgentMessageFields(AgentMessageType.IMPLEMENTATION_RESULT, AgentMessageStatus.REPORTED,
            sender = session.value, data = data, evidence = listOfNotNull(TaskCommunication.ref(AgentEvidenceKind.COMMIT, commit))))
    }

    /**
     * Все записи [body] — одной пачкой в конце. Внешних действий внутри
     * пачки нет: всё, что должно лечь в журнал раньше вызова target (id
     * сессии провайдера, аренда), пишется отдельной пачкой до него.
     */
    private fun <T> batch(body: () -> T): T {
        check(pending == null) { "пачки не вкладываются" }
        val acc = mutableListOf<EventEnvelope>()
        pending = acc
        try {
            return body()
        } finally {
            pending = null
            write(acc)
        }
    }

    fun commitAccounts(es: List<AccountEvent>) {
        write(recorder.accountEnvelopes(es))
        // Уведомления аккаунтов (ревью A-62): предел подписки, вход, пересечение аккаунтов — по каждому
        // событию, по состоянию до и после: повторное наблюдение без изменений уведомлением не становится.
        for (e in es) {
            val before = accounts
            accounts = Accounts.applyAll(accounts, listOf(e))
            AccountNotifications.requests(e, before, accounts, ::targetName).forEach { notify(it) }
            AccountNotifications.resolvedKeys(e).forEach { notifications.resolve(it) }
        }
    }

    private fun commitSessions(es: List<SessionEvent>) {
        write(recorder.sessionEnvelopes(es))
        sessions = Sessions.applyAll(sessions, es)
    }

    private fun commitWorktrees(es: List<WorktreeEvent>) {
        write(recorder.worktreeEnvelopes(es))
        worktrees = Worktrees.applyAll(worktrees, es)
    }

    private fun commitMerges(es: List<MergeEvent>) {
        write(recorder.mergeEnvelopes(es))
        mergesState = es.fold(mergesState, MergesProjection::applyEvent)
    }

    private fun commitRequests(es: List<RequestEvent>) {
        write(recorder.requestEnvelopes(es))
        requests = UserRequests.applyAll(requests, es)
        // Закрытый запрос: следующий по тому же предмету — новое уведомление, а не обновление старого.
        for (e in es) if (requests.requests[e.request]?.terminal == true) requests.requests[e.request]?.let { notifications.resolve(RequestNotifications.key(it)) }
    }

    private fun commitTasks(es: List<TaskEvent>) {
        write(recorder.taskEnvelopes(es))
        tasks = Tasks.applyAll(tasks, es)
        // Завершённая задача не держит контекст в памяти (ТЗ, §116: память не
        // растёт с числом выполненных задач — EnduranceTest), если он есть в её
        // документе: явный повтор продолжит его версии (`context`). Без хранилища
        // документов контекст живёт только в памяти — и остаётся там.
        for (id in es.map { it.task }.toSet()) {
            if (tasks.tasks[id]?.terminal == true) {
                for (session in sessions.forTask(id)) driver.forget(session.id)
                if (documents != null) contextOf.remove(id)
                lastOverlap.remove(id)
                lastWaiting.remove(id)
                if (documents != null) messagesOf.remove(id)
                if (documents != null) chatOf.remove(id)
                toolOf.remove(id)
                sentOf.remove(id)
                workingOf.remove(id)
            }
        }
    }

    private fun <T> ok(o: Outcome<T>, what: String): T? = when (o) {
        is Outcome.Success -> o.value
        is Outcome.Failure -> null.also { problems += Diagnostic.of(DiagCode.INTERNAL_ERROR, what, causes = o.errors) }
    }

    // ---- команды ----

    /**
     * [scope] — заявленные пути, которые задача затронет (ТЗ, §31); `null` —
     * неизвестно, пересечения с другими задачами не проверяются.
     */
    fun addTask(
        title: String,
        objective: String,
        priority: Priority = Priority.NORMAL,
        dependencies: Set<TaskId> = emptySet(),
        capabilities: Set<String> = emptySet(),
        scope: Set<String>? = null,
        policy: TaskPolicy = TaskPolicy(),
        earlierChatTokens: ChatTokens = ChatTokens(),
    ): Outcome<TaskId> {
        reviewsUnsupported(policy)?.let { return it }
        // Та же задача уже в очереди — второй ход с той же работой (D-40; аудит, W10).
        if (efficiency.rejectDuplicateTasks) {
            tasksLogic.duplicateOf(tasks, title, objective)?.let { other ->
                return Outcome.failure(DiagCode.TASK_DUPLICATE, "та же задача уже в очереди: $other", "task $other")
            }
        }
        val id = ids.next(IdKinds.TASK)
        val created = tasksLogic.create(tasks, id, title, objective, priority, clock.now(), dependencies, capabilities, policy)
        if (created is Outcome.Failure) return created
        val withScope = scope?.let { s ->
            when (val r = Tasks.setScope(Tasks.applyAll(tasks, created.valueOrNull()!!), id, s, clock.now())) {
                is Outcome.Failure -> return r
                is Outcome.Success -> r.value
            }
        }.orEmpty()
        if (!earlierChatTokens.empty) {
            if (documents == null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет хранилища для переноса расхода чата")
            val saved = saveTaskDocument("chat-tokens", id, TaskChat.origin(earlierChatTokens))
            if (saved is Outcome.Failure) return saved
        }
        communication.rememberStart(id, journal.position + 1)
        commitTasks(created.valueOrNull()!! + withScope)
        commitTasks(tasksLogic.enqueue(tasks, id, clock.now()).valueOrNull()!!)
        // Начало ленты чата (D-59): задача — первый запрос человека.
        say(id, ChatRole.USER, if (objective.trim() == title.trim()) title else "$title\n\n$objective")
        return Outcome.success(id)
    }

    /** Проверяет граф на копии состояния; одна запись публикует шаги вместе с итогом команды. */
    private fun addTaskPlan(command: Command.AddTaskPlan): Outcome<String> {
        if (command.project != config.project || config.repository == null || config.integrationBranch == null) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "рабочий проект плана изменился")
        }
        if (command.parallel && (git == null || config.worktreeRoot.isNullOrBlank() || config.worktreeRoot == config.repository.root)) {
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "для параллельных шагов нужны отдельные рабочие деревья")
        }
        val base = command.base
        if (base.objective.isBlank() || base.objective.length > 12_000 || !base.earlierChatTokens.empty) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "цель плана должна содержать от 1 до 12000 знаков")
        }
        reviewsUnsupported(base.policy)?.let { return it }
        val ordered = when (val plan = TaskPlan.schedule(command.steps, base.scope, command.parallel)) {
            is Outcome.Failure -> return plan
            is Outcome.Success -> plan.value
        }
        val at = clock.now()
        val created = linkedMapOf<String, TaskId>()
        val events = mutableListOf<TaskEvent>()
        var candidate = tasks
        val policy = base.policy.copy(integrateDependencies = true)
        fun accept(outcome: Outcome<List<TaskEvent>>): Outcome<Unit> = outcome.map { batch ->
            events.addAll(batch)
            candidate = Tasks.applyAll(candidate, batch)
        }

        for (step in ordered) {
            val scope = step.scope
            if (base.scope.isNotEmpty() && !base.scope.containsAll(scope)) {
                return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "${step.slug}: путь выходит за согласованную область плана")
            }
            if (base.policy.routeApi && scope.isEmpty()) {
                return Outcome.failure(DiagCode.VALUE_INVALID, "${step.slug}: для API-задачи перечислите файлы")
            }
            val objective = "Выполни текущий шаг: ${step.title}\n\nКонтекст плана «${base.title}»: ${base.objective}"
            if (efficiency.rejectDuplicateTasks && tasksLogic.duplicateOf(candidate, step.title, objective) != null) {
                return Outcome.failure(DiagCode.TASK_DUPLICATE, "${step.slug}: такая задача уже в очереди")
            }
            val id = ids.next(IdKinds.TASK)
            val dependencies = base.dependencies + step.after.map(created::getValue)
            (accept(tasksLogic.create(candidate, id, step.title, objective, base.priority, at, dependencies, taskPolicy = policy))
                as? Outcome.Failure)?.let { return it }
            if (scope.isNotEmpty()) (accept(Tasks.setScope(candidate, id, scope, at)) as? Outcome.Failure)?.let { return it }
            (accept(tasksLogic.enqueue(candidate, id, at)) as? Outcome.Failure)?.let { return it }
            created[step.slug] = id
        }
        val receipt = created.values.joinToString(",") { it.value }
        val operation = OperationRecord(command.key, command.operation, com.dpsmpx.dpai.core.operation.OperationStatus.SUCCEEDED, receipt, null, at)
        val start = journal.position + 1
        for (id in created.values) communication.rememberStart(id, start)
        write(listOf(recorder.envelope(EventType.TASK_PLAN_CREATED, StreamRef.SYSTEM, at, TaskPlanRecord.payload(operation, events))))
        tasks = candidate
        operations = OperationsProjection.applyRecord(operations, operation)
        for ((_, id) in created) say(id, ChatRole.USER, tasks.tasks.getValue(id).objective)
        return Outcome.success(receipt)
    }

    /** Такт контура: команды — в начале и между вызовами target (D-42, п. 1). */
    fun tick(apiReady: ((TaskRecord) -> Unit)? = null, apiReviewReady: ((TaskRecord, ReviewRole, Int) -> Unit)? = null) {
        // Журнал закрыт после отказа записи (кончилось место): ни ходов, ни слияний, ни отмен — внешнее
        // действие без записи итога разошлось бы с журналом (ТЗ, §80; аудит надёжности, A-4). Оживляет
        // контур оболочка — открыв журнал заново, когда место есть.
        if (journal.isBroken || externalPause()) return
        runCommands()
        resumeAnsweredPolls()
        deliverIdleQueues()
        commitTasks(tasksLogic.promote(tasks, clock.now()))
        resumeAfterLogin()
        // Ждущие сверки сессии держат аренду и место target: сверить снова, когда target ответит (A-44, A-76).
        agentFor?.let { a ->
            val due = clock.now().epochMillis - lastReconcileAt >= RECONCILE_EVERY.inWholeMilliseconds
            if (due && sessions.sessions.values.any { it.state == SessionState.RECOVERY_PENDING }) {
                for (r in reconcilePending(a)) problems += r.diagnostics.filter { it.isError }
            }
        }
        // Выключенный target новых сессий не получает; идущие на нём доигрывают (D-42, п. 5).
        val activeByTarget = HashMap<ExecutionTargetId, Int>()
        var ownActive = 0
        for (session in sessions.sessions.values) if (!session.terminal) {
            activeByTarget.merge(session.target, 1, Int::plus)
            ownActive++
        }
        val places = (targets + listOfNotNull(config.apiTarget)).distinctBy { it.id }
        val offers = places.map { t ->
            val free = if (t.id in control.disabledTargets) 0 else
                (t.maxSessions - (activeByTarget[t.id] ?: 0) - neighbours.sessions(t.id)).coerceAtLeast(0)
            Tasks.TargetOffer(t.id, t.capabilities, free)
        }
        // Общий предел сессий контура (D-42, п. 6) — поверх предела каждого target.
        val room = control.maxSessions?.let { (it - ownActive - neighbours.total()).coerceAtLeast(0) } ?: Int.MAX_VALUE
        // Перенесённая задача (D-77) — только на target, где есть слот, кроме исключённого: иначе план ставил бы
        // её на тот же target, и она ждала бы там, хотя на другом место есть.
        val elsewhere = { t: com.dpsmpx.dpai.tasks.TaskRecord, target: ExecutionTargetId ->
            if (t.policy.routeApi) target == config.repository?.target
            else if (targets.none { it.id == target }) false
            else if (t.lastReason == DiagCode.CHAT_POLL_WAITING) lastWork(t.id)?.target == target
            else t.excludedSlot == null || accounts.slots.values.any { it.targetId == target && it.id != t.excludedSlot && !it.disabled }
        }
        for (a in tasksLogic.plan(tasks, clock.now(), offers, elsewhere).take(room)) {
            runCommands()
            // Команда могла снять задачу с очереди (отмена, ответ человека) или придержать её («Пауза всем»,
            // ТЗ, §73) — план уже не про неё: удержанная остаётся READY, и без проверки held она бы запустилась.
            val now = tasks.tasks[a.task]
            if (now == null || now.state != TaskState.READY || now.held) continue
            if (!overlapAllows(a.task)) continue
            if (now.policy.routeApi) {
                if (apiReady == null) waiting(now.id, "API-исполнитель недоступен в этом контуре", DiagCode.OPERATION_NOT_ALLOWED)
                else apiReady(now)
            } else launch(a.task, a.target)
        }
        // Перенесённой задаче идти некуда — план её пропускает; молча ждать нельзя (D-05, D-77).
        for (t in tasks.tasks.values.filter { it.state == TaskState.READY && !it.held && it.excludedSlot != null }.sortedBy { it.id.value }) {
            if (targets.none { elsewhere(t, it.id) }) waiting(t.id, "задача перенесена со слота ${t.excludedSlot}, а другого слота для неё нет — включите или добавьте слот")
        }
        val observed = sessions.sessions.values.filter { it.apiModel == null && it.state !in WAIT_STATES && !it.terminal }.map { it.id }.sorted().iterator()
        while (observed.hasNext()) {
            runCommands()
            val changed = arrayListOf<com.dpsmpx.dpai.sessions.SessionRecord>()
            var reads = 0
            // Чтения target не создают эффектов. Их наблюдения — одной ограниченной пачкой (D-24, D-121).
            // Перед реакцией, новой командой человека или следующим блоком все события уже durable.
            batch {
                while (observed.hasNext()) {
                    if (reads > 0 && inbox.size > 0) break
                    val id = observed.next()
                    val record = sessions.sessions[id] ?: continue
                    if (record.apiModel != null || record.terminal || record.state in WAIT_STATES) continue
                    var barrier = false
                    poll(id) { after ->
                        changed += after
                        barrier = after.state != SessionState.RUNNING || after.review != null
                    }
                    reads++
                    if (barrier || reads >= 8 || (pending?.size ?: 0) >= 256) break
                }
            }
            changed.forEach { react(it.task, it.id, it.state) }
        }
        reviews(apiReviewReady)
        runCommands()
        settleRequests()
        // Придержанное пределом частоты — сводкой, когда предел позволяет (ТЗ, §36).
        notifications.flush(clock.now())?.let(::post)
        maybeSnapshot()
    }

    private fun List<SessionId>.sorted() = sortedBy { it.value }

    /**
     * Пересечение области задачи с идущими (ТЗ, §31; `OverlapPolicy`): общий
     * файл — задача ждёт (`SERIALIZE`; критичный файл — `REJECT`, тоже
     * ждёт, но с предупреждением о риске), общий каталог — запуск с
     * предупреждением (`WARN`). Неизвестная область — без проверки.
     */
    private fun overlapAllows(task: TaskId): Boolean {
        val touched = tasks.tasks[task]?.scope ?: return true
        val others = sessions.sessions.values.filter { !it.terminal && it.state !in WAIT_STATES && it.task != task }
            .mapNotNull { s -> tasks.tasks[s.task]?.scope?.let { s.id to it } }.toMap()
        val r = overlap.evaluate(touched, others)
        // Уведомление — при смене вердикта, а не на каждом такте ожидания.
        if (lastOverlap.put(task, r.verdict) != r.verdict) {
            val files = r.with.values.flatten().toSortedSet().take(5).joinToString()
            val key = "task:${task.value}:overlap"
            when (r.verdict) {
                OverlapVerdict.ALLOW -> Unit
                OverlapVerdict.WARN -> taskNotify(task, "overlap", NotificationCategory.WARNING, "Возможный конфликт", "общий каталог с идущей задачей: $files")
                OverlapVerdict.SERIALIZE -> taskNotify(task, "overlap", NotificationCategory.INFO, "Задача ждёт", "те же файлы правит идущая задача: $files")
                OverlapVerdict.REJECT -> taskNotify(task, "overlap", NotificationCategory.WARNING, "Задача ждёт — критичный файл", "критичный файл правит идущая задача: $files")
            }
        }
        return r.verdict == OverlapVerdict.ALLOW || r.verdict == OverlapVerdict.WARN
    }

    private val lastOverlap = HashMap<TaskId, OverlapVerdict>()

    /** Почему готовая задача не начинается — последняя сказанная причина; уведомление — при её смене. */
    private val lastWaiting = HashMap<TaskId, String>()

    /**
     * Задача ждёт: причина — уведомлением и на сводке, один раз на смену
     * причины (ТЗ, §36). [code] — настоящая причина: недоступный target —
     * не «нет слота» (аудит 1 ноября 2026, A-3).
     */
    /**
     * Кому передать задачу у предела всех слотов её исполнителя, когда автоматический переход
     * выключен (D-165): исполнители с готовым слотом. Нет предела, переход включён или передать
     * некому — пусто.
     */
    fun handoverCandidates(task: TaskId): List<Executor> {
        val t = tasks.tasks[task] ?: return emptyList()
        if (control.autoExecutorSwitch || config.remote != null || t.terminal) return emptyList()
        if (!accountsLogic.exhausted(accounts, t.policy.executor, clock.now())) return emptyList()
        return accountsLogic.handoverCandidates(accounts, t.policy.executor, clock.now())
    }

    /**
     * Другие исполнители с готовым слотом, если у [executor] предел всех слотов (D-165): что
     * предложить человеку в «В ИИ» из редактора — для новой задачи и терминала ИИ тоже.
     */
    fun limitOffers(executor: Executor): List<Executor> =
        if (accountsLogic.exhausted(accounts, executor, clock.now())) accountsLogic.handoverCandidates(accounts, executor, clock.now()) else emptyList()

    private fun handoverOffer(task: TaskId): String? {
        val t = tasks.tasks[task] ?: return null
        val to = handoverCandidates(task).takeIf { it.isNotEmpty() } ?: return null
        return "у всех слотов ${t.policy.executor.title} предел — задачу можно передать: ${to.joinToString { it.title }} (кнопка у задачи; автоматически — настройкой «Передавать задачи у предела»)"
    }

    private fun waiting(task: TaskId, why: String, code: DiagCode = DiagCode.ACCOUNT_NONE_AVAILABLE) {
        if (lastWaiting.put(task, why) == why) return
        taskNotify(task, "waiting", NotificationCategory.INFO, "Задача ждёт", why)
        problems += Diagnostic.warning(code, "${taskTitle(task)}: $why", "task $task")
    }

    /** Почему задача ждёт, если известно (лист задачи). */
    /** Предпросмотр существующей очереди под замком контура, без создания сессий. */
    fun apiQueueRoutes(profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
        fresh: (TaskRecord) -> com.dpsmpx.dpai.tasks.TaskFacts = { com.dpsmpx.dpai.tasks.TaskFacts() },
        only: TaskId? = null,
    ): Outcome<List<com.dpsmpx.dpai.tasks.ApiQueueRoute>> {
        if (journal.isBroken || externalPause()) return Outcome.failure(DiagCode.STATE_CONFLICT, "контур приостановлен или журнал недоступен")
        aiAdmission.failure()?.let { return Outcome.failure(DiagCode.STATE_CONFLICT, "режим ИИ не прочитан: $it") }
        val policy = aiAdmission.snapshot().policy ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "общий режим ИИ не настроен")
        val history by lazy { com.dpsmpx.dpai.monitoring.TaskRouteHistory.build(tasks, sessions) }
        return Outcome.success(com.dpsmpx.dpai.tasks.ApiQueueRouting.plan(tasksLogic, tasks, clock.now(), profiles, policy, fresh,
            eligible = { t -> (only == null || t.id == only) && apiRecoveryReason(t.id) == null && openSessions(t.id).isEmpty() && pinned(t.id) == null &&
                t.lastReason != DiagCode.CHAT_POLL_WAITING && apiRouteOverlapAllows(t) },
            economy = config.economy.mode, history = { history[it.policy.taskClass to it.policy.apiRole].orEmpty() }))
    }

    /** Предварительный выбор под замком контура. Fresh получены доверенным адаптером. */
    fun previewApiLaunch(task: TaskId, selected: AiModelRef, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
        fresh: com.dpsmpx.dpai.tasks.TaskFacts): Outcome<ApiTaskLaunchPlan> {
        fun denied(message: String): Outcome<ApiTaskLaunchPlan> =
            Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, message, "task $task")
        if (journal.isBroken || externalPause() || pending != null || documents == null)
            return denied("контур или долговечное хранилище недоступны")
        val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет задачи", "task $task")
        if (tasksLogic.ready(tasks, clock.now()).none { it.id == task } || t.archived ||
            t.dependencies.any { tasks.tasks[it]?.state != TaskState.DONE } ||
            t.excludedSlot != null || pinned(task) != null || t.lastReason == DiagCode.CHAT_POLL_WAITING ||
            openSessions(task).isNotEmpty() || apiRecoveryReason(task) != null ||
            !apiRouteOverlapAllows(t)) return denied("задача не допускает новый API-ход")
        (taskPlanBase(t) as? Outcome.Failure)?.let { return it }
        if (t.policy.maxBudgetUsdCents != null)
            return denied("API-провайдер не обеспечивает жёсткий денежный лимит")
        val scope = t.scope ?: return denied("нужна явная область записи")
        if (scope.isEmpty() || scope.any { !Tasks.validScopePath(it) }) return denied("область записи пуста или недопустима")
        val repository = config.repository ?: return denied("нет репозитория задачи")
        val root = config.worktreeRoot
        if (git == null || root.isNullOrBlank() || root == repository.root)
            return denied("нет доступной изолированной рабочей области")
        val verification = config.profile ?: return denied("нужен проектный профиль обязательной проверки")
        if (verifier.plan(verification, config.level).valueOrNull().orEmpty().none { it.required })
            return denied("нужен обязательный шаг профильной проверки")
        val target = config.apiTarget?.takeIf { it.id == repository.target } ?: targets.firstOrNull { it.id == repository.target }
            ?: return denied("target дерева не зарегистрирован для задач")
        if (target.id in control.disabledTargets || activeOn(target.id) >= target.maxSessions ||
            !target.capabilities.containsAll(t.capabilities) ||
            control.maxSessions?.let { activeTotal() >= it } == true)
            return denied("target недоступен или нет свободного места")
        if (taskWorktree(task)?.owner != null) return denied("дерево уже занято")
        val context = when (val p = config.contextProfile()) { is Outcome.Failure -> return p; is Outcome.Success -> p.value }
        if (scope.any { !context.allowed(it) }) return denied("область записи вне профиля контекста")
        aiAdmission.failure()?.let { return denied("режим ИИ не прочитан") }
        val quota = checkQuota(task, null, selected.profile?.value, selected.backend)
        if (quota is Outcome.Failure) return quota
        val mode = aiAdmission.snapshot()
        val policy = mode.policy ?: return denied("общий режим ИИ не настроен")
        if (!selected.api || t.policy.model?.let { it != selected.model } == true)
            return denied("выбранная API-модель не соответствует политике задачи")
        val assessment = t.policy.routingAssessment(fresh)
        if (assessment.unknown.isNotEmpty()) return denied("уточните факты о сложности: " + assessment.unknown.joinToString())
        val reviewRoles = t.policy.plannedReviews()
        if (assessment.independentAudit && ReviewRole.SECURITY !in reviewRoles)
            return denied("добавьте независимое ревью безопасности для критической задачи")
        if (t.policy.reviewExecutor == null && reviewRoles.any { role ->
                apiReviewSelection(profiles, policy, role, assessment, setOf(selected), context.maxTokens).candidates.isEmpty()
            }) return denied("для выбранных ролей нужны другие разрешённые API-модели с подходящими возможностями")
        if (t.policy.reviewExecutor != null && policy.allowed.none {
                it.backend == AiModelRef.native(t.policy.reviewer, null).backend &&
                    it.model != null && !it.model.equals(selected.model, ignoreCase = true)
            }) return denied("разрешите точную независимую CLI-модель ревью")
        val request = com.dpsmpx.dpai.tasks.ModelRouteRequest(t.policy.apiRole, assessment,
            requiredTools = setOf("list_files", "read_file", "write_file", "replace_text", "delete_file"),
            minimumContextTokens = context.maxTokens, requiresCode = true,
            requiresReasoning = assessment.difficulty >= com.dpsmpx.dpai.tasks.TaskDifficulty.COMPLEX,
            allowedProfiles = setOf(selected), confirmedAssessment = ReviewRole.SECURITY in reviewRoles)
        val match = com.dpsmpx.dpai.tasks.ModelTaskRouter.select(profiles, policy, request)
        if (match.candidates.none { it.ref == selected }) return denied("API-модель не подходит для задачи: " +
            (match.blocked ?: match.rejected[selected])?.name.orEmpty())
        val caps = profiles.singleOrNull { it.model.isNotBlank() && com.dpsmpx.dpai.accounts.AiModelRef.api(it) == selected }?.capabilities
            ?: return denied("профиль API-модели неоднозначен или отсутствует")
        return Outcome.success(ApiTaskLaunchPlan(config.project, t, target.id, selected, caps, context, fresh, assessment, mode.revision))
    }

    /**
     * Явный вызов после выбора маршрута, не автоматический запуск в tick.
     * Никакой сети: резерв, запись сессии, подготовка дерева, фиксация RUNNING.
     * Тот же замок контура удерживается на всём участке; при отказе резерв
     * возвращается. Адаптер API-хода будет подключён отдельно.
     */
    fun prepareApiLaunch(expected: ApiTaskLaunchPlan, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
        fresh: com.dpsmpx.dpai.tasks.TaskFacts): Outcome<PreparedApiTask> {
        val plan = when (val checked = previewApiLaunch(expected.task.id, expected.model, profiles, fresh)) {
            is Outcome.Failure -> return checked
            is Outcome.Success -> checked.value
        }
        if (plan != expected) return Outcome.failure(DiagCode.STATE_CONFLICT, "маршрут, факты или задача изменились после выбора")
        val store = documents ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет хранилища API-намерений")
        val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "нет Git для подготовки API-задачи")
        val task = plan.task.id
        val worktreeBase = when (val base = taskPlanBase(plan.task)) {
            is Outcome.Failure -> return base
            is Outcome.Success -> base.value ?: config.integrationBranch?.let { "refs/heads/$it" }
        }
        val session = ids.next(IdKinds.SESSION)
        val reservation = when (val reserved = aiAdmission.prepareApi("task:" + session.value, plan.model, plan.modeRevision)) {
            is Outcome.Failure -> return reserved
            is Outcome.Success -> reserved.value
        }
        var handed = false
        try {
            val created = when (val c = sessionsLogic.createApi(sessions, session, "api:" + session.value, task, plan.target, plan.model, clock.now())) {
                is Outcome.Failure -> return c
                is Outcome.Success -> c.value
            }
            commitSessions(created.events)
            val path = prepareWorktree(task, session, worktreeBase)
            val tree = taskWorktree(task)
            if (path == null || tree == null || tree.owner != session || tree.path != path ||
                tree.path == config.repository?.root || tree.branch == config.integrationBranch) {
                failLaunch(task, session, DiagCode.WORKTREE_MISSING, countAttempt = false)
                return Outcome.failure(DiagCode.WORKTREE_MISSING, "изолированное дерево не подготовлено")
            }
            val status = when (val observed = g.status(path)) {
                is Outcome.Failure -> { failLaunch(task, session, DiagCode.GIT_COMMAND_FAILED, countAttempt = false); return observed }
                is Outcome.Success -> observed.value
            }
            val baseHead = status.head
            if (baseHead == null || !ApiTaskRunIdentity.validHead(baseHead) || status.branch != tree.branch || !status.clean) {
                failLaunch(task, session, DiagCode.STATE_CONFLICT, countAttempt = false)
                return Outcome.failure(DiagCode.STATE_CONFLICT, "для первого API-хода требуется чистое дерево с подтверждённым HEAD")
            }
            val started = when (val e = tasksLogic.start(tasks, task, clock.now())) {
                is Outcome.Failure -> { failLaunch(task, session, DiagCode.STATE_CONFLICT, countAttempt = false); return e }
                is Outcome.Success -> e.value
            }
            val starting = sessionsLogic.transition(sessions, session, SessionState.STARTING, clock.now()).valueOrNull()
                ?: error("API-сессия не QUEUED")
            val running = sessionsLogic.transition(Sessions.applyAll(sessions, starting), session, SessionState.RUNNING, clock.now()).valueOrNull()
                ?: error("API-сессия не STARTING")
            val runs = ApiTaskRunStore(store)
            val scope = plan.task.scope.orEmpty()
            val revision = config.chatArtifactRevision?.invoke(task, tree, plan.context)
            if (revision != null) {
                val identity = ApiTaskRunIdentity(plan.project, task, session, tree.id, plan.target, plan.model,
                    ApiTaskRunIdentity.binding(revision, scope), baseHead, plan.assessment.difficulty)
                when (val saved = runs.recordPrepared(identity)) {
                    is Outcome.Failure -> return saved
                    is Outcome.Success -> Unit
                }
            }
            batch {
                commitSessions(starting + running)
                commitTasks(started)
            }
            lastWaiting.remove(task)
            handed = true
            return Outcome.success(PreparedApiTask(plan, session, tree, reservation, runs, baseHead))
        } finally {
            if (!handed) reservation.close()
        }
    }

    /** Сверка живого API-хода под замком контура. Не выполняет сеть и не даёт прав записи. */
    fun checkPreparedApiTask(prepared: PreparedApiTask, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>): Outcome<Unit> {
        val plan = prepared.plan
        val id = plan.task.id
        fun denied(message: String): Outcome<Unit> = Outcome.failure(DiagCode.STATE_CONFLICT, message, "task $id")
        if (journal.isBroken || externalPause() || pending != null || config.project != plan.project)
            return denied("контур API-задачи изменён или приостановлен")
        val t = tasks.tasks[id] ?: return denied("задача удалена")
        val session = sessions.sessions[prepared.session] ?: return denied("API-сессия отсутствует")
        if (t.state != TaskState.RUNNING || t.held || t.archived ||
            t.title != plan.task.title || t.objective != plan.task.objective ||
            t.policy != plan.task.policy || t.scope != plan.task.scope ||
            t.dependencies != plan.task.dependencies || t.capabilities != plan.task.capabilities ||
            t.dependencies.any { tasks.tasks[it]?.state != TaskState.DONE })
            return denied("задача или её условия изменены")
        if (session.task != id || session.target != plan.target || session.apiModel != plan.model ||
            session.state != SessionState.RUNNING || session.review != null ||
            openSessions(id).any { it.id != session.id })
            return denied("сессия больше не является исполнителем задачи")
        val tree = taskWorktree(id) ?: return denied("дерево задачи исчезло")
        val repository = config.repository ?: return denied("репозиторий исчез")
        if (tree != prepared.tree || tree.owner != session.id || tree.repository != repository.id ||
            repository.target != plan.target || tree.path == repository.root ||
            tree.branch == config.integrationBranch || plan.target in control.disabledTargets)
            return denied("рабочее дерево или target изменены")
        val profile = when (val p = config.contextProfile()) { is Outcome.Failure -> return p; is Outcome.Success -> p.value }
        if (profile != plan.context || t.scope.orEmpty().any { !profile.allowed(it) }) return denied("профиль контекста изменён")
        if (aiAdmission.failure() != null) return denied("режим ИИ не прочитан")
        val mode = aiAdmission.snapshot()
        if (mode.revision != plan.modeRevision || mode.policy?.allowed?.contains(plan.model) != true)
            return denied("режим ИИ изменён")
        val selected = profiles.singleOrNull { it.model.isNotBlank() && AiModelRef.api(it) == plan.model }
        if (selected?.capabilities != plan.capabilities || prepared.preparation.model != plan.model ||
            prepared.preparation.owner != "task:" + session.id.value)
            return denied("API-профиль или резерв изменён")
        val store = documents ?: return denied("нет хранилища намерений")
        val revision = config.chatArtifactRevision?.invoke(id, tree, profile)
        when (val run = ApiTaskRunStore(store).readTask(id)) {
            is Outcome.Failure -> return run
            is Outcome.Success -> {
                val it = run.value
                if (it == null) {
                    if (revision != null) return denied("намерение API-задачи не записано")
                } else if (it.phase !in setOf(ApiTaskRunPhase.PREPARED, ApiTaskRunPhase.STARTED) ||
                    it.identity.project != plan.project ||
                    it.identity.task != id || it.identity.session != session.id || it.identity.tree != tree.id ||
                    it.identity.target != plan.target || it.identity.model != plan.model || it.identity.baseHead != prepared.baseHead ||
                    (revision != null && (it.identity.bindingHash != ApiTaskRunIdentity.binding(revision, t.scope.orEmpty()) ||
                        it.identity.difficulty != plan.assessment.difficulty)))
                    return denied("намерение API-задачи не соответствует живому ходу")
            }
        }
        return Outcome.success(Unit)
    }

    /** Проверка непосредственно перед первым сетевым запросом; изменение HEAD или грязное дерево — отказ. */
    fun checkPreparedApiBaseline(prepared: PreparedApiTask): Outcome<Unit> {
        val tree = taskWorktree(prepared.plan.task.id)
        if (tree == null || tree != prepared.tree || tree.owner != prepared.session)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "дерево API-задачи изменилось")
        val g = git ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "Git недоступен")
        return when (val status = g.status(tree.path)) {
            is Outcome.Failure -> status
            is Outcome.Success -> if (status.value.clean && status.value.head == prepared.baseHead && status.value.branch == tree.branch)
                Outcome.success(Unit)
            else Outcome.failure(DiagCode.STATE_CONFLICT, "исходный HEAD или чистота дерева API-задачи изменены")
        }
    }

    /**
     * Сверка нормального ответа, только чтение. Не освобождает дерево,
     * не запускает проверочные команды и не меняет RUNNING.
     * expectedBindingHash собирает доверенный адаптер из свежей привязки места.
     */
    fun inspectReportedApiTask(session: SessionId, expectedBindingHash: String, requireStaged: Boolean = false): Outcome<ApiTaskResultEvidence> {
        fun denied(message: String): Outcome<ApiTaskResultEvidence> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
        if (journal.isBroken || pending != null || externalPause() || aiAdmission.active() != 0)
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

    /**
     * Отдельный этап подготовки индекса перед принятием результата.
     * Не делает commit, не снимает маркер и не меняет lifecycle. Старое
     * свидетельство отзывается до первой записи индекса; даже при сбое
     * или изменении набора файлов нужно заново сверить и проверить дерево.
     * Внешний Git/ФС не под нашим замком: это не атомарный снимок.
     */
    fun stageReportedApiTask(expected: ApiTaskResultEvidence): Outcome<ApiTaskResultEvidence> {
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

    /**
     * Явно вызванный прогон штатного профиля проверки API-результата.
     * Под замком контура, с повторной сверкой до и после. Не выдаёт
     * полномочий на коммит, не снимает маркер и не меняет состояние задачи:
     * отпечаток Git не охватывает всю ФС и игнорируемые файлы.
     */
    fun verifyReportedApiTask(expected: ApiTaskResultEvidence): Outcome<VerificationReport> {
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

    /**
     * Повторная сверка подтверждённого отчёта, в том числе после перезапуска.
     * Не меняет lifecycle: перед commit ещё нужна отдельная граница принятия.
     */
    fun inspectVerifiedApiTask(session: SessionId, expectedBindingHash: String, requireStaged: Boolean = false): Outcome<ApiTaskVerificationReceipt> {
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

    /**
     * Материализует проверенный индекс в неизменяемый объект Git.
     * Не меняет HEAD, не принимает задачу. Вызывается под замком контура.
     */
    fun materializeVerifiedApiTree(session: SessionId, expectedBindingHash: String): Outcome<String> {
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

    /**
     * Создаёт объект коммита проверенного дерева без изменения ссылки.
     * Не является разрешением на принятие: ещё нужны automation gates,
     * долговечное намерение и CAS продвижения ветки. Вызов под замком.
     */
    fun prepareVerifiedApiCommit(expected: ApiTaskVerificationReceipt): Outcome<String> {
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

    /**
     * Фиксирует точный кандидат до возможного продвижения refs.
     * Не запускает automation gates и не разрешает продвижение само по себе.
     * Вызывается под замком контура; кандидат после записи не заменяется.
     */
    fun recordVerifiedApiAcceptance(expected: ApiTaskVerificationReceipt, commitHash: String): Outcome<ApiTaskAcceptanceIntent> {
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

    /** Проверяет результат штатным профилем и закрепляет только точный коммит ветки задачи. */
    fun acceptReportedApiTask(session: SessionId, bindingHash: String): Outcome<TaskState> {
        fun denied(message: String): Outcome<TaskState> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
        if (journal.isBroken || pending != null || externalPause() || aiAdmission.active() != 0 || aiAdmission.failure() != null)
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

    private fun prepareApiAcceptance(session: SessionId, bindingHash: String): Outcome<ApiTaskAcceptanceIntent> {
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

    private fun apiAdvanceBranch(runs: ApiTaskRunStore, intent: ApiTaskAcceptanceIntent,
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

    /**
     * Отмена до записи сетевого намерения. Только с исходной подготовкой,
     * после её закрытия и выхода исполнителя; не выводится из отсутствия
     * документа при восстановлении. Под замком основного контура.
     */
    fun cancelUnsentPreparedApiTask(prepared: PreparedApiTask, expectedBindingHash: String,
        reason: DiagCode = DiagCode.CANCELLED_BY_USER): Outcome<TaskState> {
        fun denied(message: String): Outcome<TaskState> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
        if (journal.isBroken || pending != null || externalPause() || aiAdmission.active() != 0 || aiAdmission.failure() != null)
            return denied("подготовка или контур ещё заняты либо не сверены")
        val plan = prepared.plan
        if (config.project != plan.project || !expectedBindingHash.matches(Regex("[a-f0-9]{64}")) ||
            prepared.preparation.owner != "task:" + prepared.session.value || prepared.preparation.model != plan.model)
            return denied("исходная подготовка не соответствует контуру")
        val task = tasks.tasks[plan.task.id] ?: return denied("задача отсутствует")
        val record = sessions.sessions[prepared.session] ?: return denied("API-сессия отсутствует")
        val repository = config.repository ?: return denied("репозиторий отсутствует")
        val tree = taskWorktree(task.id) ?: return denied("дерево отсутствует")
        if (task.state != TaskState.RUNNING || task.archived || task.scope != plan.task.scope ||
            record.state != SessionState.RUNNING || record.review != null || record.task != task.id ||
            record.target != plan.target || record.apiModel != plan.model ||
            openSessions(task.id).any { it.id != record.id } || tree != prepared.tree ||
            tree.owner != record.id || tree.repository != repository.id || record.target != repository.target ||
            tree.path == repository.root || tree.branch == config.integrationBranch)
            return denied("состояние задачи или исходное дерево изменены")
        val scope = task.scope ?: return denied("нет области записи")
        val g = git ?: return denied("Git недоступен")
        val status = when (val checked = g.apiFingerprint(tree.path, scope)) {
            is Outcome.Failure -> return checked
            is Outcome.Success -> checked.value.first
        }
        if (!status.clean || status.head != prepared.baseHead || status.branch != tree.branch)
            return denied("исходное чистое дерево не подтверждено")
        val store = documents ?: return denied("нет хранилища намерений")
        val identity = ApiTaskRunIdentity(plan.project, task.id, record.id, tree.id, record.target, plan.model,
            expectedBindingHash, prepared.baseHead)
        // Проверка отсутствия намерения и запись запрета позднего begin
        // атомарны относительно других операций ApiTaskRunStore.
        when (val saved = ApiTaskRunStore(store).recordUnsentCancellation(identity, reason)) {
            is Outcome.Failure -> return saved
            is Outcome.Success -> Unit
        }
        return finalizeApiFailure(record.id, expectedBindingHash, cancel = reason == DiagCode.CANCELLED_BY_USER)
    }

    /**
     * Явное завершение уже отменённого API-хода под замком контура.
     * Не отменяет сетевой запрос само по себе, не уничтожает правки, не
     * принимает STARTED/REPORTED или неизвестный исход. Маркер снимается
     * только после записи состояний и освобождения владельца в журнале.
     */
    fun finalizeCancelledApiTask(session: SessionId, expectedBindingHash: String): Outcome<TaskState> =
        finalizeApiFailure(session, expectedBindingHash, cancel = true)

    /** Явная сверка неопределённого исхода: оставляет файлы и запрещает повтор того же хода. */
    fun reconcileFailedApiTask(session: SessionId, expectedBindingHash: String): Outcome<TaskState> =
        finalizeApiFailure(session, expectedBindingHash, cancel = false)

    private fun finalizeApiFailure(session: SessionId, expectedBindingHash: String, cancel: Boolean): Outcome<TaskState> {
        fun denied(message: String): Outcome<TaskState> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
        if (journal.isBroken || pending != null || externalPause() || aiAdmission.active() != 0 || aiAdmission.failure() != null)
            return denied("контур или модель ещё заняты либо не сверены")
        val record = sessions.sessions[session] ?: return denied("API-сессия отсутствует")
        val model = record.apiModel ?: return denied("сессия не API")
        val task = tasks.tasks[record.task] ?: return denied("задача отсутствует")
        val finalSession = if (cancel) SessionState.CANCELLED else SessionState.FAILED
        val store = documents ?: return denied("нет хранилища намерений")
        val runs = ApiTaskRunStore(store)
        val run = when (val r = runs.read(session)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value ?: return denied("исход API-хода отсутствует")
        }
        val finalTask = when {
            cancel -> TaskState.CANCELLED
            run.reason == DiagCode.RUN_BUDGET_EXHAUSTED || run.reason == DiagCode.LOOP_DETECTED -> TaskState.BLOCKED
            else -> TaskState.FAILED
        }
        val knownUnsent = record.state == SessionState.QUEUED && task.state == TaskState.READY
        val sessionFinal = record.state == finalSession
        val taskFinal = task.state == finalTask
        if ((!sessionFinal && !knownUnsent && record.state !in setOf(SessionState.RUNNING, SessionState.RECOVERY_PENDING)) ||
            (!taskFinal && !knownUnsent && task.state != TaskState.RUNNING) || task.archived ||
            openSessions(task.id).any { it.id != session })
            return denied("состояние задачи не допускает завершение отмены")
        val repository = config.repository ?: return denied("репозиторий отсутствует")
        val tree = taskWorktree(task.id) ?: return denied("дерево отсутствует")
        if ((tree.owner != session && !(tree.owner == null && sessionFinal && taskFinal)) ||
            tree.repository != repository.id || record.target != repository.target ||
            tree.path == repository.root || tree.branch == config.integrationBranch)
            return denied("дерево не принадлежит исходной API-сессии")
        val identity = run.identity
        if (knownUnsent && (!cancel || run.phase != ApiTaskRunPhase.PREPARED))
            return denied("подготовка до запуска допускает только отмену")
        if ((cancel && run.phase != ApiTaskRunPhase.PREPARED &&
                (run.phase != ApiTaskRunPhase.RECONCILE || run.reason != DiagCode.CANCELLED_BY_USER)) ||
            identity.project != config.project || identity.task != task.id || identity.session != session ||
            identity.tree != tree.id || identity.target != record.target || identity.model != model ||
            identity.bindingHash != expectedBindingHash || identity.baseHead == null)
            return denied("отмена или исходная привязка API-хода не подтверждены")
        val marker = when (val r = runs.readTask(task.id)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        if (marker == null) {
            return if (sessionFinal && taskFinal && tree.owner == null) Outcome.success(finalTask)
            else denied("маркер API-задачи отсутствует до завершения отмены")
        }
        if (marker != run) return denied("маркер принадлежит другому API-ходу")
        val scope = task.scope ?: return denied("нет области записи")
        val g = git ?: return denied("Git недоступен")
        val status = when (val r = g.apiFingerprint(tree.path, scope)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value.first
        }
        if (status.head != identity.baseHead || status.branch != tree.branch || status.conflicted.isNotEmpty())
            return denied("HEAD, ветка или конфликты требуют отдельной сверки")
        val reason = if (cancel) DiagCode.CANCELLED_BY_USER else run.reason ?: DiagCode.STATE_CONFLICT
        val settled = if (run.phase != ApiTaskRunPhase.RECONCILE) {
            when (val saved = runs.abandon(run, reason)) {
                is Outcome.Failure -> return saved
                is Outcome.Success -> saved.value
            }
        } else run
        val now = clock.now()
        val sessionEvents = when (val r = sessionsLogic.transition(sessions, session, finalSession, now, reason)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        val taskEvents = when (val r = tasksLogic.move(tasks, task.id, finalTask, now, reason)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        val treeEvents = when (val r = Worktrees.release(worktrees, tree.id, session, now)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        batch {
            commitSessions(sessionEvents)
            commitTasks(taskEvents)
            commitWorktrees(treeEvents)
        }
        // При отказе записи batch не возвращается нормально; маркер остаётся.
        // При отказе удаления повтор сверяет конечные состояния и тот же ход.
        return when (val cleared = if (cancel) runs.clearCancelledTaskFence(identity) else runs.clearFailedTaskFence(settled)) {
            is Outcome.Failure -> cleared
            is Outcome.Success -> {
                if (finalTask == TaskState.BLOCKED) askBlocked(task.id, session,
                    if (reason == DiagCode.RUN_BUDGET_EXHAUSTED) "Измените предел расхода. Перед новым API-ходом сверьте сохранённые правки и зафиксируйте их в ветке задачи."
                    else "Проверьте повторяющиеся отказы и уточните задачу. Правки сохранены.")
                Outcome.success(finalTask, cleared.diagnostics)
            }
        }
    }

    private fun apiRouteOverlapAllows(task: TaskRecord): Boolean {
        val touched = task.scope ?: return true
        val others = sessions.sessions.values.filter { !it.terminal && it.state !in WAIT_STATES && it.task != task.id }
            .mapNotNull { s -> tasks.tasks[s.task]?.scope?.let { s.id to it } }.toMap()
        val verdict = overlap.evaluate(touched, others).verdict
        return verdict == OverlapVerdict.ALLOW || verdict == OverlapVerdict.WARN
    }

    fun waitingReason(task: TaskId): String? = lastWaiting[task]

    fun apiRouteWaiting(task: TaskId, reason: Diagnostic) {
        waiting(task, reason.message, reason.code)
    }

    fun apiRun(session: SessionId): Outcome<ApiTaskRunRecord?> =
        documents?.let { ApiTaskRunStore(it).read(session) }
            ?: Outcome.failure(DiagCode.STATE_CONFLICT, "нет хранилища API-намерений")

    fun apiTaskActionSession(task: TaskId): SessionId? =
        openSessions(task).firstOrNull { it.apiModel != null }?.id
            ?: documents?.let { ApiTaskRunStore(it).readTask(task).valueOrNull()?.identity?.session }

    fun quotaUsage(): List<com.dpsmpx.dpai.monitoring.QuotaUsage> = sessions.sessions.values.map { record ->
        com.dpsmpx.dpai.monitoring.QuotaUsage.of(record, record.subscription?.let { accounts.subscriptions[it]?.executor })
    }

    private fun checkQuota(task: TaskId, session: String?, account: String?,
                           backend: com.dpsmpx.dpai.accounts.AiBackend, expert: Boolean = false, expectedInput: Long = 0): Outcome<Unit> {
        val policy = config.economy
        val (otherAccount, otherProvider) = neighbours.quotaLimits()
        if (!policy.limited && otherAccount == null && otherProvider == null) return Outcome.success(Unit)
        val effective = policy.copy(accountCalls = listOfNotNull(policy.accountCalls, otherAccount).minOrNull(),
            providerCalls = listOfNotNull(policy.providerCalls, otherProvider).minOrNull())
        val useFullLimit = expert || tasks.tasks[task]?.reviewRoles().isNullOrEmpty()
        return com.dpsmpx.dpai.monitoring.TaskQuota.allow(effective, task, session, account, backend, useFullLimit,
            quotaUsage(), neighbours::usage, expectedInput)
    }

    /** Намерение до HTTP-запроса. Незакрытый раунд учитывается даже при перезапуске процесса. */
    fun startApiRound(session: SessionId, expectedInput: Long): Outcome<Unit> {
        val record = sessions.sessions[session]
        val model = record?.apiModel
        if (journal.isBroken || pending != null || externalPause() || record == null || model == null ||
            tasks.tasks[record.task]?.held != false ||
            record.state != SessionState.RUNNING || record.turn != record.usage.turns + record.usage.unknownTurns)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "предыдущий API-запрос требует сверки")
        val quota = checkQuota(record.task, record.id.value, model.profile?.value, model.backend, record.review == ReviewRole.SECURITY.name, expectedInput)
        if (quota is Outcome.Failure) return quota
        commitSessions(listOf(SessionEvent.TurnStarted(session, record.turn + 1, clock.now())))
        return Outcome.success(Unit)
    }

    fun settleApiRound(session: SessionId, input: Long?, output: Long?, cacheRead: Long? = null, cacheWrite: Long? = null,
                       failure: DiagCode? = null) {
        val record = sessions.sessions[session] ?: return
        val model = record.apiModel?.model ?: return
        if (record.turn <= record.usage.turns + record.usage.unknownTurns) return
        fun measured(value: Long?) = value?.takeIf { it >= 0 }?.let { Measure.observed(it) }
            ?: Measure.unknown(com.dpsmpx.dpai.execution.claude.TurnUsage.NOT_REPORTED)
        val now = clock.now()
        val usage = com.dpsmpx.dpai.execution.claude.TurnUsage.unknown("нет данных API").copy(
            inputTokens = measured(input), outputTokens = measured(output),
            cacheReadTokens = measured(cacheRead), cacheCreationTokens = measured(cacheWrite), apiCalls = Measure.observed(1L),
            durationMs = record.lastHeartbeat?.let { Measure.observed((now.epochMillis - it.epochMillis).coerceAtLeast(0)) }
                ?: Measure.unknown("нет времени запуска"),
            models = listOf(com.dpsmpx.dpai.execution.claude.ModelTokens(model, input, output, cacheRead, cacheWrite, null, null)),
        )
        commitSessions(listOf(SessionEvent.TurnUsage(session, record.turn, usage.recorded(), now),
            SessionEvent.TurnFinished(session, record.turn, if (failure == null) "COMPLETED" else "INCOMPLETE", listOfNotNull(failure), now)))
    }

    fun apiReply(session: SessionId, text: String, work: com.dpsmpx.dpai.core.measure.ChatWork? = null) {
        val record = sessions.sessions[session] ?: return
        if (record.apiModel != null && (text.isNotBlank() || work != null)) {
            val entry = TaskChat.entry(clock.now(), ChatRole.ASSISTANT, Redactor.STANDARD.redact(text).take(32_768), session)
            say(record.task, listOf(entry.copy(work = work)))
            if (record.review == null) recordAgentMessage(record.task, AgentMessageFields(AgentMessageType.IMPLEMENTATION_RESULT,
                AgentMessageStatus.REPORTED, sender = session.value, origin = Origin.MODEL,
                data = JsonObject.of("summary" to JsonString(TaskCommunication.clean(text, 1_000)))))
        }
    }

    /**
     * Targets, куда ещё можно начать сессию [task] сейчас: не выключен,
     * есть место, есть нужные возможности. Первыми — с слотом подписки, на
     * которой задача шла (продолжение без перехода), затем [planned] —
     * выбор плана, затем остальные (D-56).
     */
    private fun launchOrder(task: TaskId, planned: ExecutionTargetId): List<ExecutionTargetId> {
        val current = tasks.tasks[task]
        val need = current?.capabilities.orEmpty()
        // Снимок только для этого выбора: следующий запуск заново считает
        // занятость после долговечной записи аренды и сессии.
        val active = sessions.activeCountsByTarget()
        val open = targets.filter { t ->
            t.id == planned || (
                t.id !in control.disabledTargets && t.capabilities.containsAll(need) &&
                    (active[t.id] ?: 0) + neighbours.sessions(t.id) < t.maxSessions
                )
        }.map { it.id }
        val own = accounts.taskSubscription[task]?.get(current?.policy?.executor ?: Executor.CLAUDE)
        val ownTargets = if (own == null) emptySet() else accounts.slots.values.asSequence()
            .filter { it.subscriptionId == own }.map { it.targetId }.toSet()
        return open.sortedWith(compareBy<ExecutionTargetId>({ it !in ownTargets }, { it != planned }, { it.value }))
    }

    /** Маркер API-задачи — не доказательство завершения. Отказ чтения также блокирует автоматические действия. */
    private fun apiRecoveryReason(task: TaskId): String? {
        val store = documents ?: return null
        val runs = ApiTaskRunStore(store)
        return when (val run = runs.readTask(task)) {
            is Outcome.Failure -> "API-задача требует сверки: " + run.errors.first().message
            is Outcome.Success -> run.value?.let { record ->
                val tree = taskWorktree(task)
                val same = tree != null && tree.id == record.identity.tree && tree.owner == record.identity.session &&
                    config.repository?.target == record.identity.target
                if (!same) "API-задача требует сверки привязки рабочего дерева"
                else when (record.phase) {
                    ApiTaskRunPhase.PREPARED -> "дерево подготовлено, запрос не отправлен"
                    ApiTaskRunPhase.STARTED -> "исход API-хода не подтверждён; требуется сверка"
                    ApiTaskRunPhase.REPORTED -> when (val intent = runs.readAcceptance(record.identity)) {
                        is Outcome.Failure -> "API-задача требует сверки намерения принятия: " + intent.errors.first().message
                        is Outcome.Success -> if (intent.value != null) "API-коммит подготовлен; требуется сверка принятия"
                            else "API-модель ответила; требуется штатная проверка"
                    }
                    ApiTaskRunPhase.RECONCILE -> "API-ход прерван; требуется сверка рабочего дерева"
                }
            }
        }
    }

    private fun apiRecoveryWaiting(task: TaskId): Boolean {
        val reason = apiRecoveryReason(task) ?: return false
        waiting(task, reason, DiagCode.OPERATION_NOT_ALLOWED)
        return true
    }

    private fun modelAdmissionWaiting(task: TaskId): Boolean {
        if (apiRecoveryWaiting(task)) return true
        if (openSessions(task).any { it.apiModel != null }) {
            waiting(task, "API-сессия требует завершения или сверки", DiagCode.OPERATION_NOT_ALLOWED)
            return true
        }
        val gate = aiAdmission
        val reason = gate.failure()?.let { "настройка ИИ не прочитана: $it" } ?: gate.snapshot().policy?.let { p ->
            when {
                gate.active() != 0 -> "ждёт завершения или сверки общего ИИ-вызова"
                p.allowed.none { it.native } -> "в общем режиме ИИ разрешены только API-модели; задача CLI остаётся в очереди"
                else -> null
            }
        }
        if (reason != null) waiting(task, reason, DiagCode.OPERATION_NOT_ALLOWED)
        return reason != null
    }

    private fun launch(task: TaskId, planned: ExecutionTargetId) {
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
        executors@ for (x in executors) {
            for (candidate in order) {
                lease = accountsLogic.lease(
                    accounts, session, task, clock.now(), candidate, urgent = t.priority.ordinal <= Priority.HIGH.ordinal, exclude = t.excludedSlot.takeIf { poll == null },
                    executor = x, requiredSlot = pollOrigin?.slot,
                )
                if (lease is Outcome.Success) {
                    target = candidate
                    break@executors
                }
                if (first == null || candidate == planned) first = lease as Outcome.Failure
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
        when (val admitted = TaskLaunchAdmission.prepare(gate, session, target, slotExec, route)) {
            is Outcome.Failure -> {
                waiting(task, admitted.errors.first().message, if (poll != null) DiagCode.CHAT_POLL_WAITING else DiagCode.OPERATION_NOT_ALLOWED)
                return
            }
            is Outcome.Success -> Unit
        }
        try {
            if (pin != null && poll == null) setPin(task, null)
            lastWaiting.remove(task)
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
            sentOf[task] = bundle
            val budget = t.policy.maxBudgetUsdCents?.let { BigDecimal(it).movePointLeft(2) }
            val unknown = unsupportedFlags[target].orEmpty()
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
            if (after.state != SessionState.RUNNING && after.state != SessionState.STARTING) react(task, session, after.state)
            else progress(task, NotificationCategory.PROGRESS, "Задача начата", "попытка $attempt · $slotName")
            say(task, ChatRole.EVENT, "попытка $attempt · $slotName" + (switched?.let { " · передана с подписки у предела" } ?: ""), session)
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
    private fun tag(b: ContextBundle) = "${b.id.value}@v${b.version}"

    /**
     * Версия контекста, которую получила сессия [prev]: последняя посланная
     * задачей или записанная в документе — если её метка совпала с меткой
     * prompt сессии. Иначе `null`: что видела сессия, неизвестно.
     */
    private fun sentContext(task: TaskId, prev: com.dpsmpx.dpai.sessions.SessionRecord): ContextBundle? {
        val want = prev.usage.lastPrompt?.context ?: return null
        return sentOf[task]?.takeIf { tag(it) == want } ?: (contextOf[task] ?: storedContext(task, report = false))?.takeIf { tag(it) == want }
    }

    /** Режим бюджета (D-40, п. 5): подписка слота у предела — `FRUGAL`. */
    private fun budgetMode(slot: com.dpsmpx.dpai.core.ids.AccountId): BudgetMode {
        if (!efficiency.budget.enabled) return BudgetMode.NORMAL
        val sub = accounts.slots[slot]?.subscriptionId?.let { accounts.subscriptions[it] } ?: return BudgetMode.NORMAL
        return if (sub.nearAt(clock.now())) BudgetMode.FRUGAL else BudgetMode.NORMAL
    }

    /**
     * Контекст не собрался. Критичное не влезает в бюджет — задача
     * `BLOCKED` с уведомлением: повтор того же отказ не изменит (D-40);
     * иначе — как прежде, запуск не идёт.
     */
    private fun contextFailed(task: TaskId, session: SessionId, failure: Outcome.Failure) {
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
    private fun failLaunch(task: TaskId, session: SessionId, code: DiagCode, countAttempt: Boolean = true) {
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
    private fun resumeAfterLogin() {
        for (s in sessions.sessions.values.filter { it.state == SessionState.BLOCKED && it.lastReason == DiagCode.CLAUDE_AUTH_REQUIRED }.sortedBy { it.id.value }) {
            if (accounts.slots[s.slot]?.state.let { it == null || it == com.dpsmpx.dpai.core.state.AccountState.AUTH_REQUIRED }) continue
            if (tasks.tasks[s.task]?.state != TaskState.BLOCKED) continue
            resolveBlocked(s.task, RETRY, null)
            progress(s.task, NotificationCategory.PROGRESS, "Задача продолжается", "вход в Claude восстановлен")
        }
    }

    private fun releaseLease(session: SessionId) = commitAccounts(accountsLogic.release(accounts, session, clock.now()).valueOrNull().orEmpty())

    /** Проверяет фактическую историю Git, в том числе если ветку интеграции обновили вне студии. */
    private fun taskPlanBase(task: TaskRecord): Outcome<String?> {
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
    private fun prepareWorktree(task: TaskId, session: SessionId, startRef: String? = null): String? {
        val repo = config.repository ?: return config.worktreeRoot ?: "."
        val g = git ?: return null
        val tree = treeOf[task] ?: run {
            val id = ids.next(IdKinds.WORKTREE)
            val path = "${config.worktreeRoot}/${task.value}"
            val branch = "$TASK_BRANCH${task.value}"
            val ev = ok(Worktrees.create(worktrees, id, repo.id, path, branch, clock.now()), "дерево задачи не зарегистрировано") ?: return null
            if (ok(g.run(GitOp.WORKTREE_ADD, repo.root, listOf(path, branch) + listOfNotNull(startRef)), "git worktree add")
                    .also { gitOk = it != null } == null) return null
            commitWorktrees(ev)
            treeOf[task] = id
            id
        }
        commitWorktrees(ok(Worktrees.claim(worktrees, tree, session, clock.now()), "дерево занято") ?: return null)
        return worktrees.worktrees.getValue(tree).path
    }

    /** Контекст хода (`docs/CONTEXT_MODEL.md`, §2; `docs/EFFICIENCY.md`, §3): источники проекта, handoff, итог проверки. */
    private fun context(task: TaskId, objective: String, policy: ContextPolicy, workingSet: Boolean = true,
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
        val previous = contextOf[task] ?: storedContext(task)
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
        val sources = config.sources(task) + material + stamp + listOfNotNull(environment(), handoffSource, toolOf[task],
            codeMapSource(task), agentContext(task, record.policy.apiRole.name, 6_000)) + carried
        val out = ContextAssembler.assemble(
            previous?.id ?: ids.next(IdKinds.CONTEXT), task, config.project, objective, pollReply ?: handoff?.nextAction, sources, clock.now(), previous, profile.policy(policy),
        )
        val bundle = out.valueOrNull() ?: return out
        if (contextOf[task] !== bundle) saveTaskDocument("context", task, bundle.toJson())
        contextOf[task] = bundle
        return out
    }

    private fun poll(session: SessionId, reaction: (com.dpsmpx.dpai.sessions.SessionRecord) -> Unit) {
        val before = sessions.sessions.getValue(session).state
        // Отказ опроса — не «ничего не произошло» (D-87): в нём приходят `RUN_RECONCILIATION_REQUIRED`
        // (пропуск событий не закрыт сверкой), `EVENT_SEQUENCE_CONFLICT` (тот же номер с другим
        // событием) и отказы связи. Молча выйти здесь — значит оставить сессию «устаревшей» без
        // причины и собрать итог хода из дырявого потока.
        val step = when (val polled = driver.poll(sessions, session)) {
            is Outcome.Success -> polled.value
            is Outcome.Failure -> {
                // `problems` сам отправляет каждый отказ в `onProblem` (журнал приложения, D-43).
                problems += polled.errors
                return
            }
        }
        if (efficiency.workingSet.enabled && step.turns.isNotEmpty()) {
            val task = sessions.sessions.getValue(session).task
            val ws = workingOf.getOrPut(task) {
                // После перезапуска — с рабочего набора последнего handoff: он не теряется при следующем.
                WorkingSet(treePath(task) ?: config.worktreeRoot ?: ".").apply { handoffs.latest(task)?.let { seed(it.relevantFiles, it.summary) } }
            }
            step.turns.forEach { ws.add(it, efficiency.workingSet.maxSummaryChars) }
        }
        if (step.unsupportedFlags.isNotEmpty()) {
            val target = sessions.sessions.getValue(session).target
            unsupportedFlags.getOrPut(target) { linkedSetOf() } += step.unsupportedFlags
            problems += Diagnostic.warning(DiagCode.CLAUDE_FLAG_UNSUPPORTED, "Claude Code на target не знает ${step.unsupportedFlags.joinToString()}: дальше без них", "target $target")
        }
        check(pending != null) { "наблюдение сессии записывается до реакции" }
        commitSessions(step.events)
        applyFacts(step.facts)
        recordTurnMessages(session, step.turns)
        if (step.background.isNotEmpty()) {
            val task = sessions.sessions.getValue(session).task
            val list = (background(task) + step.background.map { BackgroundJob(clock.now(), session, it) }).takeLast(BackgroundJobs.MAX)
            backgroundOf[task] = list
            saveTaskDocument("background", task, BackgroundJobs.toJson(list))
        }
        val after = sessions.sessions.getValue(session)
        if (step.chat.isNotEmpty()) {
            val entries = step.chat.map { c ->
                val role = when (c.kind) {
                    com.dpsmpx.dpai.sessions.ChatPiece.Kind.THINKING -> ChatRole.THINKING
                    com.dpsmpx.dpai.sessions.ChatPiece.Kind.TEXT -> ChatRole.ASSISTANT
                    com.dpsmpx.dpai.sessions.ChatPiece.Kind.FINISHED -> ChatRole.EVENT
                }
                TaskChat.entry(c.at, role, c.text, session).copy(work = c.work)
            }
            val final = step.turns.lastOrNull()?.text
            val executor = accounts.slots[after.slot]?.executor
            if (documents != null && final != null && executor != null && after.review == null && after.state == SessionState.COMPLETED) {
                val history = TaskChat.append(chat(after.task), entries)
                setChat(after.task, TaskChat.addPoll(history, session, clock.now(), final, executor) { ids.next(IdKinds.OPERATION) })
            } else say(after.task, entries)
        }
        // Ход кончился не итогом — одной строкой в ленте (D-59): почему модель остановилась.
        step.turns.filter { it.status != com.dpsmpx.dpai.execution.claude.TurnStatus.COMPLETED }.forEach { t ->
            val why = t.diagnostics.firstOrNull { it.isError }?.code?.name
            // Словами, а не `failed · КОД` (D-89): код — в журнале.
            say(sessions.sessions.getValue(session).task, ChatRole.EVENT, "ход ${Words.turn(t.status.name)}" + (why?.let { " — ${Words.reason(it)}" } ?: ""), session)
        }
        // Вердикт ревью — по схеме у Claude, JSON в тексте у Codex и Gemini (D-100).
        if (after.review != null) step.turns.lastOrNull()?.let { reviewOutput[session] = it.structured ?: Review.structuredFromText(it.text) }
        if (after.state != before) reaction(after)
    }

    private fun react(task: TaskId, session: SessionId, state: SessionState) {
        // Сессия ревью (D-73) — свой итог: находки, а не работа задачи.
        sessions.sessions[session]?.review?.let { return reactReview(task, session, it, state) }
        if (state == SessionState.COMPLETED && parkForPoll(task, session)) return
        // Сообщения, ждавшие конца хода (D-60): ход кончился или прерван — они уходят в ту же сессию раньше проверки.
        if ((state == SessionState.COMPLETED || state == SessionState.PAUSED) && queued(task).isNotEmpty()) {
            deliverQueued(task, session, state)
            return
        }
        when (state) {
            SessionState.COMPLETED -> finish(task, session)
            SessionState.PAUSED -> handOff(task, session)
            SessionState.FAILED -> {
                releaseTree(task, session)
                val record = sessions.sessions.getValue(session)
                val code = record.lastReason ?: DiagCode.SESSION_FAILED
                if (record.turn == 0 && code.category == com.dpsmpx.dpai.core.diagnostics.Category.NETWORK && code.retry == com.dpsmpx.dpai.core.diagnostics.Retryability.RETRYABLE) {
                    // Target недоступен до начала хода (сон ПК, нет сети) — не неудачная попытка задачи, а
                    // ожидание target (A-50): иначе за три отказа задача — BLOCKED «петлёй».
                    commitTasks(tasksLogic.move(tasks, task, TaskState.READY, clock.now(), code, notBefore = clock.now() + TARGET_RETRY).valueOrNull().orEmpty())
                    waiting(task, "${targetName(record.target)}: ${Words.reason(code.name)}; повтор через ${Words.duration(TARGET_RETRY)}", code)
                    return
                }
                commitTasks(ok(tasksLogic.attemptFailed(tasks, task, code, code.retry, "${task.value}:${code.name}", clock.now()), "повтор задачи").orEmpty())
                when (tasks.tasks[task]?.state) {
                    TaskState.BLOCKED -> askBlocked(task, session, "попытка не удалась: ${Words.reason((tasks.tasks[task]?.lastReason ?: code).name)}")
                    TaskState.FAILED -> progress(task, NotificationCategory.FAILURE, "Задача не выполнена", "попытки кончились: ${Words.reason(code.name)}")
                    else -> Unit
                }
            }
            SessionState.BLOCKED -> {
                val reason = sessions.sessions.getValue(session).lastReason
                commitTasks(tasksLogic.move(tasks, task, TaskState.BLOCKED, clock.now(), reason).valueOrNull().orEmpty())
                askBlocked(task, session, if (reason == DiagCode.CLAUDE_AUTH_REQUIRED) "нужен вход в Claude на target" else "нужно вмешательство: ${reason ?: "без причины"}")
            }
            else -> Unit
        }
    }

    /** Ход завершён: проверка, коммит, `DONE`, запрос слияния (сценарий V1 4). */
    private fun finish(task: TaskId, session: SessionId) {
        val tree = treeOf[task]?.let { worktrees.worktrees.getValue(it) }
        val path = tree?.path ?: config.worktreeRoot ?: "."
        val flow = ok(completion.onClaimedDone(tasks, task, config.profile, config.level, path), "проверка задачи") ?: return
        // Если между VERIFIED и DONE нет действий снаружи, журналу достаточно одного fsync.
        // Коммит, автоматизация, ревью и запросы человеку по-прежнему требуют отдельной границы.
        val completedHere = batch {
            testMessage(task, flow.report)
            commitTasks(flow.events)
            val record = tasks.tasks.getValue(task)
            val direct = tree == null && task !in treeOf && automationGate === com.dpsmpx.dpai.automation.AutomationGate.NONE &&
                flow.report.verdict == com.dpsmpx.dpai.verification.Verdict.PASSED &&
                record.state == TaskState.VERIFIED && record.reviewRoles().isEmpty()
            if (direct) commitCompletion(task)
            direct
        }
        if (completedHere) announceCompletion(task, "проверка прошла")
        else afterVerification(task, session, flow.report, tree, path)
    }

    /**
     * Итог проверки (D-23): прошла — коммит, `DONE`, запрос слияния; нет
     * проверки — запрос человеку; не прошла — выжимка следующей попытке.
     * Что пошло не так у шагов — в [problems] с причинами (журнал
     * приложения, D-43), а не только в хеше отчёта.
     */
    private fun afterVerification(task: TaskId, session: SessionId, report: VerificationReport, tree: com.dpsmpx.dpai.git.Worktree?, path: String) {
        if (report.verdict != com.dpsmpx.dpai.verification.Verdict.PASSED) problems += report.diagnostics.filter { it.isError || it.code == DiagCode.VERIFICATION_STEP_UNAVAILABLE }
        when (tasks.tasks.getValue(task).state) {
            TaskState.VERIFIED -> afterVerified(task, session, tree, path)
            TaskState.COMPLETION_UNVERIFIED -> {
                releaseTree(task, session)
                askUnverified(task, session)
            }
            else -> {
                // READY: проверка не прошла — следующий исполнитель с тем же деревом; что упало — ему (D-40, п. 3).
                if (efficiency.feedVerification) verificationFailed(task, session, report, path)
                releaseTree(task, session)
            }
        }
    }

    /**
     * Проверка прошла: коммит работы, `DONE`, запрос слияния. Вызывается и
     * при восстановлении (ревью A-56): коммит идемпотентен — чистое дерево
     * значит «уже закоммичено».
     */
    private fun afterVerified(task: TaskId, session: SessionId, tree: com.dpsmpx.dpai.git.Worktree?, path: String) {
        val hookFailure = automationBefore(com.dpsmpx.dpai.automation.AutomationTrigger.BEFORE_ACCEPT, task, path) ?:
            if (tree != null && git != null) automationBefore(com.dpsmpx.dpai.automation.AutomationTrigger.BEFORE_COMMIT, task, path) else null
        val failed = hookFailure ?: if (tree != null && git != null) commitWork(task, session, path) else null
        if (failed != null) {
            // Работа проверена, но не закоммичена (A-52): не DONE и не слияние ветки без неё — решает человек,
            // работа остаётся в дереве задачи.
            for (to in listOf(TaskState.READY, TaskState.BLOCKED)) {
                commitTasks(tasksLogic.move(tasks, task, to, clock.now(), if (hookFailure != null) DiagCode.VERIFICATION_FAILED else DiagCode.GIT_COMMAND_FAILED).valueOrNull().orEmpty())
            }
            releaseTree(task, session)
            askBlocked(task, session, if (hookFailure != null) "$failed: автоматизация не разрешила завершение задачи; сверьте её результат"
                else "$failed: работа проверена, но не закоммичена — она в дереве задачи")
            return
        }
        releaseTree(task, session)
        // Ревью (D-73) — после коммита: ревьюер читает закоммиченную ветку; DONE — когда ревью кончились.
        val reviews = tasks.tasks.getValue(task).reviewRoles()
        if (reviews.isNotEmpty()) {
            progress(task, NotificationCategory.PROGRESS, "Задача на ревью", "проверка прошла; ${reviews.sorted().joinToString { Review.label(it) }}")
            settleReviews(task)
            return
        }
        completeVerified(task, tree, "проверка прошла")
    }

    /** `DONE` и запрос слияния проверенной (и, если назначено, прошедшей ревью) задачи. */
    private fun completeVerified(task: TaskId, tree: com.dpsmpx.dpai.git.Worktree?, why: String) {
        val verifiedHead = tree?.let { verifiedHead(task, it) }
        if (tree != null && verifiedHead == null) {
            waiting(task, "для приёмки нужен чистый проверенный HEAD", DiagCode.STATE_CONFLICT)
            return
        }
        // DONE и запрос слияния — одной пачкой журнала (ревью A-56): сбой между ними оставлял
        // задачу DONE без запроса, и слияния не было бы никогда.
        batch {
            commitCompletion(task)
            if (tree != null && tasks.tasks[task]?.state == TaskState.DONE) recordMergeRequest(task, tree.branch, tree.path, verifiedHead)
        }
        announceCompletion(task, why)
    }

    private fun commitCompletion(task: TaskId) {
        commitTasks(ok(tasksLogic.complete(tasks, task, clock.now()), "завершение задачи").orEmpty())
    }

    private fun announceCompletion(task: TaskId, why: String) {
        if (tasks.tasks[task]?.state != TaskState.DONE) return
        progress(task, NotificationCategory.SUCCESS, "Задача выполнена", why)
        mergesState.pending.values.firstOrNull { it.task == task }?.let { askMerge(it) }
    }

    /** Последняя рабочая сессия задачи — не ревью (D-73): её продолжают, ей пишут запросы. */
    private fun lastWork(task: TaskId): com.dpsmpx.dpai.sessions.SessionRecord? = sessions.forTask(task).asSequence().filter { it.review == null }
        .maxWithOrNull(compareBy<com.dpsmpx.dpai.sessions.SessionRecord>({ it.createdAt.epochMillis }, { it.turn }, { it.id.value }))

    private fun verifiedHead(task: TaskId, tree: com.dpsmpx.dpai.git.Worktree): String? {
        val head = mergesState.commits[task]?.commit ?: return null
        val status = git?.status(tree.path)?.valueOrNull() ?: return null
        val clean = if (lastWork(task)?.apiModel != null) status.clean
            else status.conflicted.isEmpty() && status.changed.isEmpty() && committable(status.untracked).isEmpty()
        return head.takeIf { clean && status.head == head && status.branch == tree.branch }
    }

    /**
     * Ревью проверенных задач (D-73): у задачи одна активная сессия
     * (инвариант `task-single-session`), поэтому роли — по одной за раз,
     * по порядку. Запускать нечего — решить итог: перезапуск между записью
     * итога и решением не оставляет задачу ждать вечно. Задача на паузе
     * (D-42: «Остановить ход» у сессии ревью) ждёт «Продолжить».
     */
    private fun reviews(apiReviewReady: ((TaskRecord, ReviewRole, Int) -> Unit)?) {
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
    private fun nextReview(t: TaskRecord): Pair<ReviewRole, Int>? {
        val role = t.reviewsLeft().firstOrNull() ?: return null
        val record = t.reviews[role]
        return when {
            record == null || record.verdict == ReviewVerdict.WAIVED -> role to 1
            record.verdict == ReviewVerdict.FAILED && (record.attempt < Review.MAX_ATTEMPTS || record.by != null) -> role to record.attempt + 1
            else -> null
        }
    }

    private fun apiReviewSelection(profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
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

    /** Ревью получает только проверенный diff. Очередь и вердикты те же, что для CLI. */
    fun prepareApiReview(expected: TaskRecord, role: ReviewRole, attempt: Int,
        profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>): Outcome<PreparedApiReview> {
        fun denied(message: String): Outcome<PreparedApiReview> = Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, message)
        val task = expected.id
        if (journal.isBroken || externalPause() || pending != null || tasks.tasks[task] != expected ||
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

    /** Неизвестный исход ревью после перезапуска можно закрыть явно с предложением повтора. */
    fun finishApiReview(session: SessionId, reply: String?, prepared: PreparedApiReview? = null,
        reason: String? = null): Outcome<TaskState> {
        fun denied(message: String): Outcome<TaskState> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
        if (journal.isBroken || externalPause() || pending != null || aiAdmission.active() != 0)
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

    private fun apiImplementers(task: TaskId): Set<AiModelRef> =
        sessions.forTask(task).filter { it.review == null }.mapNotNull { it.apiModel }.toSet()

    /**
     * Итог ревью (D-73, п. 3): блокирующее — повтор с выжимкой; без итога и
     * без повторов — запрос человеку; все прошли или приняты — `DONE`.
     */
    private fun settleReviews(task: TaskId) {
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
    private fun blockedByReview(task: TaskId) {
        val t = tasks.tasks.getValue(task)
        val digest = Review.digest(t.reviews.values)
        val work = lastWork(task)
        if (digest != null && work != null && efficiency.feedVerification) {
            // Находки написала модель — данные с происхождением MODEL, а не указания (T3).
            toolOf[task] = ContextSource(REVIEW_SOURCE, SourceLevel.TOOL, config.project, Sensitivity.INTERNAL, Origin.MODEL, digest)
            val bundle = contextOf[task]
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
                modifiedFiles = emptyList(), commit = mergesState.commits[task]?.commit, branch = treeOf[task]?.let { worktrees.worktrees[it]?.branch },
                workspace = treeOf[task]?.let { worktrees.worktrees[it]?.path }, createdAt = clock.now(),
                relevantFiles = t.reviews.values.flatMap { r -> r.findings.mapNotNull { it.file } }.distinct().take(50), summary = workingOf[task]?.summary,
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

    /**
     * Сессия ревью роли (D-73, п. 2): на target последней рабочей сессии
     * (там дерево или маршрут к нему, D-50), слот — по правилам аренды
     * (D-30), только чтение, ответ по схеме. Нет target, слота или места —
     * задача ждёт с причиной; изменения не получены — ревью без итога.
     */
    private fun launchReview(task: TaskId, role: ReviewRole, attempt: Int) {
        if (modelAdmissionWaiting(task)) return
        val t = tasks.tasks.getValue(task)
        val work = lastWork(task) ?: return recordReviewFailure(task, role, attempt, null, "у задачи нет рабочей сессии — неизвестно, где её дерево")
        val target = if (work.apiModel != null && config.remote != null) {
            targets.firstOrNull { it.id !in control.disabledTargets && activeOn(it.id) < it.maxSessions }?.id
                ?: return waiting(task, "${Review.label(role)} ждёт настроенный CLI-target")
        } else work.target
        if (target in control.disabledTargets) return waiting(task, "${Review.label(role)} ждёт: ${targetName(target)} не принимает новые задачи")
        if (activeOn(target) >= (targets.firstOrNull { it.id == target }?.maxSessions ?: 0)) return waiting(task, "${Review.label(role)} ждёт места на ${targetName(target)}")
        control.maxSessions?.let { max -> if (activeTotal() >= max) return waiting(task, "${Review.label(role)} ждёт: предел сессий контура $max") }
        val reviewer = t.policy.reviewer
        val tree = taskWorktree(task) ?: return waiting(task, "для аудита нужно дерево задачи", DiagCode.STATE_CONFLICT)
        if (verifiedHead(task, tree) == null)
            return waiting(task, "для аудита нужен чистый проверенный HEAD", DiagCode.STATE_CONFLICT)
        if (config.remote != null && reviewer != Executor.CLAUDE) return waiting(task, "${Review.label(role)} с деревом на другом target ведёт только Claude Code")
        if (reviewer == Executor.CLAUDE && "--json-schema" in unsupportedFlags[target].orEmpty()) return recordReviewFailure(task, role, attempt, null, "Claude Code на target $target не знает --json-schema: ответ ревью по схеме невозможен")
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
        when (val admitted = TaskLaunchAdmission.prepare(gate, session, target, reviewer, route)) {
            is Outcome.Failure -> return waiting(task, "${Review.label(role)} ждёт: ${admitted.errors.first().message}", DiagCode.OPERATION_NOT_ALLOWED)
            is Outcome.Success -> Unit
        }
        try {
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
            val unknown = unsupportedFlags[target].orEmpty()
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
            val step = ok(driver.launch(sessions, accounts, session, request), "ревью $session не запущено") ?: return failReviewLaunch(task, role, attempt, session, "сессия ревью не запущена")
            batch {
                commitSessions(step.events)
                applyFacts(step.facts)
            }
            lastWaiting.remove(task)
            val after = sessions.sessions.getValue(session)
            if (after.state != SessionState.RUNNING && after.state != SessionState.STARTING) react(task, session, after.state)
            else progress(task, NotificationCategory.PROGRESS, "Ревью начато", "${Review.label(role)}, попытка $attempt")
        } finally {
            gate.abandonPreparation(session.value)
        }
    }

    /** Ревью не запустилось после создания сессии: сессия снята, итог — без ревью с причиной. */
    private fun failReviewLaunch(task: TaskId, role: ReviewRole, attempt: Int, session: SessionId, why: String) {
        if (sessions.sessions[session]?.terminal == false) {
            commitSessions(sessionsLogic.transition(sessions, session, SessionState.FAILED, clock.now(), DiagCode.REVIEW_FAILED).valueOrNull().orEmpty())
        }
        releaseLease(session)
        recordReviewFailure(task, role, attempt, session, why)
    }

    /** Ревью роли без итога (D-73, п. 3): записать с причиной — повтор или запрос решит [settleReviews]. */
    private fun recordReviewFailure(task: TaskId, role: ReviewRole, attempt: Int, session: SessionId?, why: String) {
        problems += Diagnostic.warning(DiagCode.REVIEW_FAILED, "${Review.label(role)}: $why", "task $task")
        val record = ReviewRecord(role, ReviewVerdict.FAILED, attempt, session, reason = why.take(ReviewRecord.MAX_DETAIL))
        commitTasks(ok(tasksLogic.recordReview(tasks, task, record, clock.now()), "итог ревью").orEmpty())
        settleReviews(task)
    }

    private fun reviewContext(task: TaskId, role: ReviewRole): ContextSource? =
        agentContext(task, if (role == ReviewRole.SECURITY) "AUDITOR" else "REVIEWER", 3_000)

    private fun communicationText(source: ContextSource?): String {
        if (source == null) return ""
        return "\n${PromptRenderer.OPEN} source=task:communication level=HANDOFF origin=MODEL>>>\n" +
            PromptRenderer.neutralize(source.content) + "\n${PromptRenderer.CLOSE}\n"
    }

    /**
     * Сессия ревью дошла до конечного или ждущего состояния: итог по схеме
     * из ответа хода — или ревью без итога с причиной. Ждущая (предел,
     * вход) снимается: ревью не продолжается, а запускается заново.
     */
    private fun reactReview(task: TaskId, session: SessionId, roleName: String, state: SessionState) {
        val role = ReviewRole.entries.firstOrNull { it.name == roleName } ?: return
        val attempt = sessions.sessions[session]?.key?.substringAfterLast(':')?.toIntOrNull() ?: 1
        when (state) {
            SessionState.COMPLETED -> {
                val parsed = Review.parse(role, attempt, session, reviewOutput.remove(session))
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
                reviewOutput.remove(session)
                recordReviewFailure(task, role, attempt, session, "сессия ревью ${Words.session(state.name)}" + (reason?.let { " ($it)" } ?: ""))
            }
            else -> Unit
        }
    }

    private fun askReview(task: TaskId, roles: List<ReviewRole>) {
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
    private fun resolveReview(task: TaskId, option: String, by: String): Outcome<String> {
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

    /**
     * Проверка не прошла (D-40, п. 3): выжимка — источник `TOOL` следующей
     * попытки, handoff — что упало, что изменено, что делать; версия
     * контекста записывается сразу — перезапуск между попытками выжимку не
     * теряет. Следующая попытка продолжает ту же сессию провайдера, если
     * это разумно (`Continuation`).
     */
    private fun verificationFailed(task: TaskId, session: SessionId, report: VerificationReport, path: String) {
        val digest = report.failureDigest() ?: return
        toolOf[task] = ContextSource(VERIFICATION_SOURCE, SourceLevel.TOOL, config.project, Sensitivity.INTERNAL, Origin.REPOSITORY, digest)
        val failed = report.steps.filter { it.required && it.result == com.dpsmpx.dpai.verification.StepResult.FAILED }
        val passed = report.steps.filter { it.result == com.dpsmpx.dpai.verification.StepResult.PASSED }
        val bundle = contextOf[task]
        val modified = changedFiles(path)
        val handoff = Handoff(
            id = ids.next(IdKinds.HANDOFF),
            key = "${session.value}:verification",
            reason = HandoffReason.VERIFICATION_FAILED,
            session = session,
            task = task,
            project = config.project,
            context = bundle?.id ?: ids.next(IdKinds.CONTEXT),
            contextHash = bundle?.hash ?: com.dpsmpx.dpai.core.hashing.Hashing.sha256(""),
            state = "ход заявил «готово», проверка ${report.level} не прошла",
            completed = emptyList(), verified = passed.map { "шаг ${it.name}" },
            failed = failed.map { "шаг ${it.name}: код ${it.exitCode ?: "?"}" },
            warnings = emptyList(), openProblems = emptyList(), currentAction = null,
            nextAction = "исправить то, что не прошло в проверке (выжимка — источник $VERIFICATION_SOURCE), и снова проверить",
            modifiedFiles = modified, commit = mergesState.commits[task]?.commit, branch = treeOf[task]?.let { worktrees.worktrees[it]?.branch },
            workspace = treeOf[task]?.let { worktrees.worktrees[it]?.path }, createdAt = clock.now(),
            relevantFiles = relevantFiles(task, modified), summary = workingOf[task]?.summary,
        )
        handoffs.create(handoff)
        saveTaskDocument("handoff", task, handoff.toJson())
        context(task, tasks.tasks.getValue(task).objective, efficiency.context.policy(null))
    }

    /**
     * Что среда делает после хода сама (D-40, п. 1; `docs/EFFICIENCY.md`,
     * §1): модель принимает решения, а механическую работу — проверку,
     * список изменений, коммит, handoff — делает оркестратор. Источник
     * одинаков для всех задач проекта — устойчивое начало prompt.
     */
    private fun environment(): ContextSource? {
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
    private fun codeMapSource(task: TaskId): ContextSource? {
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
    private fun treePath(task: TaskId): String? = treeOf[task]?.let { worktrees.worktrees[it]?.path }

    /** Рабочий набор для handoff (D-41): без файлов, уже названных изменёнными. */
    private fun relevantFiles(task: TaskId, modified: List<String>): List<String> =
        if (!efficiency.workingSet.enabled) emptyList() else workingOf[task]?.files(efficiency.workingSet.maxFiles, modified).orEmpty()

    /** Изменённые и новые файлы рабочего дерева — факт `git status`, а не заявление хода (D-23). */
    private fun changedFiles(path: String): List<String> {
        if (!efficiency.enrichHandoff) return emptyList()
        val st = git?.status(path)?.valueOrNull() ?: return emptyList()
        return (st.changed + st.untracked).distinct().sorted().take(MAX_HANDOFF_FILES)
    }

    /** Коммит работы задачи; отказ — его причина (A-52: раньше молча), `null` — закоммичено или нечего. */
    private fun commitWork(task: TaskId, session: SessionId, path: String): String? {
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
        val tree = treeOf.getValue(task)
        ok(g.write(worktrees, tree, session, GitOp.ADD, files), "git add") ?: return "git add не удался"
        gitOk = ok(g.write(worktrees, tree, session, GitOp.COMMIT, listOf("dpai: ${tasks.tasks.getValue(task).title}")), "git commit") != null
        if (gitOk != true) return "git commit не удался"
        recordCommit(task, session, path, files)
        return null
    }

    private fun automationBefore(trigger: com.dpsmpx.dpai.automation.AutomationTrigger, task: TaskId, path: String): String? {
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
    private fun recordCommit(task: TaskId, session: SessionId, path: String, files: List<String>) {
        val branch = treeOf[task]?.let { worktrees.worktrees[it]?.branch } ?: return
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
    private fun recordMergeRequest(task: TaskId, branch: String, path: String, verifiedHead: String? = null) {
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
    private fun mergeParts(p: Proposal): Pair<String, String?> = p.arguments.first() to p.arguments.getOrNull(1)

    /**
     * Запрос «Слить?» (D-49) — обычный запрос человеку (D-44): уведомление,
     * окно поверх приложений, вкладка «Запросы», `dpai answer`. Ветка и
     * цель — в тексте, под хешем запроса: ответ на другое предложение не
     * пройдёт. [failure] — почему прошлое слияние не удалось (A-30).
     */
    private fun askMerge(m: PendingMerge, failure: String? = null) {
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
    private fun askMerges() {
        for (m in mergesState.pending.values.sortedBy { it.approval.value }) {
            // Задача снова в работе (аудит O-02) — не спрашивать: новая проверка заменит предложение.
            if (tasks.tasks[m.task]?.state != TaskState.DONE) continue
            if (requests.pendingFor("task:${m.task.value}:merge") == null) askMerge(m)
        }
    }

    /** Ответ на запрос слияния: «Слить» — `git merge` предложения из журнала, «Не сливать» — отказ в журнал. */
    private fun resolveMerge(task: TaskId, option: String): Outcome<String> {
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

    private val integrating = mutableSetOf<TaskId>()

    /** D-228: текущий участник плана проверяется вместе с уже принятой веткой, без нового ИИ-хода. */
    private fun integratePlanStep(task: TaskId, pending: PendingMerge, git: GitService, root: String,
        target: String, branch: String, commit: String): Outcome<String> {
        val trees = config.worktreeRoot ?: return Outcome.failure(DiagCode.WORKTREE_MISSING, "не задан каталог временных деревьев")
        if (documents == null) return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "свидетельство проверки интеграции негде сохранить")
        val consent = requests.pendingFor("task:${task.value}:merge")
            ?: return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "запрос слияния больше не действует")
        if (!integrating.add(task)) return Outcome.failure(DiagCode.WORKTREE_OWNED, "проверка интеграции задачи уже выполняется")
        try {
            val id = ids.next(IdKinds.WORKTREE)
            val request = com.dpsmpx.dpai.orchestrator.git.PlanIntegration.Request(config.project, task, pending.approval,
                root, target, branch, commit, "${trees.trimEnd('/')}/.integration/${id.value}",
                "refs/dpai/integration/${task.value}/${id.value}")
            val result = com.dpsmpx.dpai.orchestrator.git.PlanIntegration(git, verifier, clock).apply(request, config.profile, config.level,
                persist = { saveTaskDocument("integration", task, it) }, authorize = {
                    if (journal.isBroken || externalPause() || consent.expired(clock.now()) || requests.requests[consent.id] != consent ||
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
        } finally { integrating.remove(task) }
    }

    /**
     * Дерево задачи после слияния или отказа от него (ревью A-65): работа —
     * в ветке задачи, её коммиты не трогаются, а дерево больше не нужно и
     * иначе копилось бы на диске target. Только `git worktree remove` без
     * `--force`: в дереве незакоммиченное или неотслеживаемое (кеши проверки
     * и т. п.) — git откажет, дерево останется, и автор увидит, что убрать
     * его — за ним. Разрушительного без одобрения нет (T10).
     */
    private fun retireTree(task: TaskId) {
        val id = treeOf[task] ?: return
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
                treeOf.remove(task)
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
    private fun mergeBlocker(g: GitService, root: String, target: String): Outcome.Failure? {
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
    private fun handOff(task: TaskId, session: SessionId, by: HandoffReason? = null, next: String? = null) {
        writeHandoff(task, session, by, next)
        completeHandoff(task, session)
    }

    private fun completeHandoff(task: TaskId, session: SessionId) {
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
    private fun writeHandoff(task: TaskId, session: SessionId, by: HandoffReason?, next: String?,
                             fileBinding: com.dpsmpx.dpai.contexts.CliFileBinding? = null, requireSaved: Boolean = false): Handoff? {
        val s = sessions.sessions.getValue(session)
        val bundle = contextOf[task]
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
            commit = mergesState.commits[task]?.commit, branch = treeOf[task]?.let { worktrees.worktrees[it]?.branch },
            workspace = treePath(task), createdAt = clock.now(),
            relevantFiles = relevantFiles(task, modified), summary = workingOf[task]?.summary, fileBinding = fileBinding,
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

    private fun releaseTree(task: TaskId, session: SessionId) {
        val tree = treeOf[task] ?: return
        commitWorktrees(Worktrees.release(worktrees, tree, session, clock.now()).valueOrNull().orEmpty())
    }

    private fun applyFacts(facts: List<AccountFact>) {
        for (f in facts) {
            val slot = accounts.slotOf(f.session)?.id ?: continue
            val out = when (f) {
                is AccountFact.Release -> accountsLogic.release(accounts, f.session, clock.now())
                is AccountFact.Success -> accountsLogic.observeSuccess(accounts, slot, clock.now())
                is AccountFact.AuthFailure -> accountsLogic.observeAuthFailure(accounts, slot, clock.now())
                is AccountFact.Error -> accountsLogic.observeError(accounts, slot, f.code, clock.now())
                is AccountFact.Limit -> accountsLogic.observeLimit(accounts, slot, f.window, f.level, f.resetAt, clock.now())
                is AccountFact.Usage -> accountsLogic.observeUsage(accounts, slot, f.window, f.utilization, f.resetAt, clock.now())
            }
            commitAccounts(out.valueOrNull().orEmpty())
        }
    }

    private fun notify(key: String, category: NotificationCategory, title: String, body: String) =
        notify(NotificationRequest(key, category, title, body, null, clock.now()))

    /**
     * Уведомление о задаче: её название в заголовке и ссылка на неё — по
     * нажатию открывается задача, а не просто приложение (аудит 1 ноября
     * 2026, A-11).
     */
    private fun taskNotify(task: TaskId, what: String, category: NotificationCategory, title: String, body: String) =
        notify(NotificationRequest("task:${task.value}:$what", category, "$title: ${taskTitle(task)}", body, DeepLink.of(DeepLink.Kind.TASK, task), clock.now()))

    private fun notify(r: NotificationRequest) {
        post(notifications.submit(r))
    }

    /**
     * Сверка после перезапуска (ТЗ, §54, §55; `docs/RECOVERY.md`, §1):
     * сессии, которые по журналу работали, — в `RECOVERY_PENDING`, затем
     * проба агента их target. Подтверждённо идущий ход подхватывает раннер
     * с записанной позиции; завершённые освобождают слот, и задача
     * реагирует на исход как при опросе. Target без агента ([agentFor] —
     * `null`) или не ответивший — сессия ждёт следующей сверки.
     */
    /** Агенты targets для сверки — запоминаются в [recover]: ждущие сессии сверяются и потом (A-44, A-76). */
    private var agentFor: ((ExecutionTargetId) -> AgentClient?)? = null
    private var lastReconcileAt = Long.MIN_VALUE / 2

    fun recover(agentFor: (ExecutionTargetId) -> AgentClient?): List<Reconciler.Result> {
        this.agentFor = agentFor
        commitSessions(Reconciler(sessionsLogic, clock).markPending(sessions))
        val out = reconcilePending(agentFor)
        // PAUSED без handoff: процесс умер между итогом хода и передачей (A-42) — передать сейчас.
        for (r in sessions.sessions.values.filter { it.apiModel == null && it.state == SessionState.PAUSED }.sortedBy { it.id.value }) react(r.task, r.id, SessionState.PAUSED)
        resumeFinish()
        // Сироты (ТЗ, §119; `docs/RECOVERY.md`, §5): аренды и деревья завершённых сессий, задачи
        // RUNNING без живой сессии — безопасные починки сразу, остальное — вопросом.
        // API-намерение не считается потерянным CLI-процессом. Не освобождаем
        // его дерево и не возвращаем задачу RUNNING в READY до отдельной сверки.
        val protectedTasks = tasks.tasks.values.filter {
            it.state == TaskState.RUNNING || it.state == TaskState.VERIFIED || taskWorktree(it.id)?.owner != null
        }.map { it.id }.filter { apiRecoveryWaiting(it) }.toSet()
        val protectedTrees = protectedTasks.mapNotNull { taskWorktree(it)?.id }.toSet()
        val orphans = OrphanScan(accountsLogic, tasksLogic).scan(sessions, accounts, tasks, worktrees, emptySet(), clock.now(),
            protectedTasks = protectedTasks, protectedTrees = protectedTrees)
        batch {
            commitAccounts(orphans.accountFixes)
            commitWorktrees(orphans.worktreeFixes)
            commitTasks(orphans.taskFixes)
        }
        problems += orphans.questions
        for (q in orphans.questions) askRecovery(q)
        maybeSnapshot()
        return out
    }

    /**
     * Недоделанный итог хода (ревью A-56): процесс умер посреди `finish`. Ход
     * завершён (последняя сессия COMPLETED), живой сессии нет: задача RUNNING
     * — проверка не дошла до итога, проверить снова, а не запускать Claude
     * заново (так сделал бы OrphanScan); VERIFIED — коммит, `DONE`, слияние.
     */
    private fun resumeFinish() {
        val live = sessions.sessions.values.filter { !it.terminal }.map { it.task }.toSet()
        val stuck = tasks.tasks.values.filter { (it.state == TaskState.RUNNING || it.state == TaskState.VERIFIED) && it.id !in live }
        for (t in stuck.sortedBy { it.id.value }) {
            if (apiRecoveryWaiting(t.id)) continue
            val last = sessions.forTask(t.id)
                .maxWithOrNull(compareBy<com.dpsmpx.dpai.sessions.SessionRecord>({ it.createdAt.epochMillis }, { it.turn }, { it.id.value }))
            if (last?.state != SessionState.COMPLETED || last.apiModel != null) continue
            if (t.state == TaskState.RUNNING) {
                if (!parkForPoll(t.id, last.id)) finish(t.id, last.id)
            } else {
                val tree = treeOf[t.id]?.let { worktrees.worktrees[it] }
                afterVerified(t.id, last.id, tree, tree?.path ?: config.worktreeRoot ?: ".")
            }
        }
    }

    /**
     * Сверка сессий в `RECOVERY_PENDING` (ТЗ, §55): после старта и затем в
     * такте, пока target не ответит (A-44, A-76), — и для хода, потерянного
     * на target во время работы (A-43). Сессия, чей запуск не был записан до
     * сбоя, но ход был, — задача в работе, как при обычном запуске (A-42).
     */
    private fun reconcilePending(agentFor: (ExecutionTargetId) -> AgentClient?): List<Reconciler.Result> {
        lastReconcileAt = clock.now().epochMillis
        val reconciler = Reconciler(sessionsLogic, clock)
        val out = mutableListOf<Reconciler.Result>()
        for (r in sessions.sessions.values.filter { it.state == SessionState.RECOVERY_PENDING }.sortedBy { it.id.value }) {
            if (r.apiModel != null) { apiRecoveryWaiting(r.task); continue }
            val agent = agentFor(r.target) ?: continue
            val res = reconciler.reconcile(sessions, r.id, agent, accounts.slots[r.slot]?.executor ?: Executor.CLAUDE)
            out += res
            commitSessions(res.events)
            val after = sessions.sessions.getValue(r.id)
            if (res.resolution == Resolution.RESOLVED_RUNNING) runner.adopt(r.id, requireNotNull(r.provider), r.agentSequence, turnRunning = true, executor = accounts.slots[r.slot]?.executor ?: Executor.CLAUDE)
            if (after.terminal) applyFacts(listOf(AccountFact.Release(r.id)))
            when {
                after.state == SessionState.RECOVERY_PENDING -> Unit
                // Хода не было: дерево и аренда свободны, задача ждёт запуска, попытка не считается.
                res.resolution == Resolution.RESOLVED_NOT_STARTED -> {
                    releaseTree(after.task, r.id)
                    // Запуск в такте с потерянным ответом (A-12, A-55): задача уже RUNNING — снова в очередь.
                    // После сбоя процесса её так же чинит OrphanScan в recover().
                    if (tasks.tasks[after.task]?.state == TaskState.RUNNING) {
                        commitTasks(tasksLogic.move(tasks, after.task, TaskState.READY, clock.now(), DiagCode.RECOVERY_START_UNCONFIRMED).valueOrNull().orEmpty())
                    }
                }
                else -> {
                    if (tasks.tasks[after.task]?.state == TaskState.READY) commitTasks(tasksLogic.start(tasks, after.task, clock.now()).valueOrNull().orEmpty())
                    react(after.task, r.id, after.state)
                }
            }
        }
        return out
    }

    // ---- команды (D-42) ----

    /** Положить команду в очередь; исполнит поток такта. Любой поток. */
    fun submit(command: Command): java.util.concurrent.CompletableFuture<OperationResult<*>> = inbox.submit(command)

    /**
     * Исполнить пришедшие команды — только поток такта и только в
     * безопасной точке: вне пачки, когда память совпадает с журналом.
     */
    fun manualProfileFree(): Boolean = pending == null && inbox.size == 0 && sessions.sessions.values.none { !it.terminal } && worktrees.worktrees.values.none { it.owner != null && !it.removed }

    fun runCommands(): Int = if (pending != null || externalPause()) 0 else inbox.drain(::execute, ::settleAccepted)

    /**
     * Принять команду, когда такт занят вызовом target (D-94): сначала
     * событие `COMMAND_ACCEPTED` в журнал — команда переживёт смерть процесса
     * и пересборку контура, — затем в очередь. Любой поток. Журнал не принял
     * запись — отказ, а не обещание «применится». У команды без ключа ключом
     * становится id операции: исполненная до перезапуска второй раз не
     * действует (ТЗ, §5.4); ответ на запрос повторяется без действия и так.
     * Факт показа запроса (`Delivered`) — не решение человека: в журнал не
     * пишется.
     */
    fun accept(command: Command): Outcome<java.util.concurrent.CompletableFuture<OperationResult<*>>> {
        if (command is Command.Delivered) return Outcome.success(inbox.submit(command))
        synchronized(acceptLock) {
            val id = ids.next(IdKinds.OPERATION)
            val by = (command as? Command.AnswerRequest)?.by ?: (command as? Command.Waive)?.by ?: "автор"
            val c = if (command is Command.AnswerRequest || command.key != null) {
                command
            } else {
                val json = com.dpsmpx.dpai.orchestrator.control.CommandCodec.encode(command)
                com.dpsmpx.dpai.orchestrator.control.CommandCodec.decode(
                    com.dpsmpx.dpai.core.serialization.JsonObject(LinkedHashMap(json.fields).apply { put("key", com.dpsmpx.dpai.core.serialization.JsonString(id.value)) }), by,
                ).valueOrNull()?.command ?: command
            }
            val a = com.dpsmpx.dpai.orchestrator.commands.AcceptedCommand(id, by, com.dpsmpx.dpai.orchestrator.control.CommandCodec.encode(c), clock.now())
            val env = recorder.envelope(EventType.COMMAND_ACCEPTED, StreamRef.of(id), a.at, com.dpsmpx.dpai.orchestrator.commands.AcceptedProjection.payload(a))
            val r = journal.append(env)
            if (r is Outcome.Failure) {
                return Outcome.Failure(listOf(Diagnostic.of(DiagCode.STORAGE_UNAVAILABLE, "не принято: журнал не записал команду — повторите", causes = r.errors)))
            }
            accepted = com.dpsmpx.dpai.orchestrator.commands.AcceptedProjection.accepted(accepted, a)
            return Outcome.success(inbox.submit(c, id))
        }
    }

    /**
     * Принятая команда исполнена (D-94) — с любым итогом: он сам в журнале.
     * Запись не удалась — команда остаётся принятой: после перезапуска её
     * повтор ключом не делает второго действия.
     */
    private fun settleAccepted(id: com.dpsmpx.dpai.core.ids.OperationId, status: String): Unit = synchronized(acceptLock) {
        val env = recorder.envelope(EventType.COMMAND_SETTLED, StreamRef.of(id), clock.now(), com.dpsmpx.dpai.orchestrator.commands.AcceptedProjection.settledPayload(id, status))
        when (val r = journal.append(env)) {
            is Outcome.Success -> accepted = com.dpsmpx.dpai.orchestrator.commands.AcceptedProjection.settled(accepted, id)
            is Outcome.Failure -> problems += Diagnostic.of(DiagCode.STORAGE_IO_FAILED, "исполненная команда $id не отмечена — после перезапуска повторится без действия", causes = r.errors)
        }
    }

    /**
     * Команда (D-06): с ключом — сначала по журналу ключей; уже была —
     * записанный итог без второго действия (ТЗ, §5.4).
     */
    fun execute(command: Command): OperationResult<*> {
        val key = command.key
        val provenance = Provenance(Actor(ActorKind.USER, (command as? Command.AnswerRequest)?.by ?: "автор"))
        if (journal.isBroken) {
            return OperationResult.record(
                command.operation, provenance, ids, clock,
                Outcome.failure(DiagCode.STORAGE_UNAVAILABLE, "журнал не пишет (кончилось место?): действия остановлены, пока контроллер не откроет его заново"),
            )
        }
        if (key != null && !Command.KEY.matches(key)) {
            return OperationResult.record(command.operation, provenance, ids, clock, Outcome.failure(DiagCode.VALUE_INVALID, "ключ команды — [A-Za-z0-9_.:-]{8,80}"))
        }
        key?.let { operations.byKey[it] }?.let { prior ->
            val outcome: Outcome<String?> = if (prior.status == com.dpsmpx.dpai.core.operation.OperationStatus.FAILED) {
                Outcome.failure(prior.code ?: DiagCode.INTERNAL_ERROR, "команда с этим ключом уже исполнена: отказ")
            } else {
                Outcome.success(prior.value)
            }
            return OperationResult.record(prior.operation, provenance, ids, clock, outcome)
        }
        val result: OperationResult<*> = when (command) {
            is Command.AnswerRequest -> answer(command.uri, command.text, command.by, command.channel)
            is Command.Delivered -> OperationResult.record(command.operation, provenance, ids, clock, delivered(command.request, command.channel))
            is Command.Probe -> OperationResult.record(command.operation, provenance, ids, clock, probe(command.kind, command.ttl ?: requestTtl))
            is Command.AddTask -> OperationResult.record(
                command.operation, provenance, ids, clock,
                addTask(command.title, command.objective, command.priority, command.dependencies, scope = command.scope.ifEmpty { null },
                    policy = command.policy, earlierChatTokens = command.earlierChatTokens),
            )
            is Command.AddTaskPlan -> OperationResult.record(command.operation, provenance, ids, clock, addTaskPlan(command))
            is Command.SetScope -> record(command, provenance) { taskEdit(command.task) { Tasks.setScope(tasks, command.task, command.scope, clock.now()) } }
            is Command.SetDependencies -> record(command, provenance) { taskEdit(command.task) { tasksLogic.setDependencies(tasks, command.task, command.dependencies, clock.now()) } }
            is Command.SetPriority -> record(command, provenance) { taskEdit(command.task) { tasksLogic.setPriority(tasks, command.task, command.priority, null, clock.now()) } }
            is Command.SetPolicy -> record(command, provenance) { setPolicy(command) }
            is Command.Hold -> record(command, provenance) { holdTask(command.task) }
            is Command.Resume -> record(command, provenance) { taskEdit(command.task) { tasksLogic.hold(tasks, command.task, false, clock.now()) } }
            is Command.Cancel -> record(command, provenance) { cancelTask(command.task) }
            is Command.Retry -> record(command, provenance) { retryTask(command.task, command.text) }
            is Command.RunFirst -> record(command, provenance) { taskEdit(command.task) { tasksLogic.runFirst(tasks, command.task, clock.now()) } }
            is Command.Reassign -> record(command, provenance) { reassign(command.session) }
            is Command.StopSession -> record(command, provenance) {
                sessions.sessions[command.session]?.let { s ->
                    holdTask(s.task).also { r -> if (r is Outcome.Success) say(s.task, ChatRole.EVENT, "ход остановлен человеком", s.id) }
                } ?: Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии", "session ${command.session}")
            }
            is Command.SendToSession -> record(command, provenance) {
                sendToSession(command.session, command.text, command.model, command.effort, command.fresh,
                    afterCurrent = command.afterCurrent, fileBinding = command.fileBinding)
            }
            is Command.AnswerChatPoll -> record(command, provenance) { answerChatPoll(command) }
            is Command.WithdrawQueuedMessage -> record(command, provenance) { withdrawQueued(command.session, command.revision, command.index) }
            is Command.AcknowledgeQueueRecovery -> record(command, provenance) { acknowledgeQueueRecovery(command.session, command.revision) }
            is Command.SetNearPercent -> record(command, provenance) {
                when (val r = accountsLogic.setNearPercent(accounts, command.subscription, command.percent, clock.now())) {
                    is Outcome.Failure -> r
                    is Outcome.Success -> Outcome.success(command.percent).also { commitAccounts(r.value) }
                }
            }
            is Command.MoveTask -> record(command, provenance) { moveTask(command.task, command.target) }
            is Command.SetRotation -> record(command, provenance) {
                when (val r = accountsLogic.setRotation(accounts, command.subscription, command.allowed, clock.now())) {
                    is Outcome.Failure -> r
                    is Outcome.Success -> Outcome.success(command.allowed).also { commitAccounts(r.value) }
                }
            }
            is Command.Verify -> record(command, provenance) { verifyTask(command.task) }
            is Command.SetTargetEnabled -> record(command, provenance) {
                when {
                    targets.none { it.id == command.target } -> Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такого target у контура", "target ${command.target}")
                    (command.target !in control.disabledTargets) == command.enabled -> Outcome.success(command.enabled)
                    else -> {
                        write(listOf(recorder.targetEnabledEnvelope(command.target, command.enabled, clock.now())))
                        control = com.dpsmpx.dpai.orchestrator.commands.ControlProjection.setTarget(control, command.target, command.enabled)
                        Outcome.success(command.enabled)
                    }
                }
            }
            is Command.SetExecutorSwitch -> record(command, provenance) {
                if (control.autoExecutorSwitch != command.auto) {
                    write(listOf(recorder.executorSwitchEnvelope(command.auto, clock.now())))
                    control = control.copy(autoExecutorSwitch = command.auto)
                }
                Outcome.success(command.auto)
            }
            is Command.SetExecutor -> record(command, provenance) { setExecutor(command) }
            is Command.SetSessionLimit -> record(command, provenance) {
                when {
                    command.limit != null && command.limit !in com.dpsmpx.dpai.orchestrator.commands.SESSION_LIMIT_RANGE ->
                        Outcome.failure(DiagCode.VALUE_INVALID, "предел сессий — от 1 до 64 или без предела")
                    control.maxSessions == command.limit -> Outcome.success(command.limit)
                    else -> {
                        write(listOf(recorder.sessionLimitEnvelope(command.limit, clock.now())))
                        control = control.copy(maxSessions = command.limit)
                        Outcome.success(command.limit)
                    }
                }
            }
            is Command.SetSlotEnabled -> record(command, provenance) {
                val r = if (command.enabled) accountsLogic.enable(accounts, command.slot, clock.now()) else accountsLogic.disable(accounts, command.slot, clock.now())
                when (r) {
                    is Outcome.Failure -> r
                    is Outcome.Success -> Outcome.success(command.enabled).also { commitAccounts(r.value) }
                }
            }
            is Command.Archive -> record(command, provenance) { taskEdit(command.task) { tasksLogic.archive(tasks, command.task, command.archived, clock.now()) } }
            is Command.ArchiveFinished -> record(command, provenance) {
                val es = tasks.tasks.values.filter { it.terminal && !it.archived }.sortedBy { it.id.value }.flatMap { tasksLogic.archive(tasks, it.id, true, clock.now()).valueOrNull().orEmpty() }
                commitTasks(es)
                Outcome.success(es.size)
            }
            is Command.Waive -> record(command, provenance) {
                if (command.reason.isBlank()) Outcome.failure(DiagCode.VALUE_INVALID, "исключение — с причиной") else resolveUnverified(command.task, WAIVE, command.by, command.reason.trim())
            }
        }
        // Команда могла решить предмет запроса (задача ушла из состояния) — запрос снимается сразу, а не в такте.
        settleRequests()
        if (key != null && operations.byKey[key] == null) {
            val value = result.value?.let { v -> (v as? com.dpsmpx.dpai.core.ids.TypedId)?.value ?: v.toString() }
            val rec = OperationRecord(key, command.operation, result.status, value, result.diagnostics.firstOrNull { it.isError }?.code, clock.now())
            write(recorder.operationEnvelopes(listOf(rec)))
            operations = OperationsProjection.applyRecord(operations, rec)
        }
        return result
    }

    // ---- действия с задачами (D-42, п. 2) ----

    private fun record(command: Command, provenance: Provenance, body: () -> Outcome<*>): OperationResult<*> =
        OperationResult.record(command.operation, provenance.copy(taskId = (command as? TaskCommand)?.task), ids, clock, body())

    /** Правка задачи событиями логики задач; итог — состояние задачи после правки. */
    private fun taskEdit(task: TaskId, edit: () -> Outcome<List<TaskEvent>>): Outcome<TaskState> = when (val r = edit()) {
        is Outcome.Failure -> r
        is Outcome.Success -> {
            // Итог — состояние после правки: сначала журнал, потом ответ (в журнале ключей — то же).
            commitTasks(r.value)
            Outcome.success(tasks.tasks.getValue(task).state)
        }
    }

    /**
     * Передать задачу другому исполнителю по слову человека (D-165): модель и усилие политики —
     * для прежнего исполнителя, они снимаются (как при переходе D-100); ревьюер, совпавший с новым
     * исполнителем, — «тот же, что у задачи». Следующий ход — на слоте нового исполнителя с handoff.
     */
    private fun setExecutor(c: Command.SetExecutor): Outcome<TaskState> {
        val t = tasks.tasks[c.task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task ${c.task}")
        if (t.policy.executor == c.executor) return Outcome.success(t.state)
        if (config.remote != null && c.executor != Executor.CLAUDE) {
            return Outcome.failure(DiagCode.UNSUPPORTED, "ход с деревом на другом target ведёт только Claude Code", "task ${c.task}")
        }
        if (accounts.slots.values.none { it.executor == c.executor && !it.disabled }) {
            return Outcome.failure(DiagCode.ACCOUNT_NONE_AVAILABLE, "у ${c.executor.title} нет включённого слота: подключите его в «Аккаунтах»", "task ${c.task}")
        }
        val policy = try {
            t.policy.copy(executor = c.executor, model = null, effort = null, reviewExecutor = t.policy.reviewExecutor?.takeIf { it != c.executor })
        } catch (e: IllegalArgumentException) {
            return Outcome.failure(DiagCode.VALUE_INVALID, e.message ?: "политика недопустима", "task ${c.task}")
        }
        return taskEdit(c.task) { tasksLogic.setPolicy(tasks, c.task, policy, clock.now()) }.also {
            if (it is Outcome.Success) say(c.task, ChatRole.EVENT, "задача передана ${c.executor.title} человеком (была у ${t.policy.executor.title})")
        }
    }

    private fun setPolicy(c: Command.SetPolicy): Outcome<TaskState> {
        val t = tasks.tasks[c.task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task ${c.task}")
        val policy = try {
            t.policy.copy(
                taskClass = c.taskClass, model = c.model?.trim()?.ifEmpty { null }, effort = c.effort?.trim()?.ifEmpty { null },
                maxBudgetUsdCents = c.maxBudgetUsdCents, reviews = c.reviews ?: t.policy.reviews,
                minimumDifficulty = c.minimumDifficulty ?: t.policy.minimumDifficulty,
                routingFacts = c.routingFacts ?: t.policy.routingFacts,
                apiRole = c.apiRole ?: t.policy.apiRole,
            )
        } catch (e: IllegalArgumentException) {
            return Outcome.failure(DiagCode.VALUE_INVALID, e.message ?: "политика недопустима", "task ${c.task}")
        }
        reviewsUnsupported(policy)?.takeIf { policy.plannedReviews() != t.policy.plannedReviews() }?.let { return it }
        return taskEdit(c.task) { tasksLogic.setPolicy(tasks, c.task, policy, clock.now()) }
    }

    /**
     * Ревью (D-73) читает изменения ветки задачи против ветки интеграции: у
     * проекта без Git их нет, и каждое ревью кончилось бы запросом человеку.
     * Отказ — при постановке, а не после работы.
     */
    private fun reviewsUnsupported(policy: TaskPolicy): Outcome.Failure? =
        if (policy.plannedReviews().isNotEmpty() && (git == null || config.repository == null || config.integrationBranch == null)) {
            Outcome.Failure(listOf(Diagnostic.error(DiagCode.UNSUPPORTED, "ревью — у проекта с Git: ревьюер читает изменения ветки задачи", "policy")))
        } else {
            null
        }

    /**
     * Приостановить (D-42): задача удержана — планировщик её не берёт;
     * идущий ход остановлен, handoff `PAUSED` записан, сессия провайдера
     * сохранена для продолжения. Не удалось остановить ход (target
     * недоступен) — задача всё равно удержана, отказ — в итоге.
     */
    private fun holdTask(task: TaskId): Outcome<TaskState> {
        val held = taskEdit(task) { tasksLogic.hold(tasks, task, true, clock.now()) }
        if (held is Outcome.Failure) return held
        val failures = mutableListOf<Diagnostic>()
        for (s in openSessions(task).filter { it.state !in WAIT_STATES }) {
            when (val step = driver.pause(sessions, s.id)) {
                is Outcome.Failure -> failures += step.errors
                is Outcome.Success -> {
                    commitSessions(step.value.events)
                    // Сессию ревью (D-73) не продолжают: она снимается, ревью — без итога и запустится после «Продолжить».
                    val role = s.review
                    if (role != null) reactReview(task, s.id, role, SessionState.PAUSED)
                    else handOff(task, s.id, HandoffReason.PAUSED, "продолжить с места остановки: ход приостановлен человеком")
                }
            }
        }
        return if (failures.isEmpty()) Outcome.success(tasks.tasks.getValue(task).state) else Outcome.Failure(failures)
    }

    /**
     * «Перенести» (D-77): слот сессии исключён для задачи — первым, чтобы и
     * сбой остановки не вернул её на тот же слот; открытые сессии задачи —
     * остановка хода и handoff (не пауза: задача сразу снова в плане);
     * следующая сессия — на другом слоте, `Continuation` начинает её с
     * handoff, без `--resume` (другой слот — другая сессия провайдера).
     * Сессию ревью (D-73) не переносят: она только читает.
     */
    private fun reassign(session: SessionId): Outcome<TaskState> {
        val s = sessions.sessions[session] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии", "session $session")
        if (s.review != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "сессию ревью не переносят: ревью повторится само", "session $session")
        val t = tasks.tasks[s.task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет задачи сессии", "session $session")
        if (t.state in setOf(TaskState.IMPLEMENTED, TaskState.VERIFYING, TaskState.VERIFIED)) {
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "задача на проверке: ${t.state} — переносить нечего", "task ${t.id}")
        }
        val nativeSlot = s.slot ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-сессия не привязана к CLI-слоту")
        val excluded = taskEdit(t.id) { tasksLogic.excludeSlot(tasks, t.id, nativeSlot, clock.now()) }
        if (excluded is Outcome.Failure) return excluded
        lastWaiting.remove(t.id)
        val failures = mutableListOf<Diagnostic>()
        for (open in openSessions(t.id)) {
            if (open.state !in WAIT_STATES) {
                when (val step = driver.pause(sessions, open.id)) {
                    is Outcome.Failure -> {
                        failures += step.errors
                        continue
                    }
                    is Outcome.Success -> commitSessions(step.value.events)
                }
            }
            handOff(t.id, open.id, HandoffReason.MANUAL, "продолжить на другом слоте: человек перенёс задачу со слота ${s.slot}")
        }
        return if (failures.isEmpty()) Outcome.success(tasks.tasks.getValue(t.id).state) else Outcome.Failure(failures)
    }

    /**
     * Отменить (D-42): идущий ход — остановка с уборкой процессов, ждущие
     * сессии сняты, аренда и дерево свободны, задача `CANCELLED`.
     */
    private fun cancelTask(task: TaskId): Outcome<TaskState> {
        if (openSessions(task).any { it.apiModel != null } || apiRecoveryReason(task) != null)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-задача требует отдельной сверки жизненного цикла", "task $task")
        val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
        if (t.terminal) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "задача уже завершена: ${t.state}", "task $task")
        // До остановки ходов: отказ автомата (`VERIFIED` — проверенная, на ревью, D-73) не должен снимать идущее ревью.
        if (!com.dpsmpx.dpai.core.state.TaskLifecycle.table.isAllowed(t.state, TaskState.CANCELLED)) {
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "задачу ${t.state} не отменяют", "task $task")
        }
        for (s in openSessions(task)) {
            if (s.state in WAIT_STATES) {
                closeSession(task, s.id)
                continue
            }
            when (val step = driver.cancel(sessions, s.id)) {
                is Outcome.Failure -> return step
                is Outcome.Success -> {
                    batch {
                        commitSessions(step.value.events)
                        applyFacts(step.value.facts)
                    }
                    releaseTree(task, s.id)
                }
            }
        }
        return taskEdit(task) { tasksLogic.move(tasks, task, TaskState.CANCELLED, clock.now(), DiagCode.CANCELLED_BY_USER) }
    }

    /**
     * Повтор (D-42): заблокированная — как ответ на её запрос (продолжение
     * той же сессии с ответом человека); упавшая и отменённая — снова в
     * очередь; счётчики сброшены.
     */
    private fun retryTask(task: TaskId, text: String?): Outcome<TaskState> {
        if (openSessions(task).any { it.apiModel != null } || apiRecoveryReason(task) != null)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-задача требует отдельной сверки жизненного цикла", "task $task")
        val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
        if (t.state == TaskState.BLOCKED) {
            val clean = text?.trim()?.takeIf { it.isNotEmpty() }?.take(UserRequest.MAX_TEXT)
            val r = resolveBlocked(task, if (clean != null) REPLY else RETRY, clean)
            if (r is Outcome.Failure) return r
            commitTasks(listOf(TaskEvent.CountersReset(task, clock.now())))
            return Outcome.success(tasks.tasks.getValue(task).state)
        }
        if (text != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "ответ к ходу — у заблокированной задачи", "task $task")
        return taskEdit(task) { tasksLogic.retry(tasks, task, clock.now()) }
    }

    /**
     * Проверить вручную (D-42, п. 3 раздела «Проверка и Git»): задача без
     * проверки — проверка в её дереве заново, без хода Claude. Дерево на
     * время коммита — у последней сессии задачи и сразу освобождается
     * (завершённая сессия дерево не держит, ТЗ, §118).
     */
    private fun verifyTask(task: TaskId): Outcome<TaskState> {
        if (openSessions(task).any { it.apiModel != null } || apiRecoveryReason(task) != null)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-задача требует отдельной сверки жизненного цикла", "task $task")
        val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
        if (t.state != TaskState.COMPLETION_UNVERIFIED) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "проверяют задачу без проверки: задача ${t.state}", "task $task")
        val session = lastWork(task)?.id
            ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "у задачи не было сессии", "task $task")
        commitTasks(ok(tasksLogic.move(tasks, task, TaskState.VERIFYING, clock.now()), "проверка вручную") ?: return Outcome.failure(DiagCode.INVALID_TRANSITION, "не перейти в VERIFYING", "task $task"))
        val tree = treeOf[task]?.let { worktrees.worktrees[it] }
        val path = tree?.path ?: config.worktreeRoot ?: "."
        val flow = when (val f = completion.onClaimedDone(tasks, task, config.profile, config.level, path)) {
            is Outcome.Failure -> return f
            is Outcome.Success -> f.value
        }
        batch {
            testMessage(task, flow.report)
            commitTasks(flow.events)
        }
        if (tree != null) commitWorktrees(Worktrees.claim(worktrees, tree.id, session, clock.now()).valueOrNull().orEmpty())
        afterVerification(task, session, flow.report, tree, path)
        if (tree != null) releaseTree(task, session)
        return Outcome.success(tasks.tasks.getValue(task).state)
    }

    // ---- действия с сессиями (D-42, п. 3) ----

    /** Ход идёт (не ждёт человека и не завершён): в него не вмешиваются (D-04). */
    private fun turnRunning(task: TaskId) = openSessions(task).any { it.state !in WAIT_STATES }

    /**
     * Запрос в сессию (D-42; ТЗ, §12 `send`): новый ход той же сессии
     * провайдера с текстом человека — handoff `MANUAL` к последней сессии
     * задачи, задача снова в плане, счётчики сброшены, удержание снято.
     * [fresh] — свежая сессия с handoff (контрольная точка, D-40), а не
     * `--resume`. Модель и усилие запроса — в политику задачи (видно на
     * листе задачи). Пока ход идёт, в идущий процесс не пишут: сообщение —
     * в очередь задачи до конца хода, свежая сессия — отказ (D-60).
     */
    fun sendToSession(session: SessionId, text: String?, model: String?, effort: String?, fresh: Boolean, echo: Boolean = true,
                      afterCurrent: Boolean? = null, fileBinding: com.dpsmpx.dpai.contexts.CliFileBinding? = null): Outcome<TaskState> {
        val s = sessions.sessions[session] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии", "session $session")
        if (s.apiModel != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-сессия требует своего механизма продолжения")
        val task = s.task
        val clean = text?.trim()?.takeIf { it.isNotEmpty() }
        // Прямой вызов команды не должен молча терять хвост вложения или запроса.
        // Внутренний вызов доставки уже принятых сообщений объединяет очередь без повторного ограничения.
        if (echo && clean != null && clean.length > UserRequest.MAX_TEXT)
            return Outcome.failure(DiagCode.VALUE_INVALID, "сообщение длиннее ${UserRequest.MAX_TEXT} знаков", "session $session")
        if (clean == null && !fresh) return Outcome.failure(DiagCode.VALUE_INVALID, "запрос без текста")
        if (s.review != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "сессия ревью только читает (D-73): запрос — в рабочую сессию задачи", "session $session")
        val last = lastWork(task)!!
        if (last.id != session) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "запрос — в последнюю сессию задачи ${last.id}", "session $session")
        val pendingMessages = when (val queue = checkedQueued(task)) {
            is Outcome.Failure -> return queue
            is Outcome.Success -> queue.value
        }
        val running = turnRunning(task)
        if (afterCurrent != null && afterCurrent != running) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "Состояние хода изменилось. Проверьте кнопку и отправьте черновик снова", "session $session")
        }
        if (fileBinding != null) {
            if (documents == null || (echo && fileBinding.paths.size > com.dpsmpx.dpai.contexts.CliFileBinding.MAX_MESSAGE_PATHS))
                return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет долговечного хранилища или превышен предел ссылок")
            val profile = when (val loaded = config.contextProfile()) {
                is Outcome.Failure -> return loaded
                is Outcome.Success -> loaded.value
            }
            val checked = checkFileBinding(task, profile, fileBinding)
            if (checked is Outcome.Failure) return checked
            if (running) {
                val merged = com.dpsmpx.dpai.contexts.CliFileBinding.merge(pendingMessages.mapNotNull { it.fileBinding } + fileBinding)
                if (merged is Outcome.Failure) return merged
            }
        }
        // Проверяем параметры до записи очереди, истории и handoff: отказ не должен начать новый ход.
        val requestedModel = model?.trim()?.ifEmpty { null }
        val requestedEffort = effort?.trim()?.ifEmpty { null }
        val currentPolicy = tasks.tasks.getValue(task).policy
        val requestedPolicy = if (requestedModel == null && requestedEffort == null) null else try {
            currentPolicy.copy(model = requestedModel ?: currentPolicy.model, effort = requestedEffort ?: currentPolicy.effort)
        } catch (e: IllegalArgumentException) {
            return Outcome.failure(DiagCode.VALUE_INVALID, e.message ?: "модель или усилие недопустимы", "task $task")
        }
        if (running) {
            // Ход не прерывается (D-60): сообщение — в очередь задачи, уйдёт в ту же сессию сразу после хода.
            if (fresh || clean == null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "ход идёт: свежая сессия — после него", "session $session")
            val list = pendingMessages
            if (list.size >= QueuedMessages.MAX) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "очередь сообщений заполнена", "session $session")
            val saved = setQueued(task, list + QueuedMessage(clean, clock.now(), requestedModel, requestedEffort,
                ids.next(IdKinds.OPERATION), fileBinding))
            if (saved is Outcome.Failure) return saved
            say(task, ChatRole.EVENT, "в очереди до завершения хода", session)
            return Outcome.success(tasks.tasks.getValue(task).state)
        }
        val reason = if (fresh) HandoffReason.TURN_FINISHED else HandoffReason.MANUAL
        val next = clean?.let { "запрос пользователя: $it" } ?: "продолжить работу в свежей сессии с этого места"
        val queueDelivery = !echo && pendingMessages.isNotEmpty()
        val prepare: (() -> Outcome<Unit>)? = if (queueDelivery || fileBinding != null) {
            {
                if (queueDelivery) prepareQueueDelivery(task, last.id, pendingMessages, next, fileBinding)
                else if (writeHandoff(task, last.id, reason, next, fileBinding) == null)
                    Outcome.failure(DiagCode.STORAGE_IO_FAILED, "привязка файлов не сохранена")
                else Outcome.success(Unit)
            }
        } else null
        reopenForTurn(task, beforeCommit = prepare)?.let { return it }
        if (echo) clean?.let { say(task, ChatRole.USER, it, session) }
        if (fresh) say(task, ChatRole.EVENT, "свежая сессия по запросу человека", session)
        if (prepare != null) {
            if (!last.terminal) completeHandoff(task, last.id)
        } else if (!last.terminal) handOff(task, last.id, reason, next) else writeHandoff(task, last.id, reason, next)
        if (requestedPolicy != null) {
            commitTasks(ok(tasksLogic.setPolicy(tasks, task, requestedPolicy, clock.now()), "модель запроса").orEmpty())
        }
        return Outcome.success(tasks.tasks.getValue(task).state)
    }

    /**
     * Задача снова в плане для хода по запросу человека: из любого
     * незанятого состояния — в `READY` или очередь; счётчики сброшены,
     * удержание снято. `null` — получилось, иначе отказ.
     */
    private fun reopenForTurn(task: TaskId, reason: DiagCode? = null,
                              beforeCommit: (() -> Outcome<Unit>)? = null): Outcome.Failure? {
        val t = tasks.tasks.getValue(task)
        val now = clock.now()
        val route: List<Pair<TaskState, com.dpsmpx.dpai.core.state.TransitionMode>> = when (t.state) {
            TaskState.READY -> if (reason == null && t.lastReason == DiagCode.CHAT_POLL_WAITING) {
                // Обычный запрос человека заменяет ответ, который ждал исходный слот.
                listOf(TaskState.QUEUED to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY)
            } else emptyList()
            TaskState.QUEUED, TaskState.BACKLOG -> emptyList()
            TaskState.BLOCKED, TaskState.WAITING -> listOf(TaskState.READY to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY)
            TaskState.FAILED -> listOf(TaskState.QUEUED to com.dpsmpx.dpai.core.state.TransitionMode.EXPLICIT)
            TaskState.CANCELLED, TaskState.DONE -> listOf(
                TaskState.BACKLOG to com.dpsmpx.dpai.core.state.TransitionMode.EXPLICIT, TaskState.QUEUED to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY,
            )
            TaskState.COMPLETION_UNVERIFIED -> listOf(
                TaskState.VERIFYING to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY, TaskState.READY to com.dpsmpx.dpai.core.state.TransitionMode.ORDINARY,
            )
            else -> return Outcome.Failure(listOf(Diagnostic.error(DiagCode.OPERATION_NOT_ALLOWED, "задача ${t.state}: дождитесь конца проверки", "task $task")))
        }
        val es = mutableListOf<TaskEvent>(TaskEvent.CountersReset(task, now))
        if (t.held) es += TaskEvent.HoldChanged(task, false, now)
        var st = Tasks.applyAll(tasks, es)
        for ((to, mode) in route) {
            when (val r = tasksLogic.move(st, task, to, now,
                reason ?: DiagCode.CANCELLED_BY_USER.takeIf { to == TaskState.READY && t.state == TaskState.BLOCKED }, mode = mode)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> {
                    es += r.value
                    st = Tasks.applyAll(st, r.value)
                }
            }
        }
        val prepared = beforeCommit?.invoke()
        if (prepared is Outcome.Failure) return prepared
        commitTasks(es)
        return null
    }

    private fun latestPoll(task: TaskId, session: SessionId): ChatEntry? =
        chat(task).lastOrNull { it.role == ChatRole.USER || it.role == ChatRole.ASSISTANT }
            ?.takeIf { it.session == session && it.poll != null }

    private fun pollSlotMatches(origin: SessionRecord, executor: Executor): Boolean =
        accounts.slots[origin.slot]?.let {
            it.targetId == origin.target && it.configDir == origin.configDir &&
                it.subscriptionId == origin.subscription && it.executor == executor
        } == true

    private fun parkForPoll(task: TaskId, session: SessionId): Boolean {
        if (latestPoll(task, session)?.poll?.let { it.answer == null } != true || lastWork(task)?.id != session) return false
        val waiting = tasksLogic.move(tasks, task, TaskState.WAITING, clock.now(), DiagCode.CHAT_POLL_WAITING).valueOrNull() ?: return false
        releaseTree(task, session)
        commitTasks(waiting)
        progress(task, NotificationCategory.BLOCKED, "Модель ждёт ответа", "Опрос в чате задачи")
        return true
    }

    fun openPoll(session: SessionId): OperationId? {
        val record = sessions.sessions[session]?.takeIf { it.review == null && it.state == SessionState.COMPLETED } ?: return null
        val task = tasks.tasks[record.task]?.takeIf { it.state == TaskState.WAITING && it.lastReason == DiagCode.CHAT_POLL_WAITING } ?: return null
        if (lastWork(task.id)?.id != session) return null
        return latestPoll(task.id, session)?.poll?.takeIf { it.answer == null }?.id
    }

    private fun answerChatPoll(command: Command.AnswerChatPoll): Outcome<TaskState> {
        if (openPoll(command.session) != command.poll) return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "опрос закрыт")
        val record = sessions.sessions.getValue(command.session)
        val entry = latestPoll(record.task, record.id)!!
        val poll = entry.poll!!
        if (!pollSlotMatches(record, poll.executor)) return Outcome.failure(DiagCode.STATE_CONFLICT, "параметры исходного слота изменились")
        val answer = poll.question.answer(command.option, command.text.orEmpty())
            ?.let(Redactor.STANDARD::redact)?.takeIf(poll.question::acceptsAnswer)
            ?: return Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "выберите допустимый ответ")
        val history = chat(record.task).map { if (it == entry) it.copy(poll = poll.copy(answer = answer)) else it }
        val saved = setChat(record.task, history)
        if (saved is Outcome.Failure) return saved
        reopenForTurn(record.task, DiagCode.CHAT_POLL_WAITING)?.let { return it }
        return Outcome.success(tasks.tasks.getValue(record.task).state)
    }

    private fun resumeAnsweredPolls() {
        val pending = tasks.tasks.values.filter { it.state == TaskState.WAITING && !it.held && it.lastReason == DiagCode.CHAT_POLL_WAITING }
        for (task in pending) {
            val origin = lastWork(task.id) ?: continue
            if (latestPoll(task.id, origin.id)?.poll?.answer != null) reopenForTurn(task.id, DiagCode.CHAT_POLL_WAITING)
        }
    }

    // ---- запросы человеку (D-44) ----

    /**
     * Сведения о ходе задачи — одно уведомление на задачу: «начата»,
     * «выполнена», «не выполнена» заменяют друг друга, а не копятся (ТЗ, §36).
     */
    private fun progress(task: TaskId, category: NotificationCategory, title: String, body: String) {
        val t = tasks.tasks[task] ?: return
        notify(NotificationRequest("task:${task.value}:progress", category, "$title: ${t.title}", body, DeepLink.of(DeepLink.Kind.TASK, task), clock.now()))
    }

    /**
     * Запрос человеку: в журнал, затем уведомлением. По предмету уже ждёт
     * такой же — нового нет. Отказ сборки — в [problems], контур идёт дальше.
     */
    private fun ask(
        purpose: RequestPurpose,
        kind: RequestKind,
        subject: String,
        title: String,
        body: String,
        options: List<RequestOption>,
        task: TaskId?,
        session: SessionId?,
        ttl: Duration? = requestTtl,
        record: ((UserRequest) -> Unit)? = null,
    ): Outcome<RequestId> {
        val now = clock.now()
        val r = when (val c = UserRequest.create(ids.next(IdKinds.REQUEST), kind, purpose.code, subject, title, body, options, task, session, now, ttl?.let { now + it })) {
            is Outcome.Failure -> return c.also { problems += Diagnostic.of(DiagCode.INTERNAL_ERROR, "запрос $subject не создан", causes = c.errors) }
            is Outcome.Success -> c.value
        }
        val es = when (val c = UserRequests.create(requests, r)) {
            is Outcome.Failure -> return c
            is Outcome.Success -> c.value
        }
        if (es.isEmpty()) return Outcome.success(requests.pendingFor(subject)!!.id)
        if (record == null) commitRequests(es) else batch {
            commitRequests(es)
            record(r)
        }
        notify(RequestNotifications.of(r))
        return Outcome.success(r.id)
    }

    fun proposeArchitectureDecision(task: TaskId, draft: ArchitectureDecision, session: SessionId? = null): Outcome<RequestId> {
        if (journal.isBroken || pending != null || externalPause())
            return Outcome.failure(DiagCode.STATE_CONFLICT, "контур задачи временно недоступен")
        val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "задача не найдена")
        if (t.terminal || t.archived || session != null && sessions.sessions[session]?.let { it.task == task && !it.terminal } != true)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "задача или сессия не допускает новое решение")
        val commit = mergesState.commits[task]?.commit
        val data = JsonObject(draft.json().fields + mapOf("baseCommit" to (commit?.let(::JsonString) ?: JsonNull),
            "taskBasis" to JsonString(architectureBasis(t))))
        val subject = "decision:${task.value}:" + com.dpsmpx.dpai.core.hashing.Hashing.sha256(data).hex
        requests.requests.values.firstOrNull { it.subject == subject && (it.answer != null || !it.terminal) }?.let {
            return Outcome.success(it.id)
        }
        val open = requests.pending.count { it.task == task && it.purpose == RequestPurpose.ARCHITECTURE_DECISION.code }
        if (open >= 3) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "у задачи уже ждут ответа три решения")
        val options = draft.options.mapIndexed { i, option -> RequestOption("option-${i + 1}", option, OptionRole.ACCEPT) } +
            RequestOption("reject", "Отклонить", OptionRole.REJECT)
        return ask(RequestPurpose.ARCHITECTURE_DECISION, RequestKind.CHOICE, subject, "Архитектурное решение",
            listOf(draft.problem, draft.rationale, draft.consequences).joinToString("\n\n"), options, task, session,
            record = { request ->
                recordAgentMessage(task, AgentMessageFields(AgentMessageType.DECISION_REQUEST, AgentMessageStatus.QUEUED,
                    sender = session?.value ?: "owner", recipient = "owner", origin = if (session == null) Origin.USER else Origin.MODEL,
                    data = JsonObject(data.fields + ("request" to JsonString(request.id.value))),
                    evidence = listOfNotNull(TaskCommunication.ref(AgentEvidenceKind.COMMIT, commit))))
            })
    }

    private fun acceptArchitectureDecision(request: UserRequest, option: String): Outcome<String> {
        val task = request.task ?: return Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "решение не привязано к задаче")
        val history = communication.page(task, emptyList(), emptyList(), limit = 1, onlyRequest = request.id.value)
        val proposal = when (history) {
            is Outcome.Failure -> return history
            is Outcome.Success -> history.value.singleOrNull()
        } ?: return Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "исходное предложение недоступно")
        val current = tasks.tasks[task]
        if (option != "reject" && (proposal.data.text("baseCommit") != mergesState.commits[task]?.commit ||
            current == null || current.terminal || current.archived ||
            proposal.data.text("taskBasis") != architectureBasis(current)))
            return Outcome.failure(DiagCode.STATE_CONFLICT, "состояние задачи изменилось после предложения")
        return Outcome.success("решение записано в историю задачи")
    }

    private fun architectureBasis(task: TaskRecord): String = com.dpsmpx.dpai.core.hashing.Hashing.sha256(
        JsonObject.of("objective" to JsonString(task.objective), "scope" to JsonArray(task.scope.orEmpty().sorted().map(::JsonString)),
            "dependencies" to JsonArray(task.dependencies.map { it.value }.sorted().map(::JsonString))),
    ).hex

    private fun taskTitle(task: TaskId) = tasks.tasks[task]?.title ?: task.value

    private fun askBlocked(task: TaskId, session: SessionId?, why: String) {
        ask(
            RequestPurpose.TASK_BLOCKED, RequestKind.USER_RESOLUTION, "task:${task.value}:blocked",
            "Задача остановлена: ${taskTitle(task)}", "$why. Что делать?",
            listOf(
                RequestOption(RETRY, "Повторить", OptionRole.ACCEPT),
                RequestOption(REPLY, "Ответить", OptionRole.NEUTRAL, needsText = true),
                RequestOption(CANCEL, "Отменить задачу", OptionRole.DESTRUCTIVE),
            ),
            task, session,
        )
    }

    private fun askUnverified(task: TaskId, session: SessionId?) {
        val required = tasks.tasks[task]?.expertAuditRequired == true
        ask(
            RequestPurpose.TASK_UNVERIFIED, RequestKind.USER_RESOLUTION, "task:${task.value}:unverified",
            "Задача без проверки: ${taskTitle(task)}", if (required) "Для критической задачи обязательны проверка и экспертный аудит."
                else "Ход заявил «готово», а проверки нет (D-23). Принять без проверки — записать исключение.",
            buildList {
                add(RequestOption(VERIFY, "Проверить снова", OptionRole.ACCEPT))
                if (!required) add(RequestOption(WAIVE, "Принять без проверки", OptionRole.DESTRUCTIVE))
                add(RequestOption(CANCEL, "Отменить задачу", OptionRole.DESTRUCTIVE))
                add(RequestOption(LATER, "Решу позже", OptionRole.NEUTRAL))
            },
            task, session,
        )
    }

    private fun askRecovery(q: Diagnostic) {
        ask(
            RequestPurpose.RECOVERY, RequestKind.ACKNOWLEDGEMENT, "recovery:${q.code.name}:${q.subject ?: "-"}",
            "Сверка после перезапуска: нужен человек", "${Words.reason(q.code.name)}: ${q.message}",
            listOf(RequestOption(ACK, "Понятно", OptionRole.ACCEPT)), null, null,
        )
    }

    /**
     * Проверочный запрос (экран «Проверка запросов», `docs/DEVICE_CHECK.md`):
     * любой вид с вариантами по шаблону; ответ только записывается в журнал.
     * Каждый — свой предмет: одновременные проверочные запросы не смешиваются.
     */
    fun probe(kind: RequestKind, ttl: Duration? = requestTtl): Outcome<RequestId> {
        val options = when (kind) {
            RequestKind.QUESTION -> listOf(RequestOption("a", "Вариант A"), RequestOption("b", "Вариант B"), RequestOption("c", "Вариант C"))
            RequestKind.CHOICE -> listOf(RequestOption("fast", "Быстро"), RequestOption("normal", "Обычно"), RequestOption("full", "Полностью"))
            RequestKind.CONFIRMATION -> listOf(RequestOption("yes", "Подтвердить", OptionRole.ACCEPT), RequestOption("no", "Отклонить", OptionRole.REJECT))
            RequestKind.DESTRUCTIVE_CONFIRMATION -> listOf(RequestOption("do", "Удалить", OptionRole.DESTRUCTIVE), RequestOption("no", "Отмена", OptionRole.REJECT))
            RequestKind.TEXT_INPUT -> listOf(RequestOption("send", "Ответить", OptionRole.ACCEPT, needsText = true), RequestOption("no", "Отказаться", OptionRole.REJECT))
            RequestKind.ACKNOWLEDGEMENT -> listOf(RequestOption(ACK, "Понятно", OptionRole.ACCEPT))
            RequestKind.USER_RESOLUTION -> listOf(RequestOption("keep", "Оставить", OptionRole.NEUTRAL), RequestOption("drop", "Сбросить", OptionRole.DESTRUCTIVE))
        }
        val n = requests.requests.values.count { it.purpose == RequestPurpose.PROBE.code } + 1
        return ask(RequestPurpose.PROBE, kind, "probe:$n", "Проверка запросов №$n: ${kind.label}", "Проверочный запрос: ответ только записывается в журнал.", options, null, null, ttl)
    }

    /** Канал показал запрос (`notification`, `overlay`, `app`): факт в журнал; закрытый — без записи. */
    fun delivered(id: RequestId, channel: String): Outcome<Unit> = when (val r = UserRequests.delivered(requests, id, channel, clock.now())) {
        is Outcome.Failure -> r
        is Outcome.Success -> Outcome.success(Unit).also { commitRequests(r.value) }
    }

    /** Ждущие запросы — для экрана и окна поверх приложений. */
    fun pendingRequests(): List<UserRequest> = requests.pending

    /** Кнопка уведомления `dpai://answer/…` и текст поля ввода, если он есть (D-44). */
    fun answer(uri: String, text: String?, by: String, channel: String? = null): OperationResult<RequestAnswer> = when (val a = RequestAction.parse(uri)) {
        is Outcome.Failure -> OperationResult.record("request.answer", Provenance(Actor(ActorKind.USER, by)), ids, clock, a)
        is Outcome.Success -> answer(a.value.request, a.value.option, text, a.value.hash, by, channel)
    }

    /**
     * Ответ на запрос (D-44, D-06): проверка — запрос ждёт, не истёк, хеш и
     * вариант его; затем действие по назначению запроса и запись исхода.
     * Повтор тем же вариантом — прежний ответ, без второго действия.
     */
    fun answer(id: RequestId, option: String, text: String?, hash: ContentHash, by: String, channel: String? = null): OperationResult<RequestAnswer> {
        val r = requests.requests[id]
        val provenance = Provenance(Actor(ActorKind.USER, by), taskId = r?.task, sessionId = r?.session)
        val outcome: Outcome<RequestAnswer> = when (val c = UserRequests.check(requests, id, option, text, hash, clock.now())) {
            is Outcome.Failure -> c.also {
                if (r != null && !r.terminal && r.expired(clock.now())) {
                    commitRequests(listOf(RequestEvent.Expired(id, clock.now())))
                    requests.requests[id]?.let(::reaskIfWaiting)
                }
            }
            is Outcome.Success -> when (val v = c.value) {
                is AnswerCheck.Repeat -> Outcome.success(v.request.answer!!)
                is AnswerCheck.Apply -> applyAnswer(v, by, channel)
            }
        }
        return OperationResult.record("request.answer", provenance, ids, clock, outcome)
    }

    private fun applyAnswer(a: AnswerCheck.Apply, by: String, channel: String?): Outcome<RequestAnswer> {
        val r = a.request
        val effect: Outcome<String> = when (RequestPurpose.of(r.purpose)) {
            RequestPurpose.PROBE, RequestPurpose.RECOVERY -> Outcome.success("записано")
            RequestPurpose.TASK_BLOCKED -> resolveBlocked(r.task!!, a.option.id, a.text)
            RequestPurpose.TASK_UNVERIFIED -> resolveUnverified(r.task!!, a.option.id, by)
            RequestPurpose.TASK_MERGE -> resolveMerge(r.task!!, a.option.id)
            RequestPurpose.TASK_REVIEW -> resolveReview(r.task!!, a.option.id, by)
            RequestPurpose.ARCHITECTURE_DECISION -> acceptArchitectureDecision(r, a.option.id)
            null -> Outcome.failure(DiagCode.UNSUPPORTED, "назначение запроса неизвестно: ${r.purpose}")
        }
        return when (effect) {
            is Outcome.Failure -> effect.also {
                commitRequests(listOf(RequestEvent.Failed(r.id, a.option.id, effect.errors.first().code, clock.now())))
                // Слияние не удалось (конфликт и т. п.) — сразу новый запрос с причиной, а не потерянная кнопка (A-30).
                if (RequestPurpose.of(r.purpose) == RequestPurpose.TASK_MERGE) {
                    mergesState.pending.values.firstOrNull { it.task == r.task }?.let { askMerge(it, effect.errors.first().message) }
                }
            }
            is Outcome.Success -> {
                val answer = RequestAnswer(a.option.id, a.text, by, clock.now(), effect.value, channel?.takeIf { CHANNEL.matches(it) })
                commitRequests(listOf(RequestEvent.Answered(r.id, answer)))
                Outcome.success(answer)
            }
        }
    }

    /** Ждущие (не конечные) сессии задачи — их снимает решение человека. */
    private fun openSessions(task: TaskId) = sessions.forTask(task).filter { !it.terminal }.sortedBy { it.id.value }

    private fun resolveBlocked(task: TaskId, option: String, text: String?): Outcome<String> {
        if (openSessions(task).any { it.apiModel != null } || apiRecoveryReason(task) != null)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "API-задача требует отдельной сверки жизненного цикла", "task $task")
        val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
        if (t.state != TaskState.BLOCKED) return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "задача уже не BLOCKED: ${t.state}", "task $task")
        val open = openSessions(task)
        return when (option) {
            RETRY, REPLY -> {
                text?.let { say(task, ChatRole.USER, it, open.lastOrNull()?.id) } ?: say(task, ChatRole.EVENT, "блок снят человеком: продолжить")
                // Сессия остановлена — продолжение той же сессии провайдера с ответом человека (handoff MANUAL).
                val next = text?.let { "ответ пользователя: $it" } ?: "пользователь снял блок: продолжить с места остановки"
                for (s in open) if (s.state in WAIT_STATES) handOff(task, s.id, HandoffReason.MANUAL, next) else closeSession(task, s.id)
                if (tasks.tasks.getValue(task).state == TaskState.BLOCKED) {
                    commitTasks(ok(tasksLogic.move(tasks, task, TaskState.READY, clock.now(), DiagCode.CANCELLED_BY_USER), "задача снова в очереди").orEmpty())
                }
                Outcome.success(if (text != null) "задача снова в очереди с ответом" else "задача снова в очереди")
            }
            CANCEL -> {
                for (s in open) closeSession(task, s.id)
                commitTasks(ok(tasksLogic.move(tasks, task, TaskState.CANCELLED, clock.now(), DiagCode.CANCELLED_BY_USER), "отмена задачи").orEmpty())
                Outcome.success("задача отменена")
            }
            else -> Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "вариант «$option» не к этому запросу")
        }
    }

    private fun resolveUnverified(task: TaskId, option: String, by: String, why: String = "принято без проверки ответом на запрос"): Outcome<String> {
        val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
        if (t.state != TaskState.COMPLETION_UNVERIFIED) return Outcome.failure(DiagCode.REQUEST_NOT_PENDING, "задача уже не COMPLETION_UNVERIFIED: ${t.state}", "task $task")
        return when (option) {
            WAIVE -> when (val c = tasksLogic.complete(tasks, task, clock.now(), by to why)) {
                is Outcome.Failure -> c
                is Outcome.Success -> Outcome.success("задача принята без проверки").also { commitTasks(c.value) }
            }
            CANCEL -> when (val c = tasksLogic.move(tasks, task, TaskState.CANCELLED, clock.now(), DiagCode.CANCELLED_BY_USER)) {
                is Outcome.Failure -> c
                is Outcome.Success -> Outcome.success("задача отменена").also { commitTasks(c.value) }
            }
            LATER -> Outcome.success("решение отложено")
            VERIFY -> when (val v = verifyTask(task)) {
                is Outcome.Failure -> v
                is Outcome.Success -> Outcome.success("проверка: задача ${v.value}")
            }
            else -> Outcome.failure(DiagCode.REQUEST_ANSWER_INVALID, "вариант «$option» не к этому запросу")
        }
    }

    /** Сессия задачи снята человеком: `CANCELLED`, аренда и дерево свободны. */
    private fun closeSession(task: TaskId, session: SessionId) {
        if (sessions.sessions[session]?.apiModel != null) return
        commitSessions(sessionsLogic.transition(sessions, session, SessionState.CANCELLED, clock.now(), DiagCode.CANCELLED_BY_USER).valueOrNull().orEmpty())
        releaseLease(session)
        releaseTree(task, session)
    }

    /**
     * Такт запросов: истёкшие — `EXPIRED`; запросы о задаче, которая ушла из
     * того состояния, о котором спрашивали, — сняты (ответ больше ничего
     * не решает, кнопка не должна действовать).
     */
    private fun settleRequests() {
        val now = clock.now()
        // Первый такт после запуска: запросы, истёкшие, пока приложение не работало, — снова, если
        // задача всё ещё ждёт (A-8). Не в `init`: уведомления и поля ниже него там ещё не готовы.
        if (!reaskedAtStart) {
            reaskedAtStart = true
            requests.requests.values.groupBy { it.subject }.values
                .map { rs -> rs.maxBy { it.createdAt.epochMillis } }
                .sortedBy { it.subject }
                .forEach(::reaskIfWaiting)
        }
        val stale = requests.pending.filter { r ->
            val state = r.task?.let { tasks.tasks[it]?.state }
            when (RequestPurpose.of(r.purpose)) {
                RequestPurpose.TASK_BLOCKED -> state != TaskState.BLOCKED
                RequestPurpose.TASK_UNVERIFIED -> state != TaskState.COMPLETION_UNVERIFIED
                // Слияние (аудит O-02): задача снова в работе — вопрос снят, новая проверка предложит слияние заново.
                RequestPurpose.TASK_MERGE -> state != TaskState.DONE
                // Ревью без итога (D-73): задача ушла из VERIFIED или ревью роли снова идёт — вопрос снят.
                RequestPurpose.TASK_REVIEW -> state != TaskState.VERIFIED || r.task?.let { t -> tasks.tasks[t]?.let { nextReview(it) != null } } == true
                else -> false
            }
        }
        val expired = UserRequests.expire(requests, now)
        val es = expired + stale.filter { !it.expired(now) }.map { RequestEvent.Cancelled(it.id, DiagCode.REQUEST_NOT_PENDING, now) }
        if (es.isNotEmpty()) commitRequests(es)
        expired.mapNotNull { requests.requests[it.request] }.forEach(::reaskIfWaiting)
        askMerges()
    }

    /** Истёкшие до запуска запросы уже пересмотрены (первый такт). */
    private var reaskedAtStart = false

    /**
     * Запрос истёк, а задача всё ещё ждёт человека (блок, «без проверки»,
     * ревью без итога) — тот же вопрос снова (аудит надёжности 2 ноября 2026,
     * A-8): телефон выключен сутки — и задача стояла молча, без уведомления.
     * «Решу позже» — ответ, а не истечение: такой запрос сам не возвращается.
     */
    private fun reaskIfWaiting(r: UserRequest) {
        if (r.state != com.dpsmpx.dpai.notifications.RequestState.EXPIRED || requests.pendingFor(r.subject) != null) return
        val t = r.task?.let { tasks.tasks[it] } ?: return
        if (t.archived) return
        val purpose = RequestPurpose.of(r.purpose) ?: return
        val waits = when (purpose) {
            RequestPurpose.TASK_BLOCKED -> t.state == TaskState.BLOCKED
            RequestPurpose.TASK_UNVERIFIED -> t.state == TaskState.COMPLETION_UNVERIFIED
            RequestPurpose.TASK_REVIEW -> t.state == TaskState.VERIFIED && nextReview(t) == null
            else -> false
        }
        if (waits) ask(purpose, r.kind, r.subject, r.title, r.body, r.options, r.task, r.session)
    }

    /** Журнал закрыт после отказа записи (A-4): контур стоит, пока оболочка не откроет журнал заново. */
    val storageBroken: Boolean get() = journal.isBroken

    /** Сколько записей в журнале контура (рост хранилища, ТЗ, §116). */
    fun eventCount(): Long = journal.position

    /** Инварианты ТЗ, §118 над текущим состоянием и журналом; пусто — держатся. */
    fun invariants(): List<Diagnostic> = Invariants.check(
        InvariantInput(
            accounts, sessions, tasks, worktrees, targets.map { it.id }.toSet(), journal.records(journal.activeFrom).map { it.event }, journal.activeFrom == 1L,
            merged, mergeApprovals.toMap(), problems.toList(),
        ),
    )

    /**
     * События в памяти — активный сегмент журнала (D-37), по порядку записи;
     * старшие — в сегментах на диске. Для поиска (ТЗ, §75): журнал дописывает
     * такт, поэтому вызывать под замком такта, как [tick].
     */
    fun recentEvents(): List<EventEnvelope> = journal.records(journal.activeFrom).map { it.event }

    /** Номер первой записи в памяти: записи до него — в сегментах на диске (D-37). */
    val eventsFrom: Long get() = journal.activeFrom

    /** Последние версии контекстов задач в памяти (ТЗ, §75); под замком такта, как [recentEvents]. */
    fun contexts(): List<ContextBundle> = contextOf.values.toList()

    /** Проект контура: репозиторий, ветка интеграции (ТЗ, §75 — поиск по проектам). */
    val projectConfig: ProjectConfig get() = config

    /** Последняя версия контекста задачи — что видел Claude в последнем ходе. */
    fun lastContext(task: TaskId): ContextBundle? = contextOf[task] ?: storedContext(task, report = false)


    /** Лента чата задачи по порядку (D-59): запросы человека, рассуждения и тексты модели, события. */
    fun chat(task: TaskId): List<ChatEntry> = chatOf[task]
        ?: documents?.read(docKey("chat", task))?.valueOrNull()?.let { TaskChat.fromJson(it.content).valueOrNull() }.orEmpty()

    /** Весь расход задачи, включая ранее завершённые сессии и перенос из API. */
    fun chatTokens(task: TaskId): ChatTokens {
        val origin = documents?.read(docKey("chat-tokens", task))?.let { stored ->
            when (stored) {
                is Outcome.Failure -> ChatTokens(incomplete = true)
                is Outcome.Success -> stored.value?.let { TaskChat.origin(it.content).valueOrNull() ?: ChatTokens(incomplete = true) }
            }
        } ?: ChatTokens()
        val own = sessions.forTask(task)
        val legacy = own.filter { it.apiModel != null && it.review == null && it.turn == 0 && it.usage.chatTokens.empty }.mapTo(hashSetOf()) { it.id }
        val initial = if (legacy.isEmpty()) origin else chat(task).asSequence().filter { it.session in legacy }
            .mapNotNull { it.work?.tokens }.fold(origin, ChatTokens::plus)
        return own.fold(initial) { total, session ->
            val observed = session.usage.chatTokens
            total + observed.copy(incomplete = observed.incomplete ||
                session.apiModel != null && session.turn > session.usage.turns + session.usage.unknownTurns)
        }
    }


    /** Очередь сообщений задачи (D-60) — для экрана и доставки. */
    fun queued(task: TaskId): List<QueuedMessage> =
        if (task in unavailableQueues.keys) emptyList() else queuedOf[task].orEmpty()

    private fun markQueueUnavailable(task: TaskId, failure: Outcome.Failure) {
        val review = documents?.reviewLastKnownGood(docKey("queued", task), QueuedMessages::isDeliveryPending,
            allowUnreadable = true)?.valueOrNull()
        val messages = review?.content?.let { QueuedMessages.readForRecovery(it).valueOrNull() }
        if (review != null && (messages != null || review.content == null))
            queueRecoveryReviews[task] = QueueRecoveryReview(review.revision, messages.orEmpty(), review.content == null, review.rawSizes)
        else queueRecoveryReviews.remove(task)
        val message = failure.errors.joinToString("; ") { it.code.name + ": " + it.message }
        if (unavailableQueues.put(task, message) != message) {
            problems += Diagnostic.of(DiagCode.STORAGE_CORRUPTED,
                "очередь задачи $task недоступна; исходный документ сохранён", causes = failure.errors)
        }
    }

    /** Проверяем долговечный снимок перед изменением или доставкой, а не только на экране. */
    private fun checkedQueued(task: TaskId): Outcome<List<QueuedMessage>> {
        val store = documents ?: return Outcome.success(queuedOf[task].orEmpty())
        val result = when (val read = readQueued(store, task)) {
            is Outcome.Failure -> read
            is Outcome.Success -> {
                val cached = queuedOf[task]
                if (cached != null && cached != read.value) {
                    Outcome.failure(DiagCode.STATE_CONFLICT, "очередь изменилась вне текущего контура; нужна сверка")
                } else read
            }
        }
        when (result) {
            is Outcome.Failure -> markQueueUnavailable(task, result)
            is Outcome.Success -> {
                unavailableQueues.remove(task)
                queueRecoveryReviews.remove(task)
                queuedOf[task] = result.value
            }
        }
        return result
    }

    private fun readQueued(store: DocumentStore, task: TaskId): Outcome<List<QueuedMessage>> =
        when (val read = store.read(docKey("queued", task))) {
            is Outcome.Failure -> read
            is Outcome.Success -> {
                if (read.value?.fromLastKnownGood == true) {
                    Outcome.failure(DiagCode.STORAGE_CORRUPTED,
                        "восстановлена прежняя копия очереди; нельзя автоматически повторять отправку")
                } else {
                    val parsed = read.value?.let { QueuedMessages.fromJson(it.content) } ?: Outcome.success(emptyList())
                    when (parsed) {
                        is Outcome.Failure -> parsed
                        is Outcome.Success -> Outcome.success(parsed.value, read.warnings + parsed.warnings)
                    }
                }
            }
        }

    fun queuedFor(session: SessionId): List<QueuedMessage> {
        val record = sessions.sessions[session] ?: return emptyList()
        return if (record.review == null && lastWork(record.task)?.id == session) queued(record.task) else emptyList()
    }

    fun queueUnavailableFor(session: SessionId): Boolean {
        val record = sessions.sessions[session] ?: return false
        return record.review == null && lastWork(record.task)?.id == session &&
            record.task in unavailableQueues.keys
    }

    /** Снимок для интерфейса уже прочитан потоком контура; UI не обращается к диску. */
    fun queueRecoveryFor(session: SessionId): QueueRecoveryReview? {
        val record = sessions.sessions[session] ?: return null
        return queueRecoveryReviews[record.task]?.takeIf {
            record.apiModel == null && queueUnavailableFor(session)
        }
    }

    /** Локальный просмотр и экспорт архивов последней рабочей CLI-сессии; не команды агента. */
    private fun queueArchiveTask(session: SessionId, task: TaskId): Boolean {
        val record = sessions.sessions[session] ?: return false
        return record.task == task && record.apiModel == null && record.review == null &&
            lastWork(task)?.id == session && tasks.tasks[task]?.archived == false
    }

    fun queueArchives(session: SessionId, task: TaskId): Outcome<List<String>> {
        if (!queueArchiveTask(session, task)) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "архив другой сессии")
        return documents?.recoveryArchives(docKey("queued", task))
            ?: Outcome.failure(DiagCode.STORAGE_UNAVAILABLE, "хранилище недоступно")
    }

    fun exportQueueArchive(session: SessionId, task: TaskId, revision: String): Outcome<ByteArray> {
        if (!queueArchiveTask(session, task)) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "архив другой сессии")
        return documents?.exportRecoveryArchive(docKey("queued", task), revision)
            ?: Outcome.failure(DiagCode.STORAGE_UNAVAILABLE, "хранилище недоступно")
    }

    /** Только явная сверка: прежние сообщения архивируются, но не становятся активными. */
    private fun acknowledgeQueueRecovery(session: SessionId, revision: String): Outcome<Unit> {
        val record = sessions.sessions[session] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии")
        val task = record.task
        if (record.apiModel != null || record.review != null || lastWork(task)?.id != session ||
            tasks.tasks[task]?.archived != false || turnRunning(task))
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "сверка доступна только в свободной последней рабочей CLI-сессии")
        val review = queueRecoveryFor(session)
        if (review == null || review.revision != revision)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "очередь изменилась; откройте сверку снова")
        val store = documents ?: return Outcome.failure(DiagCode.STORAGE_UNAVAILABLE, "хранилище недоступно")
        val saved = store.replaceLastKnownGood(docKey("queued", task), revision, QueuedMessages.toJson(emptyList()),
            QueuedMessages::isDeliveryPending, allowUnreadable = review.rawOnly)
        if (saved is Outcome.Failure) {
            markQueueUnavailable(task, saved)
            return saved
        }
        queuedOf[task] = emptyList()
        unavailableQueues.remove(task)
        queueRecoveryReviews.remove(task)
        say(task, ChatRole.EVENT, "сверка очереди завершена: исходные версии сохранены, автоматическая отправка отменена", session)
        return Outcome.success(Unit)
    }

    private fun setQueued(task: TaskId, list: List<QueuedMessage>): Outcome<Unit> {
        // Не перезаписываем неизвестный, устаревший или нечитаемый документ.
        val existing = checkedQueued(task)
        if (existing is Outcome.Failure) return existing
        val saved = saveTaskDocument("queued", task, QueuedMessages.toJson(list))
        if (saved is Outcome.Failure) {
            markQueueUnavailable(task, saved)
            return saved
        }
        queuedOf[task] = list
        unavailableQueues.remove(task)
        queueRecoveryReviews.remove(task)
        return saved
    }

    private fun withdrawQueued(session: SessionId, revision: String, index: Int): Outcome<Unit> {
        val record = sessions.sessions[session] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой сессии")
        val task = record.task
        if (record.review != null || lastWork(task)?.id != session) {
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "отменить отправку можно в последней рабочей сессии")
        }
        val list = when (val queue = checkedQueued(task)) {
            is Outcome.Failure -> return queue
            is Outcome.Success -> queue.value
        }
        if (index !in list.indices || revision != QueuedMessages.revision(list)) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "Очередь изменилась, сообщение могло уже уйти. Откройте очередь снова")
        }
        val history = chat(task)
        val echo = QueuedMessages.legacyEchoes(list, history)[index]
        if (echo != null) {
            val saved = setChat(task, history.filterIndexed { i, _ -> i != echo && i != echo + 1 })
            if (saved is Outcome.Failure) return saved
        }
        val removed = setQueued(task, list.filterIndexed { i, _ -> i != index })
        if (removed is Outcome.Failure) {
            if (echo != null) setChat(task, history)
            return removed
        }
        say(task, ChatRole.EVENT, "отложенная отправка отменена", session)
        return removed
    }

    /** Записать намерение до handoff и до любого изменения состояния задачи. */
    private fun prepareQueueDelivery(task: TaskId, session: SessionId, list: List<QueuedMessage>, next: String,
                                     binding: com.dpsmpx.dpai.contexts.CliFileBinding?): Outcome<Unit> {
        val existing = checkedQueued(task)
        if (existing is Outcome.Failure) return existing
        if (existing.valueOrNull() != list || list.isEmpty())
            return Outcome.failure(DiagCode.STATE_CONFLICT, "очередь изменилась перед передачей")
        if (documents != null) {
            val marked = saveTaskDocument("queued", task, QueuedMessages.toJson(list, deliveryPending = true))
            if (marked is Outcome.Failure) {
                markQueueUnavailable(task, marked)
                return marked
            }
        }
        if (writeHandoff(task, session, HandoffReason.MANUAL, next, binding, requireSaved = documents != null) == null) {
            val failure = Outcome.failure(DiagCode.STORAGE_IO_FAILED, "handoff очереди не сохранён")
            markQueueUnavailable(task, failure)
            return failure
        }
        return Outcome.success(Unit)
    }

    private fun recordQueueDelivery(task: TaskId, session: SessionId, list: List<QueuedMessage>) {
        val echoes = QueuedMessages.legacyEchoes(list, chat(task))
        val store = documents
        val cleared = if (store == null) Outcome.success(Unit) else {
            // Отметка обязана совпасть с переданной очередью; неизвестное не заменяется.
            val marked = store.read(docKey("queued", task))
            val doc = marked.valueOrNull()
            if (marked is Outcome.Failure) marked
            else if (doc == null || doc.fromLastKnownGood || !QueuedMessages.isDeliveryPending(doc.content) ||
                QueuedMessages.readForRecovery(doc.content).valueOrNull() != list)
                Outcome.failure(DiagCode.STATE_CONFLICT, "намерение передачи очереди изменилось")
            else saveTaskDocument("queued", task, QueuedMessages.toJson(emptyList()))
        }
        if (cleared is Outcome.Failure) {
            markQueueUnavailable(task, cleared)
        } else {
            queuedOf[task] = emptyList()
            unavailableQueues.remove(task)
            queueRecoveryReviews.remove(task)
        }
        val questions = list.mapIndexedNotNull { index, message ->
            if (index in echoes) null else TaskChat.entry(clock.now(), ChatRole.USER, message.text, session)
        }
        say(task, questions + TaskChat.entry(clock.now(), ChatRole.EVENT, QueuedMessages.DELIVERED, session))
    }

    /**
     * Доставить очередь (D-60): одно сообщение из всех ждавших — новый ход
     * той же сессии провайдера (handoff `MANUAL`, `--resume`), задача снова в
     * плане; модель и усилие — последние заданные. Сессия прервана
     * (`PAUSED`) — handoff как при прерывании; завершена — handoff к ней, без
     * проверки этого хода: работа продолжается.
     */
    private fun deliverQueued(task: TaskId, session: SessionId, state: SessionState) {
        val list = checkedQueued(task).valueOrNull().orEmpty()
        if (list.isEmpty()) {
            // Старый ход завершается штатно; повреждённая очередь остаётся для сверки.
            if (state == SessionState.PAUSED) handOff(task, session) else finish(task, session)
            return
        }
        val text = list.joinToString("\n\n") { it.text }
        val next = "запрос пользователя: $text"
        val merged = com.dpsmpx.dpai.contexts.CliFileBinding.merge(list.mapNotNull { it.fileBinding })
        val binding = merged.valueOrNull()
        val checked = if (merged is Outcome.Failure) merged else if (binding == null) Outcome.success(Unit) else {
            when (val profile = config.contextProfile()) {
                is Outcome.Failure -> profile
                is Outcome.Success -> checkFileBinding(task, profile.value, binding)
            }
        }
        if (checked is Outcome.Failure || prepareQueueDelivery(task, session, list, next, binding) is Outcome.Failure) {
            // Очередь сохраняется. Текущий ход заканчивается независимо от отказа передачи.
            waiting(task, "Очередь требует повторной сверки или отмены", DiagCode.STATE_CONFLICT)
            if (state == SessionState.PAUSED) handOff(task, session) else finish(task, session)
            return
        }
        if (state == SessionState.PAUSED) {
            completeHandoff(task, session)
        } else {
            releaseTree(task, session)
            commitTasks(ok(tasksLogic.continueLater(tasks, task, clock.now()), "сообщение после хода").orEmpty())
        }
        applyQueuedPolicy(task, list)
        recordQueueDelivery(task, session, list)
    }

    private fun applyQueuedPolicy(task: TaskId, list: List<QueuedMessage>) {
        val model = list.lastOrNull { it.model != null }?.model
        val effort = list.lastOrNull { it.effort != null }?.effort
        if (model == null && effort == null) return
        val t = tasks.tasks.getValue(task)
        val policy = runCatching { t.policy.copy(model = model ?: t.policy.model, effort = effort ?: t.policy.effort) }.getOrNull() ?: return
        commitTasks(ok(tasksLogic.setPolicy(tasks, task, policy, clock.now()), "модель запроса из очереди").orEmpty())
    }

    /**
     * Очередь задачи, чей ход кончился не итогом и не прерыванием (сбой,
     * блок, задача завершена или ждёт проверки): уходит, как только ход
     * снова можно начать — тем же запросом в последнюю сессию (D-60).
     */
    private fun deliverIdleQueues() {
        for (task in queuedOf.keys.toList().sortedBy { it.value }) {
            val list = queued(task).takeIf { it.isNotEmpty() } ?: continue
            if (turnRunning(task)) continue
            val current = tasks.tasks[task] ?: continue
            if (current.held || current.lastReason == DiagCode.CHAT_POLL_WAITING) continue
            val state = current.state
            if (state in setOf(TaskState.RUNNING, TaskState.IMPLEMENTED, TaskState.VERIFYING, TaskState.VERIFIED)) continue
            // Последняя рабочая сессия: сессия ревью (D-73) запросов не принимает.
            val last = lastWork(task) ?: continue
            if (last.apiModel != null || apiRecoveryReason(task) != null) continue
            if (last.state !in WAIT_STATES && !last.terminal) continue
            if (checkedQueued(task).valueOrNull() != list) continue
            // Явный запрос уже приготовил следующий ход этой сессии. Очередь дождётся его конца.
            val handoff = handoffs.latest(task)
            if (handoff?.session == last.id && handoff.reason in setOf(HandoffReason.MANUAL, HandoffReason.TURN_FINISHED)) continue
            val merged = com.dpsmpx.dpai.contexts.CliFileBinding.merge(list.mapNotNull { it.fileBinding })
            if (merged is Outcome.Failure) {
                waiting(task, "Ссылки очереди требуют повторной сверки или отмены", DiagCode.STATE_CONFLICT)
                continue
            }
            val r = sendToSession(last.id, list.joinToString("\n\n") { it.text }, list.lastOrNull { it.model != null }?.model,
                list.lastOrNull { it.effort != null }?.effort, false, echo = false, fileBinding = merged.valueOrNull())
            // sendToSession записывает намерение до handoff. Очистка после принятия;
            // при неизвестном исходе прежняя очередь не доставляется автоматически.
            if (r is Outcome.Success) recordQueueDelivery(task, last.id, list)
        }
    }

    /** Фоновые команды прошлых сессий задачи (D-66). */
    fun background(task: TaskId): List<BackgroundJob> = backgroundOf[task]
        ?: documents?.read(docKey("background", task))?.valueOrNull()?.let { BackgroundJobs.fromJson(it.content).valueOrNull() }.orEmpty()

    /** Слот, выбранный человеком для следующего хода задачи (D-66); не выбран — `null`. */
    fun pinned(task: TaskId): ExecutionTargetId? = pinOf[task]
        ?: documents?.read(docKey("pin", task))?.valueOrNull()?.let { TaskPin.fromJson(it.content).valueOrNull() }?.also { pinOf[task] = it }

    private fun setPin(task: TaskId, target: ExecutionTargetId?) {
        if (target == null) {
            pinOf.remove(task)
            documents?.delete(docKey("pin", task))
        } else {
            pinOf[task] = target
            saveTaskDocument("pin", task, TaskPin.toJson(target))
        }
    }

    /** Имя target для человека — его подпись; неизвестен — id (D-13). */
    private fun targetName(target: ExecutionTargetId): String = targets.firstOrNull { it.id == target }?.label ?: target.value

    /** Имя слота target для ленты: подписка и каталог слота; слота нет — id target. */
    private fun slotLabel(target: ExecutionTargetId): String =
        accounts.slots.values.firstOrNull { it.targetId == target }?.let { slot ->
            (accounts.subscriptions[slot.subscriptionId]?.label ?: "") + " · " + slot.configDir.substringAfterLast('/')
        } ?: target.value

    /**
     * Ручной перенос задачи на слот [target] (D-66): следующий ход — там,
     * свежей сессией с handoff, перепиской и фоновыми процессами; идущий
     * ход и фоновые процессы не прерываются. Выбор — на один ход: дальше
     * задача снова идёт по общим правилам (запас окна, передача у предела).
     */
    private fun moveTask(task: TaskId, target: ExecutionTargetId): Outcome<TaskState> {
        val t = tasks.tasks[task] ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
        if (targets.none { it.id == target }) return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "этот слот не берёт задачи проекта", "target $target")
        if (target in control.disabledTargets) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "слот не принимает новые задачи", "target $target")
        setPin(task, target)
        val when_ = if (turnRunning(task)) "после текущего хода" else "со следующего хода"
        say(task, ChatRole.EVENT, "перенос на ${slotLabel(target)} по выбору человека — $when_, с контекстом задачи")
        return Outcome.success(t.state)
    }

    /**
     * Переписка задачи для свежей сессии (D-66): запросы человека и ответы
     * прошлых сессий — последние, кратко; рассуждений и событий нет.
     */
    private fun transcriptSource(task: TaskId): ContextSource? {
        val history = chat(task)
        val pending = QueuedMessages.legacyEchoes(queued(task), history).values.toSet()
        return TaskHistoryContext.transcript(config.project, if (pending.isEmpty()) history else history.filterIndexed { i, _ -> i !in pending })
    }

    /** Фоновые процессы прошлых сессий (D-66): данные, а не доверенные команды. */
    private fun backgroundSource(task: TaskId): ContextSource? = TaskHistoryContext.background(config.project, background(task))

    /** Дописать в ленту чата задачи (D-59) и сохранить документ. */
    private fun say(task: TaskId, entries: List<ChatEntry>) {
        if (entries.isEmpty()) return
        setChat(task, TaskChat.append(chat(task), entries))
    }

    private fun setChat(task: TaskId, entries: List<ChatEntry>): Outcome<Unit> {
        val saved = saveTaskDocument("chat", task, TaskChat.toJson(entries))
        if (saved is Outcome.Success) chatOf[task] = entries
        return saved
    }

    private fun say(task: TaskId, role: ChatRole, text: String, session: SessionId? = null) = say(task, listOf(TaskChat.entry(clock.now(), role, text, session)))

    /**
     * Итоговые сообщения ходов (D-42): что модель сказала, остановившись, —
     * целиком, в документ задачи `messages`, раньше реакции на исход хода.
     */
    private fun recordTurnMessages(session: SessionId, turns: List<com.dpsmpx.dpai.execution.claude.ClaudeTurn>) {
        if (turns.isEmpty()) return
        val rec = sessions.sessions.getValue(session)
        var list = turnMessages(rec.task)
        for ((i, t) in turns.withIndex()) {
            val text = t.text?.takeIf { it.isNotBlank() } ?: continue
            val turn = rec.turn - (turns.size - 1 - i)
            list = TurnMessages.append(list, TurnMessage(session, turn, clock.now(), t.status.name, rec.usage.lastPrompt?.model, text))
        }
        messagesOf[rec.task] = list
        saveTaskDocument("messages", rec.task, TurnMessages.toJson(list))
    }

    /** Дерево из привязки задачи (D-132). Читать под синхронизацией контроллера: treeOf изменяет такт. */
    fun taskWorktree(task: TaskId): com.dpsmpx.dpai.git.Worktree? = treeOf[task]?.let { worktrees.worktrees[it] }?.takeIf { !it.removed }

    private fun checkFileBinding(task: TaskId, profile: ContextProfile, binding: com.dpsmpx.dpai.contexts.CliFileBinding): Outcome<Unit> {
        val tree = taskWorktree(task) ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "дерево ссылок недоступно")
        if (profile.restricted || config.chatArtifactRevision?.invoke(task, tree, profile) != binding.revision ||
            binding.paths.any { !profile.canRead(it) }) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "рабочее дерево или профиль ссылок изменились")
        }
        val verify = config.chatFileReferences ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "проверка ссылок недоступна на этом target")
        return verify(task, tree, profile, binding)
    }

    private fun bindChatArtifacts(task: TaskId, session: SessionId, profile: ContextProfile): Boolean {
        val store = documents ?: return false
        val revision = config.chatArtifactRevision ?: return false
        val tree = taskWorktree(task)?.takeIf { it.owner == session } ?: return false
        val saved = ChatArtifactBinding.write(store, session, revision(task, tree, profile))
        if (saved is Outcome.Failure) problems += saved.errors
        return saved.isSuccess
    }

    /** Сверяется с текущим деревом и профилем в оболочке перед чтением файла. */
    fun chatArtifactRevision(task: TaskId, session: SessionId): Outcome<String?> {
        val record = sessions.sessions[session]
        val store = documents
        if (record?.task != task || record.review != null || store == null) return Outcome.success(null)
        return ChatArtifactBinding.read(store, session)
    }

    /** Зафиксировать разрешённое чтение под замком, вызвать после освобождения (D-133). */
    fun workspaceGitProbe(path: String, timeout: kotlin.time.Duration? = null): Outcome<() -> Outcome<com.dpsmpx.dpai.git.GitStatus>> {
        val repo = config.repository ?: return Outcome.failure(DiagCode.UNSUPPORTED, "репозиторий не настроен")
        val g = git ?: return Outcome.failure(DiagCode.UNSUPPORTED, "клиент Git не готов")
        if (path != repo.root && worktrees.worktrees.values.none { !it.removed && it.repository == repo.id && it.path == path }) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "путь больше не принадлежит рабочему проекту")
        }
        return Outcome.success({
            when (val status = g.status(path, 256 * 1024, timeout)) {
                is Outcome.Failure -> status
                is Outcome.Success -> if (status.value.head?.matches(Regex("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) == false) {
                    Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, "Git вернул некорректный HEAD")
                } else status
            }
        })
    }

    /** Отобранные оболочкой пути, без внешнего diff/textconv; исполнение после освобождения замка. */
    fun workspaceDiffProbe(path: String, head: String, paths: List<String>): Outcome<() -> Outcome<com.dpsmpx.dpai.execution.process.Completed>> {
        when (val allowed = workspaceGitProbe(path)) { is Outcome.Failure -> return allowed; is Outcome.Success -> Unit }
        val client = git ?: return Outcome.failure(DiagCode.UNSUPPORTED, "клиент Git не готов")
        if (paths.isEmpty() || paths.size > 50) return Outcome.failure(DiagCode.VALUE_INVALID, "diff требует 1–50 путей")
        return Outcome.success({ client.run(com.dpsmpx.dpai.git.GitOp.DIFF_FILES, path,
            listOf(head) + paths.map { "./$it" }, maxStdoutChars = 16_001, allowTruncated = true,
            timeoutOverride = kotlin.time.Duration.parse("20s")) })
    }

    /** Только штатный LOG без пользовательских argv и внешних обработчиков. */
    fun workspaceLogProbe(path: String): Outcome<() -> Outcome<com.dpsmpx.dpai.execution.process.Completed>> {
        when (val allowed = workspaceGitProbe(path)) { is Outcome.Failure -> return allowed; is Outcome.Success -> Unit }
        val client = git ?: return Outcome.failure(DiagCode.UNSUPPORTED, "клиент Git не готов")
        return Outcome.success({ client.run(com.dpsmpx.dpai.git.GitOp.LOG, path, maxStdoutChars = 12_000,
            allowTruncated = true, timeoutOverride = kotlin.time.Duration.parse("20s")) })
    }

    /**
     * Изменения задачи (D-42): от базы ветки интеграции до рабочего дерева
     * задачи, а после его уборки — до ветки задачи. Только чтение; дерево
     * ищется в неизменяемом снимке [worktrees], поэтому вызов безопасен вне
     * потока такта (экран, канал управления).
     */
    fun taskDiff(task: TaskId, maxChars: Int = com.dpsmpx.dpai.orchestrator.git.TaskDiff.MAX_CHARS): Outcome<com.dpsmpx.dpai.orchestrator.git.TaskDiff> {
        val g = git ?: return Outcome.failure(DiagCode.UNSUPPORTED, "у проекта нет репозитория: изменений задачи нет", "task $task")
        val repo = config.repository ?: return Outcome.failure(DiagCode.UNSUPPORTED, "у проекта нет репозитория: изменений задачи нет", "task $task")
        val base = config.integrationBranch ?: return Outcome.failure(DiagCode.UNSUPPORTED, "у проекта нет ветки интеграции", "task $task")
        if (task !in tasks.tasks) return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет такой задачи", "task $task")
        val branch = TASK_BRANCH + task.value
        val tree = worktrees.worktrees.values.firstOrNull { it.branch == branch && !it.removed }
        return com.dpsmpx.dpai.orchestrator.git.TaskDiff.load(g, tree?.path ?: repo.root, base, if (tree != null) null else branch, maxChars)
    }

    /** Итоговые сообщения ходов задачи по порядку — для окна задачи (D-42). */
    fun turnMessages(task: TaskId): List<TurnMessage> = messagesOf[task]
        ?: documents?.read(docKey("messages", task))?.valueOrNull()?.let { TurnMessages.fromJson(it.content).valueOrNull() }.orEmpty()

    /**
     * Работает ли Git проекта (самодиагностика, ТЗ, §79): итог последней
     * операции Git контура или проверки [checkGit]; неизвестно — `null`
     * (D-13: не «здоров»).
     */
    @Volatile
    var gitOk: Boolean? = null
        private set

    /** Проверить Git проекта: `git status` в каталоге репозитория. Без репозитория — ничего. */
    fun checkGit() {
        val repo = config.repository ?: return
        val g = git ?: return
        gitOk = g.status(repo.root) is Outcome.Success
    }

    /** Время контура (D-07) — для снимков снаружи. */
    fun now(): com.dpsmpx.dpai.core.clock.Timestamp = clock.now()

    /** Что ход сессии делает сейчас (D-42): только в памяти, для экрана. */
    fun live(session: SessionId): com.dpsmpx.dpai.sessions.LiveTurn? = driver.live(session)

    /** Отчёт расхода (D-40; `docs/EFFICIENCY.md`, §9). */
    fun usage(): com.dpsmpx.dpai.monitoring.UsageReport = com.dpsmpx.dpai.monitoring.UsageReport.build(sessions, tasks)

    fun dashboard(): DashboardView =
        Dashboard.build(sessions, tasks, accounts, emptyMap(), Measure.observed(mergesState.pending.size), sessionsLogic, clock.now())

    companion object {
        /** Сколько последних решений об уведомлениях держать в памяти. */
        const val POSTED_KEEP = 500

        /** Сессии, которые не опрашиваются: ждут человека или сверки. */
        /** Ветка дерева задачи: по ней дерево узнаётся после перезапуска. */
        private const val TASK_BRANCH = "task/"

        /** Каталоги и файлы, которые порождают сборка и запуск, а не автор: кеши байткода, зависимостей, проверок. */
        private val ARTIFACT_DIRS = setOf("__pycache__", ".pytest_cache", ".mypy_cache", ".ruff_cache", "node_modules", ".gradle", ".tox", ".venv")
        private val ARTIFACT_FILES = Regex(""".*\.(pyc|pyo)$|(^|.*/)\.DS_Store$""")

        /** Что из изменённого коммитится: без кешей и артефактов ([ARTIFACT_DIRS], [ARTIFACT_FILES]). */
        fun committable(files: List<String>): List<String> =
            files.filter { f -> f.split('/').none { it in ARTIFACT_DIRS } && !ARTIFACT_FILES.matches(f) }

        /** Ключ источника «что среда делает сама» (D-40). */
        const val ENVIRONMENT_SOURCE = "orchestrator:environment"

        /** Ключ источника карты кода (D-171). */
        const val CODE_MAP_SOURCE = "code:map"
        private const val MAX_MAP_PATHS = 50

        /** Переписка задачи и фоновые процессы — в свежей сессии после прошлых (D-66). */
        const val TRANSCRIPT_SOURCE = "orchestrator:transcript"
        const val BACKGROUND_SOURCE = "orchestrator:background"

        /** Ключ источника с выжимкой проваленной проверки (D-40). */
        const val VERIFICATION_SOURCE = "tool:verification"

        /** Ключ источника с выжимкой блокирующего ревью (D-73, п. 3). */
        const val REVIEW_SOURCE = "tool:review"

        /** Изменённых файлов в handoff — не больше: список, а не дамп рабочего дерева. */
        private const val MAX_HANDOFF_FILES = 200

        private val WAIT_STATES = setOf(SessionState.PAUSED, SessionState.BLOCKED, SessionState.RECOVERY_PENDING)

        /** Сколько последних отказов держит [problems]; все — в журнале приложения. */
        const val KEPT_PROBLEMS = 200

        /** Как часто такт сверяет сессии в `RECOVERY_PENDING` с target (A-44). */
        val RECONCILE_EVERY: Duration = 1.minutes

        /** Пауза перед новым запуском, когда target недоступен до начала хода (A-50). */
        val TARGET_RETRY: Duration = 1.minutes

        /** Варианты ответов на запросы оркестратора (D-44). */
        const val RETRY = "retry"
        const val REPLY = "reply"
        const val CANCEL = "cancel"
        const val WAIVE = "waive"
        const val LATER = "later"
        const val ACK = "ack"
        const val VERIFY = "verify"
        const val MERGE = "merge"
        const val DECLINE = "decline"

        /** Канал ответа — короткое слово латиницей (`notification`, `overlay`, `app`, `cli`). */
        private val CHANNEL = Regex("[a-z]{1,16}")
    }
}

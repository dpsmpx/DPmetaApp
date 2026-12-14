package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AccountEvent
import com.dpsmpx.dpai.accounts.Accounts
import com.dpsmpx.dpai.accounts.AccountsState
import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.contexts.AgentEvidenceKind
import com.dpsmpx.dpai.contexts.AgentMessage
import com.dpsmpx.dpai.contexts.AgentMessageStatus
import com.dpsmpx.dpai.contexts.AgentMessageType
import com.dpsmpx.dpai.contexts.ArchitectureDecision
import com.dpsmpx.dpai.contexts.ContextBundle
import com.dpsmpx.dpai.contexts.ContextCodec
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.ContextSource
import com.dpsmpx.dpai.contexts.Handoff
import com.dpsmpx.dpai.contexts.HandoffReason
import com.dpsmpx.dpai.contexts.Handoffs
import com.dpsmpx.dpai.contexts.SourceLevel
import com.dpsmpx.dpai.contexts.agentMessageSource
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.events.EventEnvelope
import com.dpsmpx.dpai.core.events.EventType
import com.dpsmpx.dpai.core.events.StreamRef
import com.dpsmpx.dpai.core.hashing.ContentHash
import com.dpsmpx.dpai.core.ids.ApprovalId
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.ids.RequestId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.ids.WorktreeId
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.operation.Actor
import com.dpsmpx.dpai.core.operation.ActorKind
import com.dpsmpx.dpai.core.operation.OperationResult
import com.dpsmpx.dpai.core.operation.Provenance
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.withDiagnostics
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.state.SessionState
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.execution.claude.ClaudeRunner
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
import com.dpsmpx.dpai.notifications.RequestAnswer
import com.dpsmpx.dpai.notifications.RequestEvent
import com.dpsmpx.dpai.notifications.RequestKind
import com.dpsmpx.dpai.notifications.RequestNotifications
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpai.notifications.UserRequests
import com.dpsmpx.dpai.notifications.UserRequestsState
import com.dpsmpx.dpai.orchestrator.accounts.AccountNotifications
import com.dpsmpx.dpai.orchestrator.accounts.AccountsProjection
import com.dpsmpx.dpai.orchestrator.accounts.accountEnvelopes
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.orchestrator.commands.CommandInbox
import com.dpsmpx.dpai.orchestrator.commands.OperationRecord
import com.dpsmpx.dpai.orchestrator.commands.OperationsProjection
import com.dpsmpx.dpai.orchestrator.commands.OperationsState
import com.dpsmpx.dpai.orchestrator.commands.TaskCommand
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import com.dpsmpx.dpai.orchestrator.commands.executorSwitchEnvelope
import com.dpsmpx.dpai.orchestrator.commands.operationEnvelopes
import com.dpsmpx.dpai.orchestrator.commands.sessionLimitEnvelope
import com.dpsmpx.dpai.orchestrator.commands.targetEnabledEnvelope
import com.dpsmpx.dpai.orchestrator.efficiency.Continuation
import com.dpsmpx.dpai.orchestrator.efficiency.EfficiencyPolicy
import com.dpsmpx.dpai.orchestrator.efficiency.ModelRouter
import com.dpsmpx.dpai.orchestrator.efficiency.WorkingSet
import com.dpsmpx.dpai.orchestrator.git.GitService
import com.dpsmpx.dpai.orchestrator.git.WorktreesProjection
import com.dpsmpx.dpai.orchestrator.git.worktreeEnvelopes
import com.dpsmpx.dpai.orchestrator.recovery.OrphanScan
import com.dpsmpx.dpai.orchestrator.recovery.Reconciler
import com.dpsmpx.dpai.orchestrator.recovery.Resolution
import com.dpsmpx.dpai.orchestrator.requests.UserRequestsProjection
import com.dpsmpx.dpai.orchestrator.requests.requestEnvelopes
import com.dpsmpx.dpai.orchestrator.review.Review
import com.dpsmpx.dpai.orchestrator.sessions.SessionsProjection
import com.dpsmpx.dpai.orchestrator.sessions.sessionEnvelopes
import com.dpsmpx.dpai.orchestrator.tasks.TaskPlanRecord
import com.dpsmpx.dpai.orchestrator.tasks.TasksProjection
import com.dpsmpx.dpai.orchestrator.tasks.taskEnvelopes
import com.dpsmpx.dpai.orchestrator.verification.CompletionFlow
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.security.Sensitivity
import com.dpsmpx.dpai.sessions.AccountFact
import com.dpsmpx.dpai.sessions.SessionDriver
import com.dpsmpx.dpai.sessions.SessionEvent
import com.dpsmpx.dpai.sessions.Sessions
import com.dpsmpx.dpai.sessions.SessionsState
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.document.StoredDocument
import com.dpsmpx.dpai.storage.journal.EventJournal
import com.dpsmpx.dpai.storage.snapshot.Projection
import com.dpsmpx.dpai.storage.snapshot.SnapshotStore
import com.dpsmpx.dpai.storage.snapshot.StateRecovery
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.tasks.ReviewRole
import com.dpsmpx.dpai.tasks.TaskEvent
import com.dpsmpx.dpai.tasks.TaskPolicy
import com.dpsmpx.dpai.tasks.TaskRecord
import com.dpsmpx.dpai.tasks.Tasks
import com.dpsmpx.dpai.tasks.TasksState
import com.dpsmpx.dpai.verification.VerificationReport
import com.dpsmpx.dpai.verification.Verifier
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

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
    internal val clock: Clock,
    internal val ids: IdGenerator,
    internal val random: RandomSource,
    private val journal: EventJournal,
    private val runner: ClaudeRunner,
    internal val config: ProjectConfig,
    internal val targets: List<TargetSlot>,
    internal val git: GitService?,
    internal val verifier: Verifier,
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
    internal val documents: DocumentStore? = null,
    /** Слой экономии контекста и токенов (D-40); [EfficiencyPolicy.LEGACY] — как до него. */
    internal val efficiency: EfficiencyPolicy = EfficiencyPolicy.DEFAULT,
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
    internal val externalPause: () -> Boolean = { false },
    /** Сессии соседних контуров на общих target (D-179): места делятся между проектами. */
    private val neighbours: NeighbourLoad = NeighbourLoad.NONE,
    internal val automationGate: com.dpsmpx.dpai.automation.AutomationGate = com.dpsmpx.dpai.automation.AutomationGate.NONE,
    internal val aiAdmission: AiAdmission = AiAdmission.global,
) {
    private val recorder = EventRecorder(ids, clock)

    /** Занято на [target]: свои незавершённые сессии и соседей (D-179). */
    internal fun activeOn(target: ExecutionTargetId): Int = sessions.sessions.values.count { !it.terminal && it.target == target } + neighbours.sessions(target)

    /** Занято всего: свои незавершённые сессии и соседей — для предела контура (D-42, п. 6; D-179). */
    internal fun activeTotal(): Int = sessions.sessions.values.count { !it.terminal } + neighbours.total()
    private var lastSnapshotAt = 0L
    internal val accountsLogic = Accounts()
    internal val sessionsLogic = Sessions()
    internal val tasksLogic = Tasks()
    internal val driver = SessionDriver(sessionsLogic, runner, clock)
    internal val completion = CompletionFlow(tasksLogic, verifier, git, clock)
    internal val router = ModelRouter(efficiency.routing)
    val handoffs = Handoffs()
    internal val overlap = OverlapPolicy()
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
    internal fun requireTreeId(task: TaskId): WorktreeId = treeOf.getValue(task)
    internal fun assignedTree(task: TaskId): WorktreeId? = treeOf[task]
    internal fun bindTree(task: TaskId, tree: WorktreeId) { treeOf[task] = tree }
    internal fun unbindTree(task: TaskId) { treeOf.remove(task) }

    internal val communication = TaskCommunication(config.project, journal)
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
    internal val queues = QueueSnapshots()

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
    internal fun docKey(kind: String, task: TaskId) = "$kind-${task.value.lowercase()}"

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
                    if (queue.value.isNotEmpty()) queues.publish(t.id, queue.value)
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

    internal fun activeContext(task: TaskId): ContextBundle? = contextOf[task]
    internal fun sentContextFor(task: TaskId): ContextBundle? = sentOf[task]
    internal fun markContextSent(task: TaskId, bundle: ContextBundle) { sentOf[task] = bundle }
    internal fun rememberContext(task: TaskId, bundle: ContextBundle) {
        if (contextOf[task] !== bundle) saveTaskDocument("context", task, bundle.toJson())
        contextOf[task] = bundle
    }

    internal fun toolContext(task: TaskId): ContextSource? = toolOf[task]
    internal fun rememberToolContext(task: TaskId, source: ContextSource) { toolOf[task] = source }
    internal fun workingSet(task: TaskId): WorkingSet? = workingOf[task]
    internal fun unsupportedOptions(target: ExecutionTargetId): Set<String> = unsupportedFlags[target].orEmpty()
    internal fun takeReviewOutput(session: SessionId) = reviewOutput.remove(session)

    /**
     * Прежний контекст задачи из её документа — когда в памяти его нет: задача
     * была завершена и открыта снова явной операцией (`commitTasks`) или
     * приложение перезапускалось. Так у повтора — новая версия того же
     * контекста, а не новый контекст (`docs/CONTEXT_MODEL.md`).
     */
    internal fun storedContext(task: TaskId, report: Boolean = true): ContextBundle? {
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
    internal fun saveTaskDocument(kind: String, task: TaskId, json: com.dpsmpx.dpai.core.serialization.JsonObject): Outcome<Unit> {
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

    internal val inBatch: Boolean get() = pending != null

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

    internal fun recordAgentMessage(task: TaskId, fields: AgentMessageFields) =
        write(listOf(recorder.envelope(EventType.TASK_COMMUNICATION_RECORDED, StreamRef.of(task), clock.now(),
            fields.json(), AgentMessage.correlationFor(task))))

    internal fun testMessage(task: TaskId, report: VerificationReport) {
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

    internal fun implementationMessage(task: TaskId, session: SessionId, commit: String, changed: List<String>?) {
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
    internal fun <T> batch(body: () -> T): T {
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

    internal fun commitSessions(es: List<SessionEvent>) {
        write(recorder.sessionEnvelopes(es))
        sessions = Sessions.applyAll(sessions, es)
    }

    internal fun commitWorktrees(es: List<WorktreeEvent>) {
        write(recorder.worktreeEnvelopes(es))
        worktrees = Worktrees.applyAll(worktrees, es)
    }

    internal fun commitMerges(es: List<MergeEvent>) {
        write(recorder.mergeEnvelopes(es))
        mergesState = es.fold(mergesState, MergesProjection::applyEvent)
    }

    internal fun commitRequests(es: List<RequestEvent>) {
        write(recorder.requestEnvelopes(es))
        requests = UserRequests.applyAll(requests, es)
        // Закрытый запрос: следующий по тому же предмету — новое уведомление, а не обновление старого.
        for (e in es) if (requests.requests[e.request]?.terminal == true) requests.requests[e.request]?.let { notifications.resolve(RequestNotifications.key(it)) }
    }

    internal fun commitTasks(es: List<TaskEvent>) {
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

    internal fun <T> ok(o: Outcome<T>, what: String): T? = when (o) {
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

    internal fun handoverOffer(task: TaskId): String? {
        val t = tasks.tasks[task] ?: return null
        val to = handoverCandidates(task).takeIf { it.isNotEmpty() } ?: return null
        return "у всех слотов ${t.policy.executor.title} предел — задачу можно передать: ${to.joinToString { it.title }} (кнопка у задачи; автоматически — настройкой «Передавать задачи у предела»)"
    }

    internal fun clearWaiting(task: TaskId) { lastWaiting.remove(task) }

    internal fun waiting(task: TaskId, why: String, code: DiagCode = DiagCode.ACCOUNT_NONE_AVAILABLE) {
        if (lastWaiting.put(task, why) == why) return
        taskNotify(task, "waiting", NotificationCategory.INFO, "Задача ждёт", why)
        problems += Diagnostic.warning(code, "${taskTitle(task)}: $why", "task $task")
    }

    /** Предпросмотр существующей очереди под замком контура, без создания сессий. */
    fun apiQueueRoutes(profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
        fresh: (TaskRecord) -> com.dpsmpx.dpai.tasks.TaskFacts = { com.dpsmpx.dpai.tasks.TaskFacts() },
        only: TaskId? = null,
    ): Outcome<List<com.dpsmpx.dpai.tasks.ApiQueueRoute>> =
        planApiRoutes(profiles, fresh, only)

    /** Предварительный выбор под замком контура. Fresh получены доверенным адаптером. */
    fun previewApiLaunch(task: TaskId, selected: AiModelRef, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
        fresh: com.dpsmpx.dpai.tasks.TaskFacts): Outcome<ApiTaskLaunchPlan> =
        evaluateApiLaunch(task, selected, profiles, fresh)

    /**
     * Явный вызов после выбора маршрута, не автоматический запуск в tick.
     * Никакой сети: резерв, запись сессии, подготовка дерева, фиксация RUNNING.
     * Тот же замок контура удерживается на всём участке; при отказе резерв
     * возвращается. Адаптер API-хода будет подключён отдельно.
     */
    fun prepareApiLaunch(expected: ApiTaskLaunchPlan, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>,
        fresh: com.dpsmpx.dpai.tasks.TaskFacts): Outcome<PreparedApiTask> =
        reserveApiLaunch(expected, profiles, fresh)

    /** Сверка живого API-хода под замком контура. Не выполняет сеть и не даёт прав записи. */
    fun checkPreparedApiTask(prepared: PreparedApiTask, profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>): Outcome<Unit> =
        validateApiTask(prepared, profiles)

    /** Проверка непосредственно перед первым сетевым запросом; изменение HEAD или грязное дерево — отказ. */
    fun checkPreparedApiBaseline(prepared: PreparedApiTask): Outcome<Unit> =
        validateApiBaseline(prepared)

    /**
     * Сверка нормального ответа, только чтение. Не освобождает дерево,
     * не запускает проверочные команды и не меняет RUNNING.
     * expectedBindingHash собирает доверенный адаптер из свежей привязки места.
     */
    fun inspectReportedApiTask(session: SessionId, expectedBindingHash: String, requireStaged: Boolean = false): Outcome<ApiTaskResultEvidence> =
        readApiEvidence(session, expectedBindingHash, requireStaged)

    /**
     * Отдельный этап подготовки индекса перед принятием результата.
     * Не делает commit, не снимает маркер и не меняет lifecycle. Старое
     * свидетельство отзывается до первой записи индекса; даже при сбое
     * или изменении набора файлов нужно заново сверить и проверить дерево.
     * Внешний Git/ФС не под нашим замком: это не атомарный снимок.
     */
    fun stageReportedApiTask(expected: ApiTaskResultEvidence): Outcome<ApiTaskResultEvidence> =
        stageApiEvidence(expected)

    /**
     * Явно вызванный прогон штатного профиля проверки API-результата.
     * Под замком контура, с повторной сверкой до и после. Не выдаёт
     * полномочий на коммит, не снимает маркер и не меняет состояние задачи:
     * отпечаток Git не охватывает всю ФС и игнорируемые файлы.
     */
    fun verifyReportedApiTask(expected: ApiTaskResultEvidence): Outcome<VerificationReport> =
        verifyApiEvidence(expected)

    /**
     * Повторная сверка подтверждённого отчёта, в том числе после перезапуска.
     * Не меняет lifecycle: перед commit ещё нужна отдельная граница принятия.
     */
    fun inspectVerifiedApiTask(session: SessionId, expectedBindingHash: String, requireStaged: Boolean = false): Outcome<ApiTaskVerificationReceipt> =
        readVerificationReceipt(session, expectedBindingHash, requireStaged)

    /**
     * Материализует проверенный индекс в неизменяемый объект Git.
     * Не меняет HEAD, не принимает задачу. Вызывается под замком контура.
     */
    fun materializeVerifiedApiTree(session: SessionId, expectedBindingHash: String): Outcome<String> =
        materializeApiTree(session, expectedBindingHash)

    /**
     * Создаёт объект коммита проверенного дерева без изменения ссылки.
     * Не является разрешением на принятие: ещё нужны automation gates,
     * долговечное намерение и CAS продвижения ветки. Вызов под замком.
     */
    fun prepareVerifiedApiCommit(expected: ApiTaskVerificationReceipt): Outcome<String> =
        prepareApiCommit(expected)

    /**
     * Фиксирует точный кандидат до возможного продвижения refs.
     * Не запускает automation gates и не разрешает продвижение само по себе.
     * Вызывается под замком контура; кандидат после записи не заменяется.
     */
    fun recordVerifiedApiAcceptance(expected: ApiTaskVerificationReceipt, commitHash: String): Outcome<ApiTaskAcceptanceIntent> =
        recordApiAcceptance(expected, commitHash)

    /** Проверяет результат штатным профилем и закрепляет только точный коммит ветки задачи. */
    fun acceptReportedApiTask(session: SessionId, bindingHash: String): Outcome<TaskState> =
        acceptApiResult(session, bindingHash)

    /**
     * Отмена до записи сетевого намерения. Только с исходной подготовкой,
     * после её закрытия и выхода исполнителя; не выводится из отсутствия
     * документа при восстановлении. Под замком основного контура.
     */
    fun cancelUnsentPreparedApiTask(prepared: PreparedApiTask, expectedBindingHash: String,
        reason: DiagCode = DiagCode.CANCELLED_BY_USER): Outcome<TaskState> =
        cancelBeforeSend(prepared, expectedBindingHash, reason)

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

    /** Почему задача ждёт, если известно (лист задачи). */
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

    internal fun checkQuota(task: TaskId, session: String?, account: String?,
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
    internal fun launchOrder(task: TaskId, planned: ExecutionTargetId): List<ExecutionTargetId> {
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
    internal fun apiRecoveryReason(task: TaskId): String? {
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

    internal fun apiRecoveryWaiting(task: TaskId): Boolean {
        val reason = apiRecoveryReason(task) ?: return false
        waiting(task, reason, DiagCode.OPERATION_NOT_ALLOWED)
        return true
    }

    internal fun modelAdmissionWaiting(task: TaskId): Boolean {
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

    internal fun poll(session: SessionId, reaction: (com.dpsmpx.dpai.sessions.SessionRecord) -> Unit) {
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
                TaskChat.entry(c.at, role, c.text, session).copy(work = c.work, turnStatus = c.turnStatus)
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

    internal fun react(task: TaskId, session: SessionId, state: SessionState) {
        // Сессия ревью (D-73) — свой итог: находки, а не работа задачи.
        sessions.sessions[session]?.review?.let { return reactReview(task, session, it, state) }
        // Сбой между остановкой хода и записью handoff. Очередь ждёт явного продолжения.
        if (state == SessionState.PAUSED && tasks.tasks[task]?.held == true) return finishManualPause(task, session)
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
    internal fun finish(task: TaskId, session: SessionId) {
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
    internal fun afterVerification(task: TaskId, session: SessionId, report: VerificationReport, tree: com.dpsmpx.dpai.git.Worktree?, path: String) {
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
    internal fun completeVerified(task: TaskId, tree: com.dpsmpx.dpai.git.Worktree?, why: String) {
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
    internal fun lastWork(task: TaskId): com.dpsmpx.dpai.sessions.SessionRecord? = sessions.forTask(task).asSequence().filter { it.review == null }
        .maxWithOrNull(compareBy<com.dpsmpx.dpai.sessions.SessionRecord>({ it.createdAt.epochMillis }, { it.turn }, { it.id.value }))

    internal fun verifiedHead(task: TaskId, tree: com.dpsmpx.dpai.git.Worktree): String? {
        val head = mergesState.commits[task]?.commit ?: return null
        val status = git?.status(tree.path)?.valueOrNull() ?: return null
        val clean = if (lastWork(task)?.apiModel != null) status.clean
            else status.conflicted.isEmpty() && status.changed.isEmpty() && committable(status.untracked).isEmpty()
        return head.takeIf { clean && status.head == head && status.branch == tree.branch }
    }

    /** Ревью получает только проверенный diff. Очередь и вердикты те же, что для CLI. */
    fun prepareApiReview(expected: TaskRecord, role: ReviewRole, attempt: Int,
        profiles: List<com.dpsmpx.dpai.accounts.ApiProfile>): Outcome<PreparedApiReview> =
        reserveApiReview(expected, role, attempt, profiles)

    /** Неизвестный исход ревью после перезапуска можно закрыть явно с предложением повтора. */
    fun finishApiReview(session: SessionId, reply: String?, prepared: PreparedApiReview? = null,
        reason: String? = null): Outcome<TaskState> =
        settleApiReview(session, reply, prepared, reason)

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

    private val integrating = mutableSetOf<TaskId>()
    internal fun beginIntegration(task: TaskId): Boolean = integrating.add(task)
    internal fun endIntegration(task: TaskId) { integrating.remove(task) }

    internal fun applyFacts(facts: List<AccountFact>) {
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

    internal fun notify(key: String, category: NotificationCategory, title: String, body: String) =
        notify(NotificationRequest(key, category, title, body, null, clock.now()))

    /**
     * Уведомление о задаче: её название в заголовке и ссылка на неё — по
     * нажатию открывается задача, а не просто приложение (аудит 1 ноября
     * 2026, A-11).
     */
    internal fun taskNotify(task: TaskId, what: String, category: NotificationCategory, title: String, body: String) =
        notify(NotificationRequest("task:${task.value}:$what", category, "$title: ${taskTitle(task)}", body, DeepLink.of(DeepLink.Kind.TASK, task), clock.now()))

    internal fun notify(r: NotificationRequest) {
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
        val action = intervention(command)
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
            is Command.StopSession -> record(command, provenance) { stopSession(command.session) }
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
        if (action != null && result.status != com.dpsmpx.dpai.core.operation.OperationStatus.FAILED)
            recordIntervention(action.first, action.second)
        return result
    }

    // ---- действия с задачами (D-42, п. 2) ----

    private fun record(command: Command, provenance: Provenance, body: () -> Outcome<*>): OperationResult<*> =
        OperationResult.record(command.operation, provenance.copy(taskId = (command as? TaskCommand)?.task), ids, clock, body())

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
                      afterCurrent: Boolean? = null, fileBinding: com.dpsmpx.dpai.contexts.CliFileBinding? = null): Outcome<TaskState> =
        submitSessionTurn(session, text, model, effort, fresh, echo, afterCurrent, fileBinding)

    fun openPoll(session: SessionId): OperationId? =
        activeSessionPoll(session)

    fun proposeArchitectureDecision(task: TaskId, draft: ArchitectureDecision, session: SessionId? = null): Outcome<RequestId> =
        submitArchitectureProposal(task, draft, session)

    /**
     * Проверочный запрос (экран «Проверка запросов», `docs/DEVICE_CHECK.md`):
     * любой вид с вариантами по шаблону; ответ только записывается в журнал.
     * Каждый — свой предмет: одновременные проверочные запросы не смешиваются.
     */
    fun probe(kind: RequestKind, ttl: Duration? = requestTtl): Outcome<RequestId> =
        createProbe(kind, ttl)

    /** Канал показал запрос (`notification`, `overlay`, `app`): факт в журнал; закрытый — без записи. */
    fun delivered(id: RequestId, channel: String): Outcome<Unit> =
        recordDelivery(id, channel)

    /** Ждущие запросы — для экрана и окна поверх приложений. */
    fun pendingRequests(): List<UserRequest> =
        requests.pending

    /** Кнопка уведомления `dpai://answer/…` и текст поля ввода, если он есть (D-44). */
    fun answer(uri: String, text: String?, by: String, channel: String? = null): OperationResult<RequestAnswer> =
        answerRequest(uri, text, by, channel)

    /**
     * Ответ на запрос (D-44, D-06): проверка — запрос ждёт, не истёк, хеш и
     * вариант его; затем действие по назначению запроса и запись исхода.
     * Повтор тем же вариантом — прежний ответ, без второго действия.
     */
    fun answer(id: RequestId, option: String, text: String?, hash: ContentHash, by: String, channel: String? = null): OperationResult<RequestAnswer> =
        answerRequest(id, option, text, hash, by, channel)

    /** Истёкшие до запуска запросы уже пересмотрены (первый такт). */
    private var reaskedAtStart = false

    internal fun beginRequestRecovery(): Boolean {
        if (reaskedAtStart) return false
        reaskedAtStart = true
        return true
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
        queues.visible(task)

    fun queuedFor(session: SessionId): List<QueuedMessage> =
        sessionQueue(session)

    fun queueUnavailableFor(session: SessionId): Boolean =
        isQueueUnavailable(session)

    /** Снимок для интерфейса уже прочитан потоком контура; UI не обращается к диску. */
    fun queueRecoveryFor(session: SessionId): QueueRecoveryReview? =
        sessionQueueRecovery(session)

    fun queueArchives(session: SessionId, task: TaskId): Outcome<List<String>> =
        listQueueArchives(session, task)

    fun exportQueueArchive(session: SessionId, task: TaskId, revision: String): Outcome<ByteArray> =
        readQueueArchive(session, task, revision)

    /** Фоновые команды прошлых сессий задачи (D-66). */
    fun background(task: TaskId): List<BackgroundJob> = backgroundOf[task]
        ?: documents?.read(docKey("background", task))?.valueOrNull()?.let { BackgroundJobs.fromJson(it.content).valueOrNull() }.orEmpty()

    /** Слот, выбранный человеком для следующего хода задачи (D-66); не выбран — `null`. */
    fun pinned(task: TaskId): ExecutionTargetId? = pinOf[task]
        ?: documents?.read(docKey("pin", task))?.valueOrNull()?.let { TaskPin.fromJson(it.content).valueOrNull() }?.also { pinOf[task] = it }

    internal fun setPin(task: TaskId, target: ExecutionTargetId?) {
        if (target == null) {
            pinOf.remove(task)
            documents?.delete(docKey("pin", task))
        } else {
            pinOf[task] = target
            saveTaskDocument("pin", task, TaskPin.toJson(target))
        }
    }

    /** Имя target для человека — его подпись; неизвестен — id (D-13). */
    internal fun targetName(target: ExecutionTargetId): String = targets.firstOrNull { it.id == target }?.label ?: target.value

    /** Имя слота target для ленты: подписка и каталог слота; слота нет — id target. */
    internal fun slotLabel(target: ExecutionTargetId): String =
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
    internal fun transcriptSource(task: TaskId): ContextSource? {
        val history = chat(task)
        val pending = QueuedMessages.legacyEchoes(queued(task), history).values.toSet()
        return TaskHistoryContext.transcript(config.project, if (pending.isEmpty()) history else history.filterIndexed { i, _ -> i !in pending })
    }

    /** Фоновые процессы прошлых сессий (D-66): данные, а не доверенные команды. */
    internal fun backgroundSource(task: TaskId): ContextSource? = TaskHistoryContext.background(config.project, background(task))

    /** Дописать в ленту чата задачи (D-59) и сохранить документ. */
    internal fun say(task: TaskId, entries: List<ChatEntry>) {
        if (entries.isEmpty()) return
        setChat(task, TaskChat.append(chat(task), entries))
    }

    internal fun setChat(task: TaskId, entries: List<ChatEntry>): Outcome<Unit> {
        val saved = saveTaskDocument("chat", task, TaskChat.toJson(entries))
        if (saved is Outcome.Success) chatOf[task] = entries
        return saved
    }

    internal fun say(task: TaskId, role: ChatRole, text: String, session: SessionId? = null) = say(task, listOf(TaskChat.entry(clock.now(), role, text, session)))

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

    internal fun checkFileBinding(task: TaskId, profile: ContextProfile, binding: com.dpsmpx.dpai.contexts.CliFileBinding): Outcome<Unit> {
        val tree = taskWorktree(task) ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "дерево ссылок недоступно")
        if (profile.restricted || config.chatArtifactRevision?.invoke(task, tree, profile) != binding.revision ||
            binding.paths.any { !profile.canRead(it) }) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "рабочее дерево или профиль ссылок изменились")
        }
        val verify = config.chatFileReferences ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "проверка ссылок недоступна на этом target")
        return verify(task, tree, profile, binding)
    }

    internal fun bindChatArtifacts(task: TaskId, session: SessionId, profile: ContextProfile): Boolean {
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

    internal fun recordGitStatus(success: Boolean) { gitOk = success }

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

        /** Ветка дерева задачи: по ней дерево узнаётся после перезапуска. */
        internal const val TASK_BRANCH = "task/"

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
        internal const val MAX_MAP_PATHS = 50

        /** Переписка задачи и фоновые процессы — в свежей сессии после прошлых (D-66). */
        const val TRANSCRIPT_SOURCE = "orchestrator:transcript"
        const val BACKGROUND_SOURCE = "orchestrator:background"

        /** Ключ источника с выжимкой проваленной проверки (D-40). */
        const val VERIFICATION_SOURCE = "tool:verification"

        /** Ключ источника с выжимкой блокирующего ревью (D-73, п. 3). */
        const val REVIEW_SOURCE = "tool:review"

        /** Изменённых файлов в handoff — не больше: список, а не дамп рабочего дерева. */
        internal const val MAX_HANDOFF_FILES = 200

        /** Сессии, которые не опрашиваются: ждут человека или сверки. */
        internal val WAIT_STATES = setOf(SessionState.PAUSED, SessionState.BLOCKED, SessionState.RECOVERY_PENDING)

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
        internal val CHANNEL = Regex("[a-z]{1,16}")
    }
}

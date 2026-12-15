package com.dpsmpx.dpai.android

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.content.edit
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfileBook
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.accounts.Routine
import com.dpsmpx.dpai.accounts.RoutineBook
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.ids.AccountId
import com.dpsmpx.dpai.core.ids.CorrelationId
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.TargetBook
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.providers.AIProvider
import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.providers.ApiChatFallback
import com.dpsmpx.dpai.providers.ApiChatOptions
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatPdf
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatHandoff
import com.dpsmpx.dpai.providers.ChatMessage
import com.dpsmpx.dpai.core.chat.ChatPoll
import com.dpsmpx.dpai.providers.ChatReply
import com.dpsmpx.dpai.providers.ChatRequest
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.EntryStatus
import com.dpsmpx.dpai.providers.ModelInfo
import com.dpsmpx.dpai.core.chat.PollQuestion
import com.dpsmpx.dpai.providers.Providers
import com.dpsmpx.dpai.providers.RoutineClient
import com.dpsmpx.dpai.providers.RoutineFired
import com.dpsmpx.dpai.providers.StopKind
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Состояние вкладки «Модели» (D-98) на процесс: API-профили, переписка и
 * ответы, которые идут сейчас; и маршруты Claude Code (D-116) — тоже вид
 * аккаунта с ключом в Keystore. Документы — в `app_models/` данных
 * приложения: вне диска приложения (D-96 отдаёт только `files/`) и вне
 * копий (`allowBackup="false"`). Ответ идёт в своей области корутин, а не
 * на экране: уход с экрана и поворот его не обрывают.
 */
// init сохраняет только context.applicationContext; ссылки на Activity здесь нет.
@SuppressLint("StaticFieldLeak")
object ModelsStore {
    private const val PROFILES = "api-profiles"
    private const val CHAT_FULL_ACCESS = "dpai.chat-full-access"
    private const val ROUTINES = "routines"

    /** Ответ, который идёт сейчас: текст до сих пор и отмена. */
    data class Running(val text: String, val cancel: Cancel, val model: String, val tools: ChatTools? = null, val handover: String? = null)

    internal data class Submission(
        val question: String,
        val text: String,
        val attachments: List<ChatFileAttachments.Entry>,
        val profile: ApiProfile,
        val project: ProjectId?,
        val model: String?,
        val effort: String?,
        val handoverRevision: String?,
        val image: ChatImage? = null,
        val pdf: ChatPdf? = null,
        val additionalImages: List<ChatImage> = emptyList(),
        val additionalPdfs: List<ChatPdf> = emptyList(),
    ) {
        val images: List<ChatImage> get() = listOfNotNull(image) + additionalImages
        val pdfs: List<ChatPdf> get() = listOfNotNull(pdf) + additionalPdfs

        val mediaRevisions: List<String> get() =
            images.mapNotNull(ChatImage::projectRevision) + pdfs.mapNotNull(ChatPdf::projectRevision)

        fun checkProjectAttachments(resolve: (ProjectId) -> Outcome<ChatProjectFiles>): Outcome<Unit> {
            val revisions = mediaRevisions + attachments.mapNotNull(ChatFileAttachments.Entry::projectRevision)
            if (revisions.isEmpty()) return Outcome.success(Unit)
            val id = project ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "проект вложений недоступен")
            val current = when (val result = resolve(id)) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value.revision
            }
            if (revisions.any { it != current }) return Outcome.failure(DiagCode.STATE_CONFLICT,
                "проект, дерево или профиль чтения изменились. Выберите вложения проекта заново")
            return Outcome.success(Unit)
        }
    }

    /** Только живой ход даёт право продолжить автоматически. После восстановления ждём человека. */
    internal data class Scheduled(
        val submission: Submission,
        val after: Cancel?,
        val workspace: ChatProjectFiles?,
        val policyRevision: String?,
        val access: ApiChatAccess,
        val problem: String? = null,
    ) {
        fun follows(turn: Cancel, status: EntryStatus?): Boolean =
            after === turn && !turn.cancelled && (status == EntryStatus.OK || status == EntryStatus.LENGTH)
    }

    private data class ChatAttempt(val profile: ApiProfile, val options: ApiChatOptions, val provider: AIProvider)

    private lateinit var app: Context
    private var docs: DocumentStore? = null
    private var chatRecords: ApiChatRecords? = null
    private var sealedScheduled: Map<CorrelationId, String> = emptyMap()
    private val ids = IdGenerator(Clock.SYSTEM, RandomSource.secure())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val profileFlow = MutableStateFlow<List<ApiProfile>>(emptyList())
    private val chatFlow = MutableStateFlow<List<Conversation>>(emptyList())
    private val routineFlow = MutableStateFlow<List<Routine>>(emptyList())
    private val runningFlow = MutableStateFlow<Map<CorrelationId, Running>>(emptyMap())
    private val scheduledFlow = MutableStateFlow<Map<CorrelationId, Scheduled>>(emptyMap())
    private val problemFlow = MutableStateFlow<String?>(null)
    private val readyFlow = MutableStateFlow(false)

    val profiles: StateFlow<List<ApiProfile>> = profileFlow
    val chats: StateFlow<List<Conversation>> = chatFlow
    val routines: StateFlow<List<Routine>> = routineFlow
    val running: StateFlow<Map<CorrelationId, Running>> = runningFlow
    internal val scheduled: StateFlow<Map<CorrelationId, Scheduled>> = scheduledFlow
    /** Документ не прочитан (D-87: не молча): что и почему; новая запись заменит его. */
    val problem: StateFlow<String?> = problemFlow
    val ready: StateFlow<Boolean> = readyFlow

    /** Чтение документов — с фонового потока, один раз на процесс. */
    @Synchronized
    fun init(context: Context) {
        if (docs != null) return
        app = context.applicationContext
        val d = DocumentStore(NioVfs(app.getDir("models", Context.MODE_PRIVATE).toPath()), "docs")
        docs = d
        profileFlow.value = read(d, PROFILES, "профили") { ApiProfileBook.fromJson(it) }.orEmpty()
        routineFlow.value = read(d, ROUTINES, "маршруты") { RoutineBook.fromJson(it) }.orEmpty()
        val records = ApiChatRecords(d, DraftEncryption)
        when (val saved = records.read()) {
            is Outcome.Failure -> problemFlow.value = "переписка и очередь не прочитаны: ${saved.errors.first().message}"
            is Outcome.Success -> {
                chatRecords = records
                chatFlow.value = saved.value.chats
                sealedScheduled = saved.value.queued
                scheduledFlow.value = saved.value.queued.mapNotNull { (id, encrypted) ->
                    records.open(id, encrypted).valueOrNull()?.let {
                        id to Scheduled(it, null, null, null, ApiChatAccess.TEXT, app.getString(R.string.chat_scheduled_recovered))
                    }
                }.toMap()
            }
        }
        val interrupted = chatFlow.value.map { c ->
            if (c.needsRecovery(c.id in sealedScheduled)) {
                c.plus(ChatEntry(ChatRole.ASSISTANT, app.getString(R.string.api_work_interrupted), status = EntryStatus.CANCELLED))
            } else c
        }
        if (interrupted != chatFlow.value) writeChats(interrupted)
        readyFlow.value = true
    }

    private fun <T> read(d: DocumentStore, key: String, what: String, parse: (JsonObject) -> Outcome<T>): T? {
        val stored = when (val r = d.read(key)) {
            is Outcome.Failure -> return null.also { problemFlow.value = "$what не прочитаны: ${r.errors.joinToString("; ") { it.message }}" }
            is Outcome.Success -> r.value ?: return null
        }
        return when (val p = parse(stored.content)) {
            is Outcome.Success -> p.value
            is Outcome.Failure -> null.also { problemFlow.value = "$what не прочитаны: ${p.errors.joinToString("; ") { "${it.message} (${it.subject})" }}" }
        }
    }

    fun newProfileId(): AccountId = ids.next(IdKinds.ACCOUNT)

    fun hasKey(id: AccountId): Boolean = ApiKeys.has(app, id)

    /** Admin-ключ API-профиля Anthropic (`DPmetaApp:D-44`) — только отчёты; хранится рядом с ключом API, под своим именем. */
    private fun adminName(id: AccountId) = "${id.value}:admin"

    fun hasAdminKey(id: AccountId): Boolean = ApiKeys.hasNamed(app, adminName(id))

    fun adminKey(id: AccountId): Secret? = ApiKeys.getNamed(app, adminName(id))

    /** Отчёты Admin API для экрана (F-19): расход, стоимость и лимиты скорости. */
    data class AdminView(
        val usage: List<com.dpsmpx.dpai.providers.UsageRow>,
        val cost: List<com.dpsmpx.dpai.providers.CostRow>,
        val limits: List<com.dpsmpx.dpai.providers.RateLimitRow>,
        val refreshedAt: String?,
    )

    /** F-18: Admin-ключ проверяется отчётом о расходе за последние сутки; итог — текст отказа или `null`. */
    fun checkAdminKey(key: Secret): String? = when (val r = runCatching { com.dpsmpx.dpai.providers.AdminClient().check(key, Clock.SYSTEM.now()) }.getOrElse { fail(it) }) {
        is Outcome.Success -> null
        is Outcome.Failure -> r.errors.first().let { "${Words.reason(it.code.name)}: ${it.message}" }
    }

    /**
     * Расход и стоимость за [days] полных суток по UTC (до вчера: корзины — сутки UTC,
     * сегодняшние данные ещё неполны) и лимиты скорости. Блокирующий — с фонового потока.
     */
    fun adminReport(id: AccountId, days: Int): Outcome<AdminView> {
        val key = adminKey(id)
        val end = java.time.Instant.ofEpochMilli(Clock.SYSTEM.now().epochMillis).truncatedTo(java.time.temporal.ChronoUnit.DAYS)
        val from = com.dpsmpx.dpai.core.clock.Timestamp(end.minus(days.toLong(), java.time.temporal.ChronoUnit.DAYS).toEpochMilli())
        val to = com.dpsmpx.dpai.core.clock.Timestamp(end.toEpochMilli())
        return runCatching {
            val client = com.dpsmpx.dpai.providers.AdminClient()
            val usage = when (val r = client.usage(key, from, to)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> r.value
            }
            val cost = when (val r = client.cost(key, from, to)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> r.value
            }
            when (val r = client.rateLimits(key)) {
                is Outcome.Failure -> r
                is Outcome.Success -> Outcome.success(AdminView(usage.rows, cost.rows, r.value, usage.refreshedAt ?: cost.refreshedAt))
            }
        }.getOrElse { fail(it) }
    }

    private fun fail(e: Throwable): Outcome.Failure = Outcome.failure(DiagCode.INTERNAL_ERROR, "сбой: ${e.javaClass.simpleName}", "admin")

    /** Сохранить Admin-ключ ([key] — новый) или стереть его ([remove]). Итог — текст отказа или `null`. */
    fun saveAdminKey(id: AccountId, key: Secret?, remove: Boolean): String? {
        if (remove) {
            ApiKeys.removeNamed(app, adminName(id))
            return null
        }
        if (key == null || key.isEmpty) return null
        return if (ApiKeys.putNamed(app, adminName(id), key)) null else "Admin-ключ не сохранён: Keystore отказал"
    }

    /** Сохранить профиль; [key] — новый ключ (`null` — оставить прежний). Итог — текст отказа или `null`. */
    @Synchronized
    fun saveProfile(p: ApiProfile, key: Secret?): String? {
        val d = docs ?: return "хранилище не готово"
        if (p.capabilities?.let { it.binding != com.dpsmpx.dpai.accounts.ModelCapabilities.binding(p) } == true) return "сведения о возможностях относятся к другой модели или адресу"
        if (p.customEfforts?.matches(p) == false) return "уровни усилия относятся к другой модели или адресу"
        if (p.customAttachments?.matches(p) == false) return "вложения относятся к другой модели или адресу"
        if (key != null && !key.isEmpty) {
            if (!ApiKeys.put(app, p.id, key)) return "ключ не сохранён: Keystore отказал"
            scheduledFlow.update { items -> items.mapValues { (_, item) ->
                if (item.submission.profile.id == p.id) item.copy(problem = "ключ API изменился: проверьте черновик и отправьте снова") else item
            } }
        }
        val retained = com.dpsmpx.dpai.accounts.ApiProfiles.retainCapabilities(profileFlow.value.firstOrNull { it.id == p.id }, p)
        val next = profileFlow.value.filter { it.id != p.id } + retained
        return when (val w = d.write(PROFILES, ApiProfileBook.toJson(next))) {
            is Outcome.Failure -> "профиль не сохранён: ${w.errors.first().message}"
            is Outcome.Success -> null.also { profileFlow.value = next }
        }
    }

    /** Сравнение снимка под тем же замком: не восстанавливает удалённый профиль и не затирает новую проверку. */
    @Synchronized
    fun saveModelCapabilities(expected: ApiProfile, draft: com.dpsmpx.dpai.accounts.ModelCapabilityDraft): String? {
        val current = profileFlow.value.firstOrNull { it.id == expected.id }
        if (current == null || current != expected || current.model.isBlank()) return "профиль изменился или удалён: откройте настройки снова"
        val previous = current.capabilities ?: com.dpsmpx.dpai.accounts.ModelCapabilities(
            com.dpsmpx.dpai.accounts.ModelCapabilities.binding(current))
        val next = try {
            draft.applyTo(previous)
        } catch (_: IllegalArgumentException) {
            return "неверные значения возможностей модели"
        }
        return saveProfile(current.copy(capabilities = next), null)
    }

    @Synchronized
    internal fun recordVerifiedTask(model: AiModelRef, evidence: com.dpsmpx.dpai.accounts.ModelVerification): String? {
        val profile = profileFlow.value.firstOrNull { it.id == model.profile && it.model.isNotBlank() && AiModelRef.api(it) == model }
            ?: return null
        val caps = profile.capabilities ?: return null
        if (evidence in caps.verified) return null
        return saveProfile(profile.copy(capabilities = caps.record(evidence)), null)
    }

    /** Профиль, его ключ и его чаты. */
    @Synchronized
    fun deleteProfile(id: AccountId) {
        val d = docs ?: return
        val next = profileFlow.value.filter { it.id != id }
        if (d.write(PROFILES, ApiProfileBook.toJson(next)) is Outcome.Failure) return
        profileFlow.value = next
        ApiKeys.remove(app, id)
        ApiKeys.removeNamed(app, adminName(id))
        val removed = chatFlow.value.filter { it.profile == id }.map(Conversation::id)
        removed.forEach(::revokeChatFullAccess)
        if (writeChats(chatFlow.value.filter { it.profile != id }, sealedScheduled - removed.toSet())) {
            scheduledFlow.update { it - removed.toSet() }
        }
    }

    /** Сохранить маршрут; [token] — новый токен (`null` — оставить прежний). Итог — текст отказа или `null`. */
    @Synchronized
    fun saveRoutine(r: Routine, token: Secret?): String? {
        val d = docs ?: return "хранилище не готово"
        if (token != null && !token.isEmpty && !ApiKeys.put(app, r.id, token)) return "токен не сохранён: Keystore отказал"
        val next = routineFlow.value.filter { it.id != r.id } + r
        return when (val w = d.write(ROUTINES, RoutineBook.toJson(next))) {
            is Outcome.Failure -> "маршрут не сохранён: ${w.errors.first().message}"
            is Outcome.Success -> null.also { routineFlow.value = next }
        }
    }

    /** Маршрут и его токен. */
    @Synchronized
    fun deleteRoutine(id: AccountId) {
        val d = docs ?: return
        val next = routineFlow.value.filter { it.id != id }
        if (d.write(ROUTINES, RoutineBook.toJson(next)) is Outcome.Success) routineFlow.value = next
        ApiKeys.remove(app, id)
    }

    /**
     * Запуск маршрута (D-116): блокирующий вызов — с фонового потока. Цену
     * и журнал действия держит вызывающий (пульт — `:core:actions`, D-07).
     */
    fun fireRoutine(id: AccountId, text: String): Outcome<RoutineFired> {
        val r = routineFlow.value.firstOrNull { it.id == id }
            ?: return Outcome.failure(DiagCode.VALUE_INVALID, "маршрут не найден — удалён?", RoutineClient.SUBJECT)
        return runCatching { RoutineClient().fire(r, ApiKeys.get(app, r.id), text) }
            .getOrElse { e -> Outcome.failure(DiagCode.INTERNAL_ERROR, "сбой: ${e.javaClass.simpleName}", RoutineClient.SUBJECT) }
    }

    /** Провайдер профиля с его ключом. */
    fun provider(p: ApiProfile, key: Secret? = null): AIProvider = Providers.of(p, key ?: ApiKeys.get(app, p.id))

    /** Каталог читается без генерации и без сетевого запроса под устаревшей конфигурацией. */
    fun chatModelCatalog(profile: ApiProfile, cancel: Cancel): Outcome<List<ModelInfo>> {
        val selected = synchronized(this) {
            if (profile !in profileFlow.value) return Outcome.failure(DiagCode.STATE_CONFLICT, "профиль изменился: откройте выбор моделей снова")
            if (LocalModel.isOwn(app, profile) && !LocalModel.usable(profile)) {
                return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "сначала запустите сервер llama.cpp на телефоне")
            }
            provider(profile)
        }
        return selected.models(cancel)
    }

    /** Новый разговор — в списке сразу, в файле — с первой репликой; пустой разговор профиля — переиспользуется. */
    @Synchronized
    fun newChat(profile: ApiProfile, title: String = ""): Conversation {
        if (title.isEmpty()) {
            chatFlow.value.firstOrNull { it.profile == profile.id && it.project == null && it.title.isEmpty() && it.entries.isEmpty() }?.let { return it }
        }
        val c = Conversation(ids.next(IdKinds.CORRELATION), profile.id, title, emptyList())
        chatFlow.value = chatFlow.value + c
        return c
    }

    /** Разговор выбранной пары профиль/проект; обычная переписка в него не переносится. */
    @Synchronized
    fun newProjectChat(profile: ApiProfile, project: com.dpsmpx.dpai.core.ids.ProjectId): Conversation {
        chatFlow.value.lastOrNull { it.profile == profile.id && it.project == project }?.let { return it }
        val c = Conversation(ids.next(IdKinds.CORRELATION), profile.id, "", emptyList(), project)
        chatFlow.value = chatFlow.value + c
        return c
    }

    /** Чат можно подключить к любому уже созданному проекту его target; выбора модели недостаточно для смены прав. */
    @Synchronized
    fun connectProject(chat: CorrelationId, project: com.dpsmpx.dpai.core.ids.ProjectId): String? {
        val previous = chatFlow.value.firstOrNull { it.id == chat } ?: return "разговор не найден"
        if (chat in runningFlow.value) return "дождитесь ответа или остановите ход"
        val controller = Controller.get(app.filesDir)
        val linked = controller.projects().projects.firstOrNull { it.project == project } ?: return "проект удалён"
        if (controller.targets().none { it.id == linked.target }) return "target проекта удалён"
        if (previous.project == project) return null
        revokeChatFullAccess(chat)
        if (chatFullAccess(chat)) return "сначала отключите полный доступ"
        fullAccessPreferences().edit { remove("${chat.value}:mode") }
        return if (writeChats(chatFlow.value.filter { it.id != chat } + previous.copy(project = project))) null else "привязка проекта не сохранена"
    }

    /** Смена API-профиля продолжает тот же разговор и его контекст; пользовательский грант не переносится. */
    @Synchronized
    fun switchProfile(chat: CorrelationId, profile: AccountId): String? {
        val previous = chatFlow.value.firstOrNull { it.id == chat } ?: return "разговор не найден"
        if (chat in runningFlow.value) return "ответ ещё идёт"
        if (profileFlow.value.none { it.id == profile }) return "профиль удалён"
        if (previous.profile == profile) return null
        if (chat in sealedScheduled || chat in scheduledFlow.value) return "сначала верните сообщение из очереди в черновик"
        if (previous.project != null && !setChatAccess(chat, ApiChatAccess.TEXT, chatFullAccessScope(chat)))
            return "не удалось сбросить доступ к проекту"
        val required = chat.takeIf { previous.project != null || previous.entries.isNotEmpty() }
        return if (writeChats(chatFlow.value.filter { it.id != chat } + previous.copy(profile = profile), required = required))
            null else "смена исполнителя не сохранена"
    }

    /** Человек переносит только видимую переписку CLI в новый API-чат, без полномочий старой задачи. */
    @Synchronized
    fun importCliChat(profile: AccountId, project: com.dpsmpx.dpai.core.ids.ProjectId?, title: String,
                      messages: List<ChatMessage>, source: String, tokens: ChatTokens): Conversation? {
        if (profileFlow.value.none { it.id == profile }) return null
        if (project != null && Controller.get(app.filesDir).projects().projects.none { it.project == project }) return null
        val imported = ChatHandoff.importMessages(messages).map { if (it.role == ChatRole.ASSISTANT) it.copy(model = source) else it }
        val c = Conversation(ids.next(IdKinds.CORRELATION), profile, title.take(60), imported, project, tokens)
        return c.takeIf { saveTransfer(it) }
    }

    @Synchronized
    internal fun receiveStep(profile: ApiProfile, source: ChatProjectFiles, step: com.dpsmpx.dpai.ui.AgentHandoff): Boolean {
        if (profile !in profileFlow.value || step.text.length > com.dpsmpx.dpai.providers.ChatBook.MAX_TEXT) return false
        val place = ChatProjectFiles.api(app, source.project.project).valueOrNull() ?: return false
        if (place.project != source.project || place.target != source.target) return false
        val entry = ChatEntry(ChatRole.USER, step.text, imported = true)
        return saveTransfer(Conversation(ids.next(IdKinds.CORRELATION), profile.id, step.title, listOf(entry), place.project.project))
    }

    private fun saveTransfer(chat: Conversation): Boolean {
        val project = chat.project ?: return writeChats(chatFlow.value + chat, required = chat.id)
        val place = ChatProjectFiles.api(app, project).valueOrNull() ?: return false
        if (!saveMode(chat.id, ApiChatAccess.TEXT, accessScope(place.project, place.target))) return false
        return writeChats(chatFlow.value + chat.textTransfer(), required = chat.id)
    }

    /**
     * Подтверждение делегирования не содержится в запросе модели и не берётся из её текста.
     * В приватных preferences хранится только отпечаток связки проект/target (D-218).
     */
    private fun fullAccessPreferences() = app.getSharedPreferences(CHAT_FULL_ACCESS, Context.MODE_PRIVATE)

    private fun accessScope(project: ProjectEntry, target: TargetEntry): String =
        "v1:sha256:" + Hashing.sha256(listOf(project.project.value, project.root, project.worktreeRoot, project.integrationBranch,
            CanonicalJson.write(TargetBook.toJson(listOf(target)))).joinToString("\u0000")).hex

    private fun accessContext(chat: CorrelationId): Pair<ProjectEntry, TargetEntry>? {
        val linked = chatFlow.value.firstOrNull { it.id == chat }?.project ?: return null
        val controller = Controller.get(app.filesDir)
        val project = controller.projects().projects.firstOrNull { it.project == linked } ?: return null
        val target = controller.targets().firstOrNull { it.id == project.target } ?: return null
        return project to target
    }

    internal fun chatAccess(chat: CorrelationId): ApiChatAccess {
        if (chatFlow.value.firstOrNull { it.id == chat }?.project == null) return ApiChatAccess.TEXT
        val (project, target) = accessContext(chat) ?: return ApiChatAccess.CONFIRM
        return accessAt(chat, accessScope(project, target))
    }

    private fun accessAt(chat: CorrelationId, scope: String): ApiChatAccess {
        val preferences = fullAccessPreferences()
        return if (preferences.getString(chat.value, null) == scope) ApiChatAccess.FULL
        else ApiChatAccess.stored(preferences.getString("${chat.value}:mode", null), scope)
    }

    internal fun accessFor(owner: String, project: ProjectEntry, target: TargetEntry): ApiChatAccess? {
        if (!owner.startsWith("chat:")) return null
        val chat = IdKinds.CORRELATION.parse(owner.removePrefix("chat:")).valueOrNull() ?: return null
        val (currentProject, currentTarget) = accessContext(chat) ?: return null
        if (currentProject != project || currentTarget != target) return null
        return accessAt(chat, accessScope(currentProject, currentTarget))
    }

    /** Запись нового режима и отзыв полного доступа происходят одной заменой настроек. */
    @Synchronized
    internal fun setChatAccess(chat: CorrelationId, mode: ApiChatAccess, expectedScope: String?, stop: Cancel? = null): Boolean {
        if (!mode.canApply(runningFlow.value[chat]?.cancel, stop)) return false
        val (project, target) = accessContext(chat) ?: return false
        val scope = accessScope(project, target)
        if (scope != expectedScope) return false
        stop?.cancel()
        return saveMode(chat, mode, scope)
    }

    @SuppressLint("ApplySharedPref", "UseKtx")
    private fun saveMode(chat: CorrelationId, mode: ApiChatAccess, scope: String): Boolean {
        val saved = fullAccessPreferences().edit().remove(chat.value)
            .putString("${chat.value}:mode", "${mode.key}:$scope").commit()
        if (saved) scheduledFlow.update { items -> items.mapValues { (id, item) ->
            if (id == chat && item.access != mode) item.copy(problem = "полномочия чата изменились") else item
        } }
        return saved
    }

    fun chatFullAccessScope(chat: CorrelationId): String? =
        accessContext(chat)?.let { (project, target) -> accessScope(project, target) }

    fun chatFullAccess(chat: CorrelationId): Boolean = chatAccess(chat) == ApiChatAccess.FULL

    /** Только оболочка UI вызывает после PIN/биометрии и точного имени; API-инструмента нет. */
    // В отличие от KTX edit здесь нужен результат commit(): отказ записи запрещает выдавать грант.
    @SuppressLint("ApplySharedPref", "UseKtx")
    @Synchronized
    fun enableChatFullAccess(chat: CorrelationId, typedName: String, expectedScope: String): Boolean {
        if (chat in runningFlow.value) return false
        val (project, target) = accessContext(chat) ?: return false
        if (typedName != project.root.trimEnd('/').substringAfterLast('/') || expectedScope != accessScope(project, target)) return false
        val stored = fullAccessPreferences().edit().putString(chat.value, expectedScope).commit()
        if (!stored) return false
        if (!writeChats(chatFlow.value)) {
            fullAccessPreferences().edit().remove(chat.value).commit()
            return false
        }
        AppLogs.get(app).info("ai", "Полный доступ к проектному API-чату включён человеком")
        return true
    }

    /** Проверяется брокером и повторно при consume; сам агент изменить грант не может. */
    fun fullAccessFor(owner: String, project: ProjectEntry, target: TargetEntry): Boolean =
        accessFor(owner, project, target) == ApiChatAccess.FULL

    // Результат commit() нужен для запрета повторной выдачи гранта после отказа сохранения.
    @SuppressLint("ApplySharedPref", "UseKtx")
    @Synchronized
    fun revokeChatFullAccess(chat: CorrelationId) {
        if (!fullAccessPreferences().edit().remove(chat.value).commit()) {
            problemFlow.value = "не удалось отозвать полный доступ: запись настроек отказала"
            return
        }
        runningFlow.value[chat]?.cancel?.cancel()
        writeChats(chatFlow.value)
        AppLogs.get(app).info("ai", "Полный доступ к проектному API-чату отозван человеком")
    }

    @Synchronized
    fun deleteChat(id: CorrelationId) {
        revokeChatFullAccess(id)
        fullAccessPreferences().edit { remove("${id.value}:mode") }
        val images = chatFlow.value.firstOrNull { it.id == id }?.entries.orEmpty().flatMap(ChatEntry::images)
        if (writeChats(chatFlow.value.filter { it.id != id }, sealedScheduled - id)) {
            scheduledFlow.update { it - id }
            images.forEach { ChatImageCopies.discard(app, it) }
        }
    }

    @Synchronized
    private fun upsert(c: Conversation, queued: Map<CorrelationId, String> = sealedScheduled): Boolean =
        writeChats(chatFlow.value.filter { it.id != c.id } + c.copy(updatedAt = Clock.SYSTEM.now().epochMillis), queued, c.id)

    @Synchronized
    private fun writeChats(next: List<Conversation>, queued: Map<CorrelationId, String> = sealedScheduled, required: CorrelationId? = null): Boolean {
        val written = chatRecords?.write(next, queued, required) ?: return false
        if (written is Outcome.Failure) {
            problemFlow.value = "переписка не сохранена: ${written.errors.first().message}"
            return false
        }
        sealedScheduled = queued
        chatFlow.value = next
        return true
    }

    @Synchronized
    private fun nextChatAttempt(conv: Conversation, from: AiModelRef, revision: String, cancel: Cancel, message: Submission): ChatAttempt? {
        val gate = AiAdmission.global
        val policy = gate.snapshot().policy ?: return null
        if (policy.revision != revision || cancel.cancelled || chatFullAccess(conv.id)) return null
        val current = chatFlow.value.firstOrNull { it.id == conv.id } ?: return null
        if (current.project != conv.project || current.profile != conv.profile) return null
        for (candidate in policy.apiHandoverCandidates(from)) {
            val profile = profileFlow.value.firstOrNull { it.id == candidate.profile } ?: continue
            val model = candidate.model ?: continue
            if (AiModelRef.api(profile, model) != candidate) continue
            if (ApiChatOptions.attachmentFailure(profile, model, message.images, message.pdfs) != null) continue
            if (Providers.keyRequired(profile.kind) && !hasKey(profile.id)) continue
            if (LocalModel.isOwn(app, profile) && !LocalModel.usable(profile)) continue
            val options = ApiChatOptions.select(profile, model, null).valueOrNull() ?: continue
            if (gate.check(candidate) is Outcome.Failure) return null
            return ChatAttempt(profile, options, provider(profile))
        }
        return null
    }

    /**
     * Реплика человека и ответ модели потоком. Ответ, прерванный или
     * неудачный, остаётся в переписке с пометкой, но в следующий запрос не
     * уходит (`Conversation.context`). Итог — текст отказа до отправки или `null`.
     */
    @Synchronized
    internal fun send(conversationId: CorrelationId, message: Submission, after: Cancel? = null, workspace: ChatProjectFiles? = null,
                      expectedAccess: ApiChatAccess? = null): String? {
        if (conversationId in sealedScheduled) return "в разговоре уже есть отложенное сообщение"
        val conv = chatFlow.value.firstOrNull { it.id == conversationId } ?: return "разговор не найден"
        if (conv.project != message.project) return "проект изменился: проверьте вложения и отправьте снова"
        val access = chatAccess(conversationId)
        if (expectedAccess != null && access != expectedAccess) return "режим доступа изменился: отправьте сообщение снова"
        val profile = profileFlow.value.firstOrNull { it.id == conv.profile } ?: return "профиль разговора удалён"
        if (profile != message.profile) return "профиль изменился: проверьте модель и отправьте снова"
        val options = when (val result = ApiChatOptions.select(profile, message.model, message.effort)) {
            is Outcome.Failure -> return result.errors.first().message
            is Outcome.Success -> result.value
        }
        val active = runningFlow.value[conversationId]
        if (after == null) {
            if (active != null) return "ответ ещё идёт"
            return start(conv, message, options)
        }
        ApiChatOptions.attachmentFailure(profile, options.model, message.images, message.pdfs)?.let { return it.errors.first().message }
        val checked = message.checkProjectAttachments { ChatProjectFiles.api(app, it) }
        if (checked is Outcome.Failure) return checked.errors.first().message
        if (active?.cancel !== after || after.cancelled) return "текущий ход завершился или остановлен: отправьте сообщение снова"
        val project = conv.project.takeIf { access.files }
        if (workspace?.project?.project != project) return "рабочее дерево проекта недоступно"
        val gate = AiAdmission.global
        gate.failure()?.let { return "режим ИИ недоступен: $it" }
        val policy = gate.snapshot()
        if (policy.policy?.allowed?.contains(AiModelRef.api(profile, options.model)) == false) return "выбранная модель не разрешена текущим режимом ИИ"
        selectChatProject(project)?.let { return it }
        val pending = Scheduled(message, after, workspace, policy.revision, access)
        val records = chatRecords ?: return "хранилище переписки и очереди недоступно"
        val encrypted = when (val saved = records.seal(conversationId, message)) {
            is Outcome.Failure -> return saved.errors.first().message
            is Outcome.Success -> saved.value
        }
        if (!writeChats(chatFlow.value, sealedScheduled + (conversationId to encrypted))) return "очередь не сохранена"
        scheduledFlow.update { it + (conversationId to pending) }
        return null
    }

    @Synchronized
    internal fun sendSyncRepair(conv: Conversation, text: String): Outcome<Unit> {
        val project = conv.project ?: return Outcome.failure(DiagCode.VALUE_INVALID, "чат не привязан к проекту")
        if (!chatAccess(conv.id).commands)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "для исправления синхронизации выберите режим чата с запуском команд")
        val profile = profileFlow.value.firstOrNull { it.id == conv.profile }
            ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "профиль последнего чата удалён")
        val after = runningFlow.value[conv.id]?.cancel
        val workspace = if (after == null || !chatAccess(conv.id).files) null else when (val found = ChatProjectFiles.api(app, project)) {
            is Outcome.Failure -> return found
            is Outcome.Success -> found.value
        }
        val error = send(conv.id, Submission(text, text, emptyList(), profile, project, null, null, null), after, workspace)
        return if (error == null) Outcome.success(Unit) else Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, error)
    }

    private fun pollBinding(conv: Conversation, profile: ApiProfile): String = Hashing.sha256(buildList {
        addAll(listOf(conv.id.value, conv.profile.value, conv.project?.value.orEmpty(),
            CanonicalJson.write(ApiProfileBook.toJson(listOf(profile)))))
        if (conv.project != null) addAll(listOf(chatAccess(conv.id).key, chatFullAccessScope(conv.id).orEmpty()))
    }.joinToString("\u0000")).hex

    internal fun matchesPoll(conv: Conversation, poll: ChatPoll, profile: ApiProfile): Boolean =
        poll.profile == profile.id && poll.binding == pollBinding(conv, profile)

    @Synchronized
    internal fun answerPoll(conversationId: CorrelationId, id: OperationId, option: Int?, freeText: String): String? {
        if (conversationId in runningFlow.value) return "ответ ещё идёт"
        val conv = chatFlow.value.firstOrNull { it.id == conversationId } ?: return "разговор не найден"
        val entry = conv.entries.lastOrNull()
        val poll = entry?.poll?.takeIf { it.id == id && it.answer == null } ?: return "вопрос уже закрыт"
        val profile = profileFlow.value.firstOrNull { it.id == poll.profile } ?: return "профиль, задавший вопрос, удалён"
        if (!matchesPoll(conv, poll, profile)) return "исполнитель или проект изменился"
        val (answered, text) = conv.answerPoll(id, option, freeText) ?: return "выберите допустимый ответ"
        val options = when (val selected = ApiChatOptions.select(profile, entry.model, poll.effort)) {
            is Outcome.Failure -> return selected.errors.first().message
            is Outcome.Success -> selected.value
        }
        return start(answered, Submission(text, text, emptyList(), profile, conv.project, options.model, options.effort, null), options, pollReply = true)
    }

    @Synchronized
    internal fun queueUnreadable(conversationId: CorrelationId): Boolean =
        conversationId in sealedScheduled && conversationId !in scheduledFlow.value

    @Synchronized
    internal fun returnToDraft(conversationId: CorrelationId, expected: Scheduled): Outcome<Submission> {
        val pending = scheduledFlow.value[conversationId]?.takeIf { it.submission === expected.submission }
            ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "отложенное сообщение изменилось")
        if (!writeChats(chatFlow.value, sealedScheduled - conversationId)) {
            return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "очередь не обновлена. Сообщение осталось на месте")
        }
        scheduledFlow.update { it - conversationId }
        return Outcome.success(pending.submission)
    }

    private fun advanceScheduled(conversationId: CorrelationId, turn: Cancel, status: EntryStatus?, waitingForPoll: Boolean) {
        val pending = scheduledFlow.value[conversationId] ?: return
        if (pending.after !== turn || pending.problem != null) return
        val message = pending.submission
        val conv = chatFlow.value.firstOrNull { it.id == conversationId } ?: return
        val problem = when {
            !pending.follows(turn, status) -> "предыдущий ответ прерван, отклонён или не сохранён"
            waitingForPoll -> "модель задала вопрос. Отложенное сообщение сохранено"
            AiAdmission.global.snapshot().revision != pending.policyRevision -> "режим ИИ изменился"
            conv.project != message.project -> "привязка проекта изменилась"
            pending.access.files && Controller.get(app.filesDir).project()?.project != conv.project -> "откройте проект этого разговора"
            message.profile.id != conv.profile || message.profile !in profileFlow.value -> "API-профиль изменился"
            chatAccess(conversationId) != pending.access -> "полномочия чата изменились"
            else -> {
                val current = conv.project?.takeIf { pending.access.files }?.let { ChatProjectFiles.api(app, it) }
                when {
                    current is Outcome.Failure -> current.errors.first().message
                    current?.valueOrNull() != pending.workspace -> "рабочее дерево или профиль контекста изменились"
                    else -> when (val options = ApiChatOptions.select(message.profile, message.model, message.effort)) {
                        is Outcome.Failure -> options.errors.first().message
                        is Outcome.Success -> start(conv, message, options.value, pending)
                    }
                }
            }
        }
        if (problem != null) scheduledFlow.update { it + (conversationId to pending.copy(problem = problem)) }
    }

    /** Выбор при явной отправке. Запрос из живой очереди сначала сверяет прежнюю привязку. */
    private fun selectChatProject(project: ProjectId?): String? {
        if (project == null) return null
        val controller = Controller.get(app.filesDir)
        if (controller.project()?.project == project) return null
        if (chatFlow.value.any { it.id in runningFlow.value && it.project != null && it.project != project }) {
            return "в другом проекте идёт ответ. Дождитесь его или остановите перед переключением"
        }
        return when (val selected = controller.selectProject(project)) {
            is Outcome.Failure -> "не удалось открыть проект разговора: ${selected.errors.first().message}"
            is Outcome.Success -> null
        }
    }

    private fun start(conv: Conversation, message: Submission, options: ApiChatOptions, pending: Scheduled? = null,
                      pollReply: Boolean = false): String? {
        val conversationId = conv.id
        val profile = message.profile
        val text = message.text
        val image = message.image
        val pdf = message.pdf
        ApiChatOptions.attachmentFailure(profile, options.model, message.images, message.pdfs)?.let { return it.errors.first().message }
        val checked = message.checkProjectAttachments { ChatProjectFiles.api(app, it) }
        if (checked is Outcome.Failure) return checked.errors.first().message
        val handoverRevision = message.handoverRevision
        val modelRef = AiModelRef.api(profile, options.model)
        val admission = AiAdmission.global.check(modelRef)
        if (admission is Outcome.Failure) return admission.errors.first().message
        // Сервер телефона не запущен — на его порту может слушать кто угодно (T18): не спрашивать.
        if (LocalModel.isOwn(app, profile) && !LocalModel.usable(profile)) return "сервер llama.cpp на телефоне не запущен: вкладка Linux → «Запустить»"
        selectChatProject(conv.project.takeIf { chatAccess(conversationId).files })?.let { return it }
        // Временная модель не получает грант, выданный для прежнего исполнителя.
        if ((profile.id != conv.profile || options.model != profile.model) && chatFullAccess(conversationId)) {
            revokeChatFullAccess(conversationId)
            if (chatFullAccess(conversationId)) return "сначала отключите полный доступ"
        }
        val access = chatAccess(conversationId)
        val textScope = if (!access.files) conv.project?.let { access.scope(it.value) } else null
        val initial = ChatAttempt(profile, options, provider(profile))
        val attachmentNote = (message.images.map { app.getString(R.string.chat_image_sent, it.name) } +
            message.pdfs.map { app.getString(R.string.chat_pdf_sent, it.name) }).joinToString("\n").ifEmpty { null }
        val receipts = mutableListOf<com.dpsmpx.dpai.providers.ChatImageReceipt>()
        for (picture in message.images) {
            val ref = com.dpsmpx.dpai.providers.ChatImageReceipt(ids.next(IdKinds.OPERATION), picture.name)
            when (val kept = ChatImageCopies.keep(app, ref, picture)) {
                is Outcome.Failure -> {
                    receipts.forEach { ChatImageCopies.discard(app, it) }
                    return kept.errors.first().message
                }
                is Outcome.Success -> receipts += ref
            }
        }
        val withUser = conv.plus(ChatEntry(ChatRole.USER, text, note = attachmentNote,
            image = receipts.firstOrNull(), additionalImages = receipts.drop(1), contextScope = textScope))
            .let { if (it.title.isBlank()) it.copy(title = Conversation.title(text)) else it }
        val queued = if (pending == null) sealedScheduled else sealedScheduled - conversationId
        if (!upsert(withUser, queued)) {
            receipts.forEach { ChatImageCopies.discard(app, it) }
            return "сообщение не сохранено"
        }
        if (receipts.isNotEmpty()) ChatImageCopies.prune(app)
        if (pending != null) scheduledFlow.update { it - conversationId }
        val cancel = Cancel()
        runningFlow.update { it + (conversationId to Running("", cancel, model = options.model)) }
        scope.launch {
            val started = Clock.SYSTEM.monotonicNanos()
            var measured = ChatTokens()
            val activity = ChatTools.Recorder(Clock.SYSTEM)
            val decisions = EnvironmentApprovalBroker.Turn()
            val owner = EnvironmentApprovalBroker.chat(conversationId.value)
            val recordUsage: (Long?, Long?) -> Unit = { input, output -> measured += ChatTokens.of(input, output) }
            val sb = StringBuilder()
            val onText: (String) -> Unit = { piece ->
                sb.append(piece)
                runningFlow.update { m -> m[conversationId]?.let { m + (conversationId to it.copy(text = sb.toString())) } ?: m }
            }
            var contextScope: String? = textScope
            var contextSources = emptyMap<String, String?>()
            var contextCommit: String? = null
            var toolsStarted = false
            fun runAttempt(attempt: ChatAttempt, expectedRevision: String? = null): Outcome<ChatReply> = runCatching {
                val selectedProvider = attempt.provider
                val choice = attempt.options
                fun authorize(): Outcome<Unit> = when {
                    cancel.cancelled -> Outcome.failure(DiagCode.CANCELLED_BY_USER, "ответ прерван")
                    expectedRevision != null && AiAdmission.global.snapshot().revision != expectedRevision ->
                        Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "список разрешённых моделей изменён")
                    (expectedRevision != null || pollReply) && attempt.profile !in profileFlow.value ->
                        Outcome.failure(DiagCode.STATE_CONFLICT, "профиль запроса изменился")
                    pollReply -> AiAdmission.global.check(modelRef)
                    else -> message.checkProjectAttachments { ChatProjectFiles.api(app, it) }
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
                } else when (val opened = ApiProjectRuntime.open(app, project, owner)) {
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
                            synchronized<Unit>(this@ModelsStore) {
                                val latest = chatFlow.value.firstOrNull { it.id == conversationId }
                                if (latest?.entries?.lastOrNull()?.role == ChatRole.USER) upsert(latest.copy(entries = latest.entries.dropLast(1) + latest.entries.last().copy(contextScope = session.contextScope, contextCommit = session.evidenceCommit)))
                            }
                            val answer = tools.chatWithTools(ChatRequest(choice.model, prepared.first, prepared.second, attempt.profile.maxOutputTokens,
                                effort = choice.effort,
                                inputBudget = com.dpsmpx.dpai.providers.ContextInputBudget(session.contextProfile.maxChars, session.contextProfile.maxTokens),
                                onToolRoundUsage = recordUsage,
                                failedToolRoundLimit = 3,
                                image = image,
                                pdf = pdf,
                                additionalImages = message.additionalImages,
                                additionalPdfs = message.additionalPdfs,
                                continuationScope = "${conversationId.value}:${session.contextScope}",
                                beforeSend = { when (val allowed = authorize()) { is Outcome.Failure -> allowed; is Outcome.Success -> session.authorizeContext() } }),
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
                                runningFlow.update { m -> m[conversationId]?.let { m + (conversationId to it.copy(tools = summary)) } ?: m }
                                result
                            }
                            contextScope = session.evidenceScope
                            contextSources = session.evidenceSources
                            contextCommit = session.evidenceCommit
                            when (val valid = session.validateEvidence()) {
                                is Outcome.Failure -> valid
                                is Outcome.Success -> answer.map { reply ->
                                    if (session.evidenceScope == session.contextScope && !cancel.cancelled) reply else reply.copy(deepSeekTurn = null)
                                }
                            }
                        }
                    }
                }
            }.getOrElse { e -> Outcome.failure(DiagCode.INTERNAL_ERROR, "сбой: ${e.javaClass.simpleName}", attempt.profile.kind.key) }
            val first = runAttempt(initial, pending?.policyRevision)
            val next = if (handoverRevision != null && first is Outcome.Failure &&
                ApiChatFallback.canRetry(first, sb.isNotEmpty(), toolsStarted)) {
                nextChatAttempt(withUser, modelRef, handoverRevision, cancel, message)
            } else null
            var handover: String? = null
            val r = if (next == null) first else {
                handover = app.getString(R.string.chat_handover_used, options.model, next.profile.name, next.options.model)
                runningFlow.update { m -> m[conversationId]?.let { m + (conversationId to it.copy(model = next.options.model, handover = handover)) } ?: m }
                runAttempt(next, handoverRevision)
            }
            val origin = next ?: initial
            val answerModel = origin.options.model
            val elapsed = ((Clock.SYSTEM.monotonicNanos() - started) / 1_000_000).coerceAtLeast(0)
            val entry = when (r) {
                is Outcome.Success -> {
                    val response = reply(answerModel, r.value).copy(contextScope = contextScope, contextSources = contextSources,
                        contextCommit = contextCommit, deepSeekTurn = r.value.deepSeekTurn)
                    val poll = if (!cancel.cancelled && r.value.stop == StopKind.END) PollQuestion.extract(response.text) else null
                    if (poll == null) response else response.copy(text = poll.first,
                        poll = ChatPoll(ids.next(IdKinds.OPERATION), poll.second, origin.profile.id, pollBinding(withUser, origin.profile), origin.options.effort))
                }
                is Outcome.Failure -> {
                    val e = r.errors.firstOrNull() ?: r.diagnostics.first()
                    if (cancel.cancelled || e.code == DiagCode.CANCELLED_BY_USER) {
                        ChatEntry(ChatRole.ASSISTANT, sb.toString(), answerModel, EntryStatus.CANCELLED, "прервано")
                    } else {
                        ChatEntry(ChatRole.ASSISTANT, sb.toString(), answerModel, EntryStatus.FAILED, "${Words.reason(e.code.name)}: ${e.message}")
                    }
                }
            }.let { e ->
                val tokens = when {
                    measured.empty -> ChatTokens.of(e.inputTokens, e.outputTokens)
                    r is Outcome.Failure -> measured.copy(incomplete = true)
                    else -> measured
                }
                val tools = if (withUser.project != null) activity.projectSummary() else activity.snapshot()
                e.copy(work = ChatWork(tokens, elapsed, tools), decisions = decisions.snapshot())
            }
            synchronized(this@ModelsStore) {
                val latest = chatFlow.value.firstOrNull { it.id == conversationId }
                val noted = if (handover == null) entry else entry.copy(note = listOfNotNull(handover, entry.note).joinToString(" · "))
                val saved = latest != null && upsert(latest.plus(noted))
                runningFlow.update { it - conversationId }
                advanceScheduled(conversationId, cancel, entry.status.takeIf { saved }, waitingForPoll = saved && entry.poll != null)
            }
        }
        return null
    }

    @Synchronized
    fun stop(conversationId: CorrelationId, expected: Cancel) {
        if (runningFlow.value[conversationId]?.cancel === expected) expected.cancel()
    }

    private fun reply(model: String, r: ChatReply): ChatEntry {
        val (status, note) = when (r.stop) {
            StopKind.END -> EntryStatus.OK to null
            StopKind.LENGTH -> EntryStatus.LENGTH to "оборван по пределу длины ответа"
            StopKind.REFUSAL -> EntryStatus.REFUSED to "модель отказалась отвечать (${r.stopReason})"
            StopKind.OTHER -> EntryStatus.OK to "остановка: ${r.stopReason}"
        }
        return ChatEntry(
            ChatRole.ASSISTANT, r.text, model, status, note,
            (r.usage.input as? Measure.Known)?.value, (r.usage.output as? Measure.Known)?.value,
        )
    }

    /** Модель по умолчанию из списка: у Anthropic — нынешняя Opus, иначе — первая. */
    fun suggest(models: List<ModelInfo>): String? = models.firstOrNull { it.id == "claude-opus-5-5" }?.id ?: models.firstOrNull()?.id
}

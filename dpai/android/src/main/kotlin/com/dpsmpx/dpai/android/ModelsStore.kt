package com.dpsmpx.dpai.android

import android.annotation.SuppressLint
import android.content.Context
import androidx.core.content.edit
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfileBook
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
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.providers.AIProvider
import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.providers.ApiChatOptions
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatHandoff
import com.dpsmpx.dpai.providers.ChatMessage
import com.dpsmpx.dpai.core.chat.ChatPoll
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.EntryStatus
import com.dpsmpx.dpai.providers.ModelInfo
import com.dpsmpx.dpai.providers.Providers
import com.dpsmpx.dpai.providers.RoutineClient
import com.dpsmpx.dpai.providers.RoutineFired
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
    private val scheduledFlow = MutableStateFlow<Map<CorrelationId, ScheduledApiMessage>>(emptyMap())
    private val problemFlow = MutableStateFlow<String?>(null)
    private val readyFlow = MutableStateFlow(false)

    val profiles: StateFlow<List<ApiProfile>> = profileFlow
    val chats: StateFlow<List<Conversation>> = chatFlow
    val routines: StateFlow<List<Routine>> = routineFlow
    val running: StateFlow<Map<CorrelationId, Running>> = runningFlow
    internal val scheduled: StateFlow<Map<CorrelationId, ScheduledApiMessage>> = scheduledFlow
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
                        id to ScheduledApiMessage(it, null, null, null, ApiChatAccess.TEXT, app.getString(R.string.chat_scheduled_recovered))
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
    fun newProjectChat(profile: ApiProfile, project: ProjectId): Outcome<Conversation> {
        chatFlow.value.lastOrNull { it.profile == profile.id && it.project == project }?.let { return Outcome.success(it) }
        val c = Conversation(ids.next(IdKinds.CORRELATION), profile.id, "", emptyList(), project)
        return if (writeChats(chatFlow.value + c, required = c.id)) Outcome.success(c)
        else Outcome.failure(DiagCode.STORAGE_IO_FAILED, problemFlow.value ?: "не удалось сохранить чат проекта")
    }

    /** Чат можно подключить к любому уже созданному проекту его target; выбора модели недостаточно для смены прав. */
    @Synchronized
    fun connectProject(chat: CorrelationId, linked: ProjectEntry): String? {
        val previous = chatFlow.value.firstOrNull { it.id == chat } ?: return "разговор не найден"
        if (chat in runningFlow.value) return "дождитесь ответа или остановите ход"
        val controller = Controller.get(app.filesDir)
        if (linked !in controller.projects().projects) return "проект изменён или удалён, выберите заново"
        val target = controller.targets().firstOrNull { it.id == linked.target } ?: return "target проекта удалён"
        if (previous.project == linked.project) return null
        if (chat in sealedScheduled || chat in scheduledFlow.value) return "сначала верните сообщение из очереди в черновик"
        // Сначала отзываем грант. При сбое записи истории другой scope оставит старый проект в режиме текста.
        val next = if (previous.project == null) ApiChatAccess.CONFIRM else chatAccess(chat).afterProjectChange()
        if (!saveMode(chat, next, accessScope(linked, target))) return "не удалось сохранить режим доступа"
        val updated = previous.copy(project = linked.project)
        return if (writeChats(chatFlow.value.filter { it.id != chat } + updated, required = chat)) null else "привязка проекта не сохранена"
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
    private fun nextChatAttempt(conv: Conversation, from: AiModelRef, revision: String, cancel: Cancel, message: ApiChatSubmission): ApiChatAttempt? {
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
            return ApiChatAttempt(profile, options, provider(profile))
        }
        return null
    }

    /**
     * Реплика человека и ответ модели потоком. Ответ, прерванный или
     * неудачный, остаётся в переписке с пометкой, но в следующий запрос не
     * уходит (`Conversation.context`). Итог — текст отказа до отправки или `null`.
     */
    @Synchronized
    internal fun send(conversationId: CorrelationId, message: ApiChatSubmission, after: Cancel? = null, workspace: ChatProjectFiles? = null,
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
        val pending = ScheduledApiMessage(message, after, workspace, policy.revision, access)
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
        val error = send(conv.id, ApiChatSubmission(text, text, emptyList(), profile, project, null, null, null), after, workspace)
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
        return start(answered, ApiChatSubmission(text, text, emptyList(), profile, conv.project, options.model, options.effort, null), options, pollReply = true)
    }

    @Synchronized
    internal fun queueUnreadable(conversationId: CorrelationId): Boolean =
        conversationId in sealedScheduled && conversationId !in scheduledFlow.value

    @Synchronized
    internal fun returnToDraft(conversationId: CorrelationId, expected: ScheduledApiMessage): Outcome<ApiChatSubmission> {
        val returned = ApiChatQueue.returnToDraft(scheduledFlow.value[conversationId], expected) {
            writeChats(chatFlow.value, sealedScheduled - conversationId)
        }
        if (returned is Outcome.Success) scheduledFlow.update { it - conversationId }
        return returned
    }

    private fun advanceScheduled(conversationId: CorrelationId, turn: Cancel, status: EntryStatus?, waitingForPoll: Boolean) {
        val pending = scheduledFlow.value[conversationId] ?: return
        val conv = chatFlow.value.firstOrNull { it.id == conversationId } ?: return
        val decision = ApiChatQueue.advance(pending, conv, turn, status, waitingForPoll, ApiChatQueue.Environment(
            policyRevision = { AiAdmission.global.snapshot().revision },
            activeProject = { Controller.get(app.filesDir).project()?.project },
            profiles = { profileFlow.value },
            access = { chatAccess(conversationId) },
            workspace = { ChatProjectFiles.api(app, it) },
        ))
        val problem = when (decision) {
            ApiChatQueue.Decision.Ignore -> return
            is ApiChatQueue.Decision.Hold -> decision.reason
            is ApiChatQueue.Decision.Send -> start(conv, pending.submission, decision.options, pending)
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

    private fun start(conv: Conversation, message: ApiChatSubmission, options: ApiChatOptions, pending: ScheduledApiMessage? = null,
                      pollReply: Boolean = false): String? {
        val conversationId = conv.id
        val profile = message.profile
        val text = message.text
        ApiChatOptions.attachmentFailure(profile, options.model, message.images, message.pdfs)?.let { return it.errors.first().message }
        val checked = message.checkProjectAttachments { ChatProjectFiles.api(app, it) }
        if (checked is Outcome.Failure) return checked.errors.first().message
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
        val initial = ApiChatAttempt(profile, options, provider(profile))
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
            val result = ApiChatTurn.execute(withUser, message, initial, access, textScope, cancel, pending, pollReply,
                ApiChatTurn.Environment(
                    clock = Clock.SYSTEM,
                    admission = AiAdmission.global,
                    profiles = { profileFlow.value },
                    projectFiles = { ChatProjectFiles.api(app, it) },
                    openProject = { project, owner -> ApiProjectRuntime.open(app, project, owner) },
                    nextAttempt = ::nextChatAttempt,
                    handoverText = { first, next -> app.getString(R.string.chat_handover_used, first.options.model, next.profile.name, next.options.model) },
                    createPoll = { conversation, attempt, question ->
                        ChatPoll(ids.next(IdKinds.OPERATION), question, attempt.profile.id, pollBinding(conversation, attempt.profile), attempt.options.effort)
                    },
                ),
                ApiChatTurn.Observers(
                    text = { text -> runningFlow.update { m -> m[conversationId]?.let { m + (conversationId to it.copy(text = text)) } ?: m } },
                    tools = { summary -> runningFlow.update { m -> m[conversationId]?.let { m + (conversationId to it.copy(tools = summary)) } ?: m } },
                    context = { contextScope, contextCommit ->
                        synchronized<Unit>(this@ModelsStore) {
                            val latest = chatFlow.value.firstOrNull { it.id == conversationId }
                            if (latest?.entries?.lastOrNull()?.role == ChatRole.USER)
                                upsert(latest.copy(entries = latest.entries.dropLast(1) + latest.entries.last().copy(contextScope = contextScope, contextCommit = contextCommit)))
                        }
                    },
                    handover = { model, note ->
                        runningFlow.update { m -> m[conversationId]?.let { m + (conversationId to it.copy(model = model, handover = note)) } ?: m }
                    },
                ),
            )
            val entry = result.entry
            val handover = result.handover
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

    /** Модель по умолчанию из списка: у Anthropic — нынешняя Opus, иначе — первая. */
    fun suggest(models: List<ModelInfo>): String? = models.firstOrNull { it.id == "claude-opus-5-5" }?.id ?: models.firstOrNull()?.id
}

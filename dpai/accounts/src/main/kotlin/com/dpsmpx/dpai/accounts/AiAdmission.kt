package com.dpsmpx.dpai.accounts

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.AccountId
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue

enum class AiMode { SINGLE, MULTI_SEQUENTIAL }

/** API-профиль и CLI имеют разные источники идентичности; совпадение имён не делает их одной моделью. */
enum class AiBackend { ANTHROPIC_API, OPENAI_API, GEMINI_API, CLAUDE, CODEX, GEMINI, CLOUD_ROUTINE }

data class AiModelRef(val backend: AiBackend, val model: String?, val profile: AccountId? = null, val address: String? = null) {
    val api: Boolean get() = backend in setOf(AiBackend.ANTHROPIC_API, AiBackend.OPENAI_API, AiBackend.GEMINI_API)
    val native: Boolean get() = backend in setOf(AiBackend.CLAUDE, AiBackend.CODEX, AiBackend.GEMINI)
    init {
        require(model == null || model.length in 1..128 && model.none { it.isISOControl() || it.isWhitespace() })
        require(!api || profile != null && address != null && ApiProfiles.baseUrl(address) == null)
        require(api || address == null)
        require(!native || profile == null)
        require(backend != AiBackend.CLOUD_ROUTINE || profile != null && model == null)
    }
    fun json(): JsonObject = JsonObject.of("backend" to JsonString(backend.name), "model" to (model?.let(::JsonString) ?: JsonNull),
        "profile" to (profile?.value?.let(::JsonString) ?: JsonNull), "address" to (address?.let(::JsonString) ?: JsonNull))
    companion object {
        fun api(profile: ApiProfile, model: String = profile.model): AiModelRef = AiModelRef(when (profile.kind) {
            ProviderKind.ANTHROPIC -> AiBackend.ANTHROPIC_API
            ProviderKind.OPENAI_COMPATIBLE -> AiBackend.OPENAI_API
            ProviderKind.GEMINI -> AiBackend.GEMINI_API
        }, model, profile.id, profile.baseUrl)
        fun native(executor: Executor, model: String?): AiModelRef = AiModelRef(when (executor) {
            Executor.CLAUDE -> AiBackend.CLAUDE
            Executor.CODEX -> AiBackend.CODEX
            Executor.GEMINI -> AiBackend.GEMINI
        }, model)
        fun read(raw: JsonValue): AiModelRef {
            val o = raw as JsonObject
            require(o.fields.keys == setOf("backend", "model", "profile", "address"))
            fun optional(name: String): String? = if (o[name] == JsonNull) null else (o[name] as JsonString).value
            return AiModelRef(AiBackend.valueOf((o["backend"] as JsonString).value), optional("model"),
                optional("profile")?.let { IdKinds.ACCOUNT.parse(it).valueOrNull() ?: error("id не аккаунта") }, optional("address"))
        }
    }
}

/** Одна активная сессия в начальных режимах; разрешённые модели задаёт только человек. */
data class AiModePolicy(val mode: AiMode, val allowed: List<AiModelRef>) {
    init {
        require(allowed.size in 1..64 && allowed.distinct().size == allowed.size)
        require(allowed.all { it.model != null && it.backend != AiBackend.CLOUD_ROUTINE })
        require(mode != AiMode.SINGLE || allowed.size == 1)
    }
    val revision: String get() = Hashing.sha256(json()).hex
    fun apiHandoverCandidates(current: AiModelRef): List<AiModelRef> = if (mode == AiMode.MULTI_SEQUENTIAL && current.api) {
        ExecutorHandover.after(allowed, current).filter(AiModelRef::api)
    } else emptyList()
    fun json(): JsonObject = JsonObject.of("mode" to JsonString(mode.name), "allowed" to JsonArray(allowed.map { it.json() }))
    companion object {
        fun read(raw: JsonValue): AiModePolicy {
            val o = raw as JsonObject
            require(o.fields.keys == setOf("mode", "allowed"))
            val refs = (o["allowed"] as JsonArray).items.also { require(it.size in 1..64) }.map(AiModelRef::read)
            return AiModePolicy(AiMode.valueOf((o["mode"] as JsonString).value), refs)
        }
    }
}

/** Резерв CLI/облачного вызова переживает процесс приложения; текст и ключи в него не входят. */
data class AiReservation(val owner: String, val model: AiModelRef, val target: ExecutionTargetId? = null, val reference: String? = null, val turn: Int? = null, val location: String? = null, val environmentFingerprint: String? = null) {
    init {
        require(owner.length in 1..200 && owner.none(Char::isISOControl))
        require(reference == null || reference.length <= 500 && reference.none(Char::isISOControl))
        require(turn == null || turn > 0 && model.native)
        require(location == null || model.native && location.matches(Regex("[0-9a-f]{64}")))
        require(environmentFingerprint == null || model.native && target != null && location != null && turn != null &&
            environmentFingerprint.matches(Regex("[0-9a-f]{64}")))
    }
}

data class AiRoutingState(val policy: AiModePolicy? = null, val pending: List<AiReservation> = emptyList()) {
    init { require(pending.size <= 256 && pending.map { it.owner }.distinct().size == pending.size && pending.none { it.model.api }) }
    val revision: String get() = policy?.revision ?: "unconfigured"
    fun json(): JsonObject = JsonObject.of("format" to JsonString("dpai.model-routing"), "version" to JsonNumber.of(1),
        "policy" to (policy?.json() ?: JsonNull), "pending" to JsonArray(pending.map {
            val base = JsonObject.of("owner" to JsonString(it.owner), "model" to it.model.json(),
                "target" to (it.target?.value?.let(::JsonString) ?: JsonNull), "reference" to (it.reference?.let(::JsonString) ?: JsonNull),
                "turn" to (it.turn?.let { n -> JsonNumber.of(n) } ?: JsonNull), "location" to (it.location?.let(::JsonString) ?: JsonNull))
            // Legacy-записи сохраняют прежнюю схему. Старый читатель строгой записи откажет, а не потеряет привязку.
            it.environmentFingerprint?.let { fingerprint -> JsonObject(base.fields + ("environment" to JsonString(fingerprint))) } ?: base
        }))
    companion object {
        fun read(raw: JsonValue): Outcome<AiRoutingState> = try {
            val o = raw as JsonObject
            require(o.fields.keys == setOf("format", "version", "policy", "pending"))
            require(o["format"] == JsonString("dpai.model-routing") && o["version"] == JsonNumber.of(1))
            val pending = (o["pending"] as JsonArray).items.also { require(it.size <= 256) }.map {
                val r = it as JsonObject
                val legacy = setOf("owner", "model", "target", "reference", "turn", "location")
                require(r.fields.keys == legacy || r.fields.keys == legacy + "environment")
                val target = if (r["target"] == JsonNull) null else IdKinds.TARGET.parse((r["target"] as JsonString).value).valueOrNull() ?: error("id не target")
                AiReservation((r["owner"] as JsonString).value, AiModelRef.read(r["model"]!!), target,
                    if (r["reference"] == JsonNull) null else (r["reference"] as JsonString).value,
                    if (r["turn"] == JsonNull) null else (r["turn"] as JsonNumber).toLongExact()!!.also { n -> require(n in 1..Int.MAX_VALUE) }.toInt(),
                    if (r["location"] == JsonNull) null else (r["location"] as JsonString).value,
                    if ("environment" in r.fields) (r["environment"] as JsonString).value else null)
            }
            Outcome.success(AiRoutingState(if (o["policy"] == JsonNull) null else AiModePolicy.read(o["policy"]!!), pending))
        } catch (_: RuntimeException) { Outcome.failure(DiagCode.VALUE_INVALID, "неверная или неподдержанная настройка режима ИИ") }
    }
}

/**
 * Общий допуск, не планировщик задач. API держит резерв на всё общение с инструментами;
 * CLI — до подтверждённого завершения. Запись намерения CLI предшествует запуску.
 * Неизвестный исход сохраняет резерв и запрещает самовольный повтор или смену режима.
 */
class AiAdmission(private var installed: Boolean = true) {
    private var state = AiRoutingState()
    private var writer: (AiRoutingState) -> Outcome<Unit> = { Outcome.success(Unit) }
    private var problem: String? = null
    private val api = LinkedHashMap<String, AiModelRef>()
    // Тождество разрешения, а не только имя владельца: старый finally не снимает новый ход.
    private val permits = LinkedHashMap<String, Permit>()
    // До вызова раннера: только локальная подготовка, ни одного внешнего запуска.
    private data class Preparation(val model: AiModelRef, val target: ExecutionTargetId, val environmentFingerprint: String?)
    private val preparations = LinkedHashMap<String, Preparation>()
    private val apiPreparations = LinkedHashMap<String, ApiPreparation>()

    @Synchronized fun install(snapshot: Outcome<AiRoutingState>, persist: (AiRoutingState) -> Outcome<Unit>) {
        check(!installed || api.isEmpty() && state.pending.isEmpty() && preparations.isEmpty() && apiPreparations.isEmpty()) { "нельзя переустановить допуск с активными вызовами" }
        installed = true
        writer = persist
        when (snapshot) {
            is Outcome.Success -> { state = snapshot.value; problem = null }
            is Outcome.Failure -> { problem = snapshot.errors.joinToString("; ") { it.message } }
        }
    }
    @Synchronized fun snapshot(): AiRoutingState = state
    @Synchronized fun failure(): String? = problem
    @Synchronized fun active(): Int = api.size + state.pending.size + preparations.size + apiPreparations.size
    @Synchronized fun configured(): Boolean = installed && state.policy != null

    @Synchronized fun configure(expected: String, policy: AiModePolicy?, nativeQuiescent: Boolean): Outcome<Unit> {
        problem?.let { return Outcome.failure(DiagCode.STATE_CONFLICT, "настройка ИИ не прочитана: $it") }
        if (state.revision != expected) return Outcome.failure(DiagCode.STATE_CONFLICT, "настройка режима уже изменилась")
        if (active() != 0 || !nativeQuiescent) return busy()
        return commit(state.copy(policy = policy))
    }

    @Synchronized fun check(model: AiModelRef): Outcome<Unit> {
        if (!installed) return Outcome.success(Unit)
        problem?.let { return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "режим ИИ недоступен: $it") }
        val policy = state.policy ?: return Outcome.success(Unit)
        if (model !in policy.allowed) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "модель не разрешена в режиме ${policy.mode}")
        if (active() != 0) return busy()
        return Outcome.success(Unit)
    }

    @Synchronized fun acquire(owner: String, model: AiModelRef, target: ExecutionTargetId? = null, turn: Int? = null, location: String? = null): Outcome<Permit> {
        if (!installed) return Outcome.success(Permit(this, owner, false))
        when (val checked = check(model)) { is Outcome.Failure -> return checked; is Outcome.Success -> Unit }
        if (owner in api || owner in preparations || owner in apiPreparations || state.pending.any { it.owner == owner }) return busy()
        if (!model.api && state.pending.size >= 256) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "достигнут предел незавершённых ИИ-вызовов")
        if (model.api) api[owner] = model else {
            when (val saved = commit(state.copy(pending = state.pending + AiReservation(owner, model, target, turn = turn, location = location)))) {
                is Outcome.Failure -> return saved
                is Outcome.Success -> Unit
            }
        }
        return Outcome.success(issuePermit(owner))
    }

    /**
     * Атомарный допуск до создания сессии. Резерв в памяти не означает запуск:
     * после смерти процесса внешнего вызова ещё не было либо есть durable intent.
     */
    @Synchronized fun prepareNative(owner: String, model: AiModelRef, target: ExecutionTargetId, requireLegacyMode: Boolean = false,
                                    environmentFingerprint: String? = null): Outcome<Unit> {
        require(model.native && owner.length in 1..200 && owner.none(Char::isISOControl))
        if (environmentFingerprint != null && (!installed || requireLegacyMode || !environmentFingerprint.matches(Regex("[0-9a-f]{64}"))))
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "недоступен долговечный допуск строгой среды")
        if (!installed) return Outcome.success(Unit)
        if (requireLegacyMode && state.policy != null) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "CLI не поддерживает ограничения настроенного режима ИИ")
        when (val checked = check(model)) { is Outcome.Failure -> return checked; is Outcome.Success -> Unit }
        if (owner in api || owner in preparations || owner in apiPreparations || state.pending.any { it.owner == owner }) return busy()
        if (preparations.size >= 256) return busy()
        preparations[owner] = Preparation(model, target, environmentFingerprint)
        return Outcome.success(Unit)
    }

    /** Только первый ход с тем же точным владельцем, моделью и target.
     * Переход к durable intent под тем же замком: окно для второго API-вызова отсутствует.
     */
    @Synchronized fun acquireNativeTurn(owner: String, model: AiModelRef, target: ExecutionTargetId, turn: Int, location: String,
                                        environmentFingerprint: String? = null): Outcome<Permit> {
        val preparation = preparations[owner]
        if (preparation == null) {
            if (environmentFingerprint != null) return Outcome.failure(DiagCode.STATE_CONFLICT, "нет предварительного допуска строгой среды")
            return acquire(owner, model, target, turn, location)
        }
        if (preparation != Preparation(model, target, environmentFingerprint) || turn != 1) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "параметры запуска отличаются от предварительного резерва")
        }
        if (owner in api || state.pending.any { it.owner == owner } || state.pending.size >= 256) return busy()
        if (state.policy != null && (model !in state.policy!!.allowed || active() != 1)) return busy()
        val reservation = AiReservation(owner, model, target, turn = turn, location = location, environmentFingerprint = environmentFingerprint)
        when (val saved = commit(state.copy(pending = state.pending + reservation))) {
            is Outcome.Failure -> return saved
            is Outcome.Success -> preparations.remove(owner)
        }
        return Outcome.success(issuePermit(owner))
    }

    /** Раннер проверяет отпечаток перед любым обращением к внешнему агенту.
     * Отсутствие свидетельства не превращает строгий резерв в Legacy.
     */
    @Synchronized fun checkNativeEnvironment(owner: String, environmentFingerprint: String? = null): Outcome<Unit> {
        problem?.let { return Outcome.failure(DiagCode.STATE_CONFLICT, "режим ИИ не прочитан: $it") }
        val expected = preparations[owner]?.environmentFingerprint
            ?: state.pending.firstOrNull { it.owner == owner }?.environmentFingerprint
        return if (expected == environmentFingerprint) Outcome.success(Unit)
            else Outcome.failure(DiagCode.STATE_CONFLICT, "нет совпадающего свидетельства среды ИИ-запуска")
    }

    /** Отмена только локальной подготовки; никогда не освобождает durable intent. */
    @Synchronized fun abandonPreparation(owner: String) {
        preparations.remove(owner)
    }

    /**
     * Одноразовый резерв API-задачи. До передачи провайдеру внешних запросов нет.
     * Режим должен быть настроен; общий замок исключает конкурирующий вызов.
     */
    @Synchronized fun prepareApi(owner: String, model: AiModelRef, expectedRevision: String? = null): Outcome<ApiPreparation> {
        require(model.api && owner.length in 1..200 && owner.none(Char::isISOControl))
        if (expectedRevision != null && state.revision != expectedRevision)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "режим ИИ изменился после выбора маршрута")
        if (!configured()) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "общий режим ИИ не настроен")
        when (val checked = check(model)) { is Outcome.Failure -> return checked; is Outcome.Success -> Unit }
        if (owner in api || owner in preparations || owner in apiPreparations || state.pending.any { it.owner == owner }) return busy()
        val preparation = ApiPreparation(this, owner, model)
        apiPreparations[owner] = preparation
        return Outcome.success(preparation)
    }

    /** Только исходный gate и точная модель могут принять этот объект, один раз. */
    @Synchronized fun acceptApi(preparation: ApiPreparation, model: AiModelRef): Outcome<Permit> {
        val owner = preparation.owner
        if (apiPreparations[owner] !== preparation || preparation.model != model || !configured())
            return Outcome.failure(DiagCode.STATE_CONFLICT, "предварительный резерв API отсутствует или не соответствует модели")
        problem?.let { return Outcome.failure(DiagCode.STATE_CONFLICT, "режим ИИ не прочитан: $it") }
        if (active() != 1 || model !in state.policy!!.allowed) return busy()
        apiPreparations.remove(owner)
        api[owner] = model
        return Outcome.success(issuePermit(owner))
    }

    @Synchronized private fun abandonApi(preparation: ApiPreparation) {
        if (apiPreparations[preparation.owner] === preparation) apiPreparations.remove(preparation.owner)
    }

    class ApiPreparation internal constructor(private val gate: AiAdmission, val owner: String, val model: AiModelRef) : AutoCloseable {
        /** Не освобождает уже переданный резерв провайдера. */
        override fun close() { gate.abandonApi(this) }
    }

    /** Сверка уже существующего процесса не запускает новую модель и допускается при несовпадении политики. */
    @Synchronized fun recover(owner: String, model: AiModelRef, target: ExecutionTargetId?, location: String? = null,
                              environmentFingerprint: String? = null): Outcome<Unit> {
        if (environmentFingerprint != null && !installed)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет долговечного резерва строгой среды")
        if (!installed) return Outcome.success(Unit)
        if (model.api) return Outcome.failure(DiagCode.VALUE_INVALID, "API-вызов нельзя подхватывать как внешний процесс")
        if (owner in preparations || owner in apiPreparations || owner in api) return busy()
        state.pending.firstOrNull { it.owner == owner }?.let {
            // При подхвате CLI точная модель может быть неизвестна, но backend,
            // профиль, target и адрес обязаны соответствовать исходному запуску.
            return if (it.target == target && it.location == location && it.environmentFingerprint == environmentFingerprint &&
                it.model.backend == model.backend && it.model.profile == model.profile &&
                (model.model == null || it.model.model == model.model)) Outcome.success(Unit)
            else Outcome.failure(DiagCode.STATE_CONFLICT, "идентичность прежнего ИИ-запуска изменилась; требуется сверка исходного target")
        }
        if (state.pending.size >= 256) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "достигнут предел незавершённых ИИ-вызовов")
        if (environmentFingerprint != null)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "нельзя восстановить строгую среду без прежнего намерения")
        return commit(state.copy(pending = state.pending + AiReservation(owner, model, target, location = location)))
    }

    /** Вызывает только код, получивший подтверждение завершения, либо человек после сверки облачного маршрута. */
    @Synchronized fun release(owner: String): Outcome<Unit> {
        if (state.pending.any { it.owner == owner }) {
            val saved = commit(state.copy(pending = state.pending.filterNot { it.owner == owner }))
            if (saved is Outcome.Failure) return saved
        }
        api.remove(owner)
        permits.remove(owner)
        return Outcome.success(Unit)
    }

    /** Сверка завершения относится только к наблюдавшемуся durable intent. */
    @Synchronized fun release(expected: AiReservation): Outcome<Unit> {
        val current = state.pending.firstOrNull { it.owner == expected.owner } ?: return Outcome.success(Unit)
        if (current != expected) return Outcome.failure(DiagCode.STATE_CONFLICT, "резерв ИИ-хода изменился после сверки")
        return release(expected.owner)
    }

    private fun issuePermit(owner: String): Permit = Permit(this, owner, true).also { permits[owner] = it }

    @Synchronized private fun releasePermit(permit: Permit): Outcome<Unit> =
        if (permits[permit.owner] !== permit) Outcome.success(Unit) else release(permit.owner)

    @Synchronized fun cloudReference(owner: String, reference: String): Outcome<Unit> {
        if (reference.length !in 1..500 || reference.any(Char::isISOControl)) return Outcome.failure(DiagCode.VALUE_INVALID, "неверная ссылка облачной сессии")
        if (!installed) return Outcome.success(Unit)
        val current = state.pending.firstOrNull { it.owner == owner && it.model.backend == AiBackend.CLOUD_ROUTINE }
            ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "нет резерва облачного запуска")
        if (current.reference == reference) return Outcome.success(Unit)
        if (current.reference != null) return Outcome.failure(DiagCode.STATE_CONFLICT, "ссылка облачного запуска уже сохранена")
        return commit(state.copy(pending = state.pending.map { if (it.owner == owner) it.copy(reference = reference) else it }))
    }

    private fun commit(next: AiRoutingState): Outcome<Unit> {
        problem?.let { return Outcome.failure(DiagCode.STATE_CONFLICT, "режим ИИ не прочитан: $it") }
        return when (val saved = writer(next)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> Outcome.success(Unit).also { state = next }
        }
    }
    private fun <T> busy(): Outcome<T> = Outcome.failure(DiagCode.RUNNER_TURN_ACTIVE, "ИИ-вызов идёт или ожидает сверки; дождитесь завершения либо остановите его")

    class Permit internal constructor(private val gate: AiAdmission, val owner: String, private val tracked: Boolean) {
        fun release(): Outcome<Unit> = if (tracked) gate.releasePermit(this) else Outcome.success(Unit)
    }
    companion object { val global: AiAdmission = AiAdmission(installed = false) }
}

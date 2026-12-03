package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.ids.WorktreeId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.tasks.TaskDifficulty
import com.dpsmpx.dpai.verification.Verdict
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.verification.VerifyStep

/** Только метаданные: никакого prompt, ответа модели, текста файла или ключа API. */
data class ApiTaskRunIdentity(
    val project: ProjectId,
    val task: TaskId,
    val session: SessionId,
    val tree: WorktreeId,
    val target: ExecutionTargetId,
    val model: AiModelRef,
    val bindingHash: String,
    val baseHead: String? = null,
    val difficulty: TaskDifficulty? = null,
) {
    init {
        require(model.api && model.model != null && bindingHash.matches(Regex("[a-f0-9]{64}")) &&
            (baseHead == null || validHead(baseHead)) && (difficulty == null || baseHead != null))
    }

    companion object {
        fun validHead(head: String): Boolean = head.matches(Regex("(?:[a-f0-9]{40}|[a-f0-9]{64})"))

        fun binding(contextRevision: String, scope: Set<String>): String =
            Hashing.sha256(contextRevision + "\u0000" + scope.sorted().joinToString("\u0000")).hex
    }
}

enum class ApiTaskRunPhase {
    /** Дерево и привязка сохранены, провайдер ещё не получал разрешения. */
    PREPARED,
    /** Намерение записано до сетевого вызова; после смерти процесса исход неизвестен. */
    STARTED,
    /** Модель вернула нормальный ответ; не результат проверки и не DONE. */
    REPORTED,
    /** Отказ, отмена, обрыв или иной неуспех: нужна сверка рабочего дерева. */
    RECONCILE,
}

data class ApiTaskRunRecord(val identity: ApiTaskRunIdentity, val phase: ApiTaskRunPhase, val reason: DiagCode? = null) {
    init { require((phase == ApiTaskRunPhase.RECONCILE) == (reason != null)) }
}

/** Сохранённый итог проверки, не разрешение на коммит или снятие маркера. */
data class ApiTaskVerificationReceipt(
    val identity: ApiTaskRunIdentity,
    val level: VerifyLevel,
    val verdict: Verdict,
    val reportHash: String,
    val fingerprint: String,
    val profileHash: String,
)

/**
 * Намерение закрепить именно этот проверенный объект. Не доказывает
 * продвижение ветки, прохождение automation gates или завершение задачи.
 */
data class ApiTaskAcceptanceIntent(
    val receipt: ApiTaskVerificationReceipt,
    val branch: String,
    val treeHash: String,
    val commitHash: String,
    val gatesPassed: Boolean = false,
) {
    init {
        require(receipt.identity.baseHead != null && receipt.verdict == Verdict.PASSED)
        require(listOf(receipt.reportHash, receipt.fingerprint, receipt.profileHash).all { it.matches(Regex("[a-f0-9]{64}")) })
        require(branch.isNotBlank() && branch.length <= 1024 && !branch.startsWith("-") && branch.none(Char::isISOControl))
        require(ApiTaskRunIdentity.validHead(treeHash) && ApiTaskRunIdentity.validHead(commitHash))
        require(treeHash.length == receipt.identity.baseHead.length && commitHash.length == treeHash.length)
        require(commitHash != receipt.identity.baseHead && commitHash != treeHash)
    }
}

/** Точный порядок и параметры шагов, без сохранения самих команд в свидетельстве. */
internal fun apiVerificationProfileHash(project: ProjectId, level: VerifyLevel, steps: List<VerifyStep>): String =
    Hashing.sha256(JsonObject.of(
        "project" to JsonString(project.value), "level" to JsonString(level.name),
        "steps" to JsonArray(steps.map { step -> JsonObject.of(
            "name" to JsonString(step.name), "command" to JsonArray(step.command.map(::JsonString)),
            "required" to JsonBool(step.required), "timeout" to JsonString(step.timeout.toString()),
        ).let { fields ->
            // Старые свидетельства без разбиения остаются действительными для того же набора шагов.
            if (step.stage == com.dpsmpx.dpai.verification.VerifyStage.INSTRUMENTAL) fields
            else JsonObject(fields.fields + ("stage" to JsonString(step.stage.name)))
        } }),
    )).hex

/**
 * Долговечное намерение одного API-хода на сессию. Не создаёт параллельную
 * очередь. После STARTED повтор с тем же session запрещён, даже если
 * приложение умерло до отправки запроса. Решение о продолжении принимает
 * основной контур после сверки, не этот документ. Старую версию после
 * ошибки чтения нельзя считать актуальным подтверждением завершения.
 */
class ApiTaskRunStore(private val documents: DocumentStore) {
    fun read(session: SessionId): Outcome<ApiTaskRunRecord?> = synchronized(lock) { readLocked(session) }

    /** Маркер задачи записывается первым: новый SessionId не обходит незавершённый ход. */
    fun readTask(task: TaskId): Outcome<ApiTaskRunRecord?> = synchronized(lock) { readTaskLocked(task) }

    fun begin(identity: ApiTaskRunIdentity): Outcome<Unit> = synchronized(lock) {
        when (val previous = readLocked(identity.session)) {
            is Outcome.Failure -> return@synchronized previous
            is Outcome.Success -> previous.value?.let { record ->
                if (record != ApiTaskRunRecord(identity, ApiTaskRunPhase.PREPARED)) return@synchronized conflict()
                return@synchronized when (val marker = readTaskLocked(identity.task)) {
                    is Outcome.Failure -> marker
                    is Outcome.Success -> if (marker.value == record) save(key(identity.session), record.copy(phase = ApiTaskRunPhase.STARTED)) else conflict()
                }
            }
        }
        when (val previous = readTaskLocked(identity.task)) {
            is Outcome.Failure -> return@synchronized previous
            is Outcome.Success -> if (previous.value != null) return@synchronized conflict()
        }
        val record = ApiTaskRunRecord(identity, ApiTaskRunPhase.STARTED)
        // Две записи не являются общей транзакцией. Отказ второй оставляет
        // маркер задачи и блокирует повтор, но не разрешает сетевой вызов.
        when (val fenced = save(taskKey(identity.task), record)) {
            is Outcome.Failure -> fenced
            is Outcome.Success -> save(key(identity.session), record)
        }
    }

    internal fun recordPrepared(identity: ApiTaskRunIdentity): Outcome<Unit> = synchronized(lock) {
        when (val existing = readLocked(identity.session)) {
            is Outcome.Failure -> return@synchronized existing
            is Outcome.Success -> if (existing.value != null) return@synchronized conflict()
        }
        when (val marker = readTaskLocked(identity.task)) {
            is Outcome.Failure -> return@synchronized marker
            is Outcome.Success -> if (marker.value != null) return@synchronized conflict()
        }
        when (val fenced = save(taskKey(identity.task), ApiTaskRunRecord(identity, ApiTaskRunPhase.STARTED))) {
            is Outcome.Failure -> fenced
            is Outcome.Success -> save(key(identity.session), ApiTaskRunRecord(identity, ApiTaskRunPhase.PREPARED))
        }
    }

    /** Только после сверки исходной ветки и явного отказа от принятия или до сети. */
    internal fun abandon(run: ApiTaskRunRecord, reason: DiagCode): Outcome<ApiTaskRunRecord> = synchronized(lock) {
        when (val current = readTaskLocked(run.identity.task)) {
            is Outcome.Failure -> return@synchronized current
            is Outcome.Success -> if (current.value != run) return@synchronized conflict()
        }
        val closed = run.copy(phase = ApiTaskRunPhase.RECONCILE, reason = reason)
        when (val saved = save(key(run.identity.session), closed)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> Outcome.success(closed, saved.diagnostics)
        }
    }

    /**
     * Закрытая подготовка без сетевого намерения. Под тем же lock, что begin:
     * либо поздний begin уже записал намерение (отказ), либо этот маркер
     * запрещает ему запуск. Сессия остаётся в истории и после снятия маркера.
     */
    internal fun recordUnsentCancellation(identity: ApiTaskRunIdentity, reason: DiagCode = DiagCode.CANCELLED_BY_USER): Outcome<Unit> = synchronized(lock) {
        if (identity.baseHead == null) return@synchronized conflict()
        when (val previous = readLocked(identity.session)) {
            is Outcome.Failure -> return@synchronized previous
            is Outcome.Success -> if (previous.value != null) return@synchronized conflict()
        }
        when (val previous = readTaskLocked(identity.task)) {
            is Outcome.Failure -> return@synchronized previous
            is Outcome.Success -> if (previous.value != null) return@synchronized conflict()
        }
        val fence = ApiTaskRunRecord(identity, ApiTaskRunPhase.STARTED)
        when (val saved = save(taskKey(identity.task), fence)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> save(key(identity.session), ApiTaskRunRecord(identity,
                ApiTaskRunPhase.RECONCILE, reason))
        }
    }

    fun settle(identity: ApiTaskRunIdentity, reason: DiagCode?): Outcome<Unit> = synchronized(lock) {
        when (val previous = readTaskLocked(identity.task)) {
            is Outcome.Failure -> previous
            is Outcome.Success -> {
                val record = previous.value
                if (record == null || record.identity != identity || record.phase != ApiTaskRunPhase.STARTED) conflict()
                else save(key(identity.session), ApiTaskRunRecord(identity, if (reason == null) ApiTaskRunPhase.REPORTED else ApiTaskRunPhase.RECONCILE, reason))
            }
        }
    }

    /**
     * До запуска повторной проверки заменяем прежний отчёт долговечным
     * запретом принятия. Не удаляем документ: восстановление старой копии
     * после сбоя записи тоже должно быть отказом, а не PASSED.
     */
    internal fun invalidateVerification(identity: ApiTaskRunIdentity): Outcome<Unit> = synchronized(lock) {
        when (val intent = readAcceptanceLocked(identity)) {
            is Outcome.Failure -> return@synchronized intent
            is Outcome.Success -> if (intent.value != null) return@synchronized conflict()
        }
        when (val run = readTaskLocked(identity.task)) {
            is Outcome.Failure -> return@synchronized run
            is Outcome.Success -> if (run.value != ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED))
                return@synchronized conflict()
        }
        if (identity.baseHead == null) return@synchronized conflict()
        val document = JsonObject.of("format" to JsonString("dpai.api-task-verification-pending"),
            "version" to JsonNumber.of(1), "run" to encode(ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED)))
        when (val saved = documents.write(verificationKey(identity.session), document)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> Outcome.success(Unit, saved.diagnostics)
        }
    }

    /** Свидетельство проверочного прогона, не разрешение на снятие маркера. */
    fun recordVerification(identity: ApiTaskRunIdentity, report: com.dpsmpx.dpai.verification.VerificationReport, fingerprint: String, profileHash: String): Outcome<Unit> = synchronized(lock) {
        when (val intent = readAcceptanceLocked(identity)) {
            is Outcome.Failure -> return@synchronized intent
            is Outcome.Success -> if (intent.value != null) return@synchronized conflict()
        }
        when (val run = readTaskLocked(identity.task)) {
            is Outcome.Failure -> return@synchronized run
            is Outcome.Success -> {
                val record = run.value ?: return@synchronized conflict()
                if (record.identity != identity || record.phase != ApiTaskRunPhase.REPORTED) return@synchronized conflict()
            }
        }
        if (identity.baseHead == null || report.commit != identity.baseHead || report.project != identity.project || !fingerprint.matches(Regex("[a-f0-9]{64}")) || !profileHash.matches(Regex("[a-f0-9]{64}")))
            return@synchronized conflict()
        val document = JsonObject.of("format" to JsonString("dpai.api-task-verification"), "version" to JsonNumber.of(3),
            "run" to encode(ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED)),
            "level" to JsonString(report.level.name), "verdict" to JsonString(report.verdict.name),
            "reportHash" to JsonString(report.hash.hex), "fingerprint" to JsonString(fingerprint), "profileHash" to JsonString(profileHash))
        when (val saved = documents.write(verificationKey(identity.session), document)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> Outcome.success(Unit, saved.diagnostics)
        }
    }

    /** Читает только актуальное свидетельство того же подтверждённого хода. */
    fun readVerification(identity: ApiTaskRunIdentity, expectedFingerprint: String, expectedProfileHash: String): Outcome<ApiTaskVerificationReceipt?> = synchronized(lock) {
        when (val run = readTaskLocked(identity.task)) {
            is Outcome.Failure -> return@synchronized run
            is Outcome.Success -> if (run.value != ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED))
                return@synchronized conflict()
        }
        if (!expectedFingerprint.matches(Regex("[a-f0-9]{64}")) || !expectedProfileHash.matches(Regex("[a-f0-9]{64}"))) return@synchronized conflict()
        val document = when (val result = documents.read(verificationKey(identity.session))) {
            is Outcome.Failure -> return@synchronized result
            is Outcome.Success -> {
                if (result.diagnostics.any { it.code == DiagCode.STORAGE_RECOVERED_LKG } || result.value?.fromLastKnownGood == true)
                    return@synchronized Outcome.failure(DiagCode.STORAGE_CORRUPTED, "версия свидетельства API-проверки восстановлена; требуется новая проверка")
                result.value ?: return@synchronized Outcome.success(null)
            }
        }
        try {
            val o = document.content
            if (o["format"] == JsonString("dpai.api-task-verification-pending")) {
                require(o.fields.keys == setOf("format", "version", "run") && o["version"] == JsonNumber.of(1))
                require(decode(o["run"] as JsonObject) == ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED))
                return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "повторная проверка не завершена; требуется новая проверка")
            }
            if (o["format"] == JsonString("dpai.api-task-verification") && o["version"] in setOf(JsonNumber.of(1), JsonNumber.of(2)))
                return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "свидетельство без привязки профиля; требуется новая проверка")
            require(o.fields.keys == setOf("format", "version", "run", "level", "verdict", "reportHash", "fingerprint", "profileHash"))
            fun text(name: String) = (o[name] as JsonString).value
            require(text("format") == "dpai.api-task-verification" && o["version"] == JsonNumber.of(3))
            require(decode(o["run"] as JsonObject) == ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED))
            require(identity.baseHead != null)
            val hash = text("reportHash")
            require(hash.matches(Regex("[a-f0-9]{64}")))
            val fingerprint = text("fingerprint")
            require(fingerprint.matches(Regex("[a-f0-9]{64}")))
            val level = VerifyLevel.valueOf(text("level"))
            val verdict = Verdict.valueOf(text("verdict"))
            if (fingerprint != expectedFingerprint)
                return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "отпечаток Git изменился; требуется новая проверка")
            val profileHash = text("profileHash")
            require(profileHash.matches(Regex("[a-f0-9]{64}")))
            if (profileHash != expectedProfileHash)
                return@synchronized Outcome.failure(DiagCode.STATE_CONFLICT, "профиль проверки изменился; требуется новая проверка")
            Outcome.success(ApiTaskVerificationReceipt(identity, level, verdict, hash, fingerprint, profileHash))
        } catch (_: RuntimeException) {
            Outcome.failure(DiagCode.STORAGE_CORRUPTED, "неверное свидетельство API-проверки")
        }
    }

    /** Чтение намерения не зависит от текущего HEAD: он мог уже измениться. */
    fun readAcceptance(identity: ApiTaskRunIdentity): Outcome<ApiTaskAcceptanceIntent?> = synchronized(lock) {
        readAcceptanceLocked(identity)
    }

    /** Только точное актуальное PASSED; повтор допустим лишь для той же записи. */
    internal fun beginAcceptance(intent: ApiTaskAcceptanceIntent): Outcome<Unit> = synchronized(lock) {
        val receipt = intent.receipt
        val identity = receipt.identity
        val previous = when (val existing = readAcceptanceLocked(identity)) {
            is Outcome.Failure -> return@synchronized existing
            is Outcome.Success -> existing.value
        }
        if (intent.gatesPassed || previous != null && previous.copy(gatesPassed = false) != intent) return@synchronized conflict()
        when (val saved = readVerification(identity, receipt.fingerprint, receipt.profileHash)) {
            is Outcome.Failure -> return@synchronized saved
            is Outcome.Success -> if (saved.value != receipt) return@synchronized conflict()
        }
        if (previous != null) return@synchronized Outcome.success(Unit)
        saveAcceptance(intent)
    }

    internal fun approveAcceptance(expected: ApiTaskAcceptanceIntent): Outcome<Unit> = synchronized(lock) {
        val receipt = expected.receipt
        val identity = receipt.identity
        when (val current = readAcceptanceLocked(identity)) {
            is Outcome.Failure -> return@synchronized current
            is Outcome.Success -> if (current.value != expected) return@synchronized conflict()
        }
        when (val saved = readVerification(identity, receipt.fingerprint, receipt.profileHash)) {
            is Outcome.Failure -> return@synchronized saved
            is Outcome.Success -> if (saved.value != receipt) return@synchronized conflict()
        }
        saveAcceptance(expected.copy(gatesPassed = true))
    }

    private fun saveAcceptance(intent: ApiTaskAcceptanceIntent): Outcome<Unit> {
        val receipt = intent.receipt
        val identity = receipt.identity
        val document = JsonObject.of("format" to JsonString("dpai.api-task-acceptance"), "version" to JsonNumber.of(2),
            "run" to encode(ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED)),
            "level" to JsonString(receipt.level.name), "reportHash" to JsonString(receipt.reportHash),
            "fingerprint" to JsonString(receipt.fingerprint), "profileHash" to JsonString(receipt.profileHash),
            "branch" to JsonString(intent.branch), "treeHash" to JsonString(intent.treeHash), "commitHash" to JsonString(intent.commitHash),
            "gatesPassed" to JsonBool(intent.gatesPassed))
        return when (val saved = documents.write(acceptanceKey(identity.session), document)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> Outcome.success(Unit, saved.diagnostics)
        }
    }

    private fun readAcceptanceLocked(identity: ApiTaskRunIdentity): Outcome<ApiTaskAcceptanceIntent?> {
        val document = when (val result = documents.read(acceptanceKey(identity.session))) {
            is Outcome.Failure -> return result
            is Outcome.Success -> {
                if (result.diagnostics.any { it.code == DiagCode.STORAGE_RECOVERED_LKG } || result.value?.fromLastKnownGood == true)
                    return Outcome.failure(DiagCode.STORAGE_CORRUPTED, "версия намерения принятия восстановлена; требуется сверка")
                result.value ?: return Outcome.success(null)
            }
        }
        return try {
            val o = document.content
            val v1 = o["version"] == JsonNumber.of(1)
            val fields = setOf("format", "version", "run", "level", "reportHash", "fingerprint",
                "profileHash", "branch", "treeHash", "commitHash")
            require(o.fields.keys == if (v1) fields else fields + "gatesPassed")
            fun text(name: String) = (o[name] as JsonString).value
            require(text("format") == "dpai.api-task-acceptance" && (v1 || o["version"] == JsonNumber.of(2)))
            require(decode(o["run"] as JsonObject) == ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED))
            val receipt = ApiTaskVerificationReceipt(identity, VerifyLevel.valueOf(text("level")), Verdict.PASSED,
                text("reportHash"), text("fingerprint"), text("profileHash"))
            Outcome.success(ApiTaskAcceptanceIntent(receipt, text("branch"), text("treeHash"), text("commitHash"),
                !v1 && (o["gatesPassed"] as JsonBool).value))
        } catch (_: RuntimeException) {
            Outcome.failure(DiagCode.STORAGE_CORRUPTED, "неверное намерение принятия API-задачи")
        }
    }

    /**
     * Только после долговечной записи CANCELLED задачи/сессии и освобождения
     * дерева основным контуром. История сессии остаётся: её ход не повторить.
     */
    internal fun clearCancelledTaskFence(identity: ApiTaskRunIdentity): Outcome<Unit> = synchronized(lock) {
        val expected = ApiTaskRunRecord(identity, ApiTaskRunPhase.RECONCILE, DiagCode.CANCELLED_BY_USER)
        clearTaskFence(expected)
    }

    internal fun clearFailedTaskFence(run: ApiTaskRunRecord): Outcome<Unit> = synchronized(lock) {
        if (run.phase != ApiTaskRunPhase.RECONCILE) return@synchronized conflict()
        clearTaskFence(run)
    }

    internal fun clearAcceptedTaskFence(intent: ApiTaskAcceptanceIntent): Outcome<Unit> = synchronized(lock) {
        val identity = intent.receipt.identity
        when (val saved = readAcceptanceLocked(identity)) {
            is Outcome.Failure -> return@synchronized saved
            is Outcome.Success -> if (!intent.gatesPassed || saved.value != intent) return@synchronized conflict()
        }
        clearTaskFence(ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED))
    }

    private fun clearTaskFence(expected: ApiTaskRunRecord): Outcome<Unit> {
        val identity = expected.identity
        when (val run = readLocked(identity.session)) {
            is Outcome.Failure -> return run
            is Outcome.Success -> if (run.value != expected) return conflict()
        }
        return when (val marker = readTaskLocked(identity.task)) {
            is Outcome.Failure -> marker
            is Outcome.Success -> when (marker.value) {
                null -> Outcome.success(Unit)
                expected -> documents.delete(taskKey(identity.task))
                else -> conflict()
            }
        }
    }

    private fun save(key: String, record: ApiTaskRunRecord): Outcome<Unit> = when (val saved = documents.write(key, encode(record))) {
        is Outcome.Failure -> saved
        is Outcome.Success -> Outcome.success(Unit, saved.diagnostics)
    }

    private fun readTaskLocked(task: TaskId): Outcome<ApiTaskRunRecord?> {
        val marker = when (val result = readRecord(taskKey(task))) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value ?: return Outcome.success(null)
        }
        if (marker.identity.task != task || marker.phase != ApiTaskRunPhase.STARTED) return conflict()
        return when (val run = readLocked(marker.identity.session)) {
            is Outcome.Failure -> run
            is Outcome.Success -> if (run.value?.identity == marker.identity) run
                else Outcome.failure(DiagCode.STATE_CONFLICT, "маркер задачи записан, но намерение сессии отсутствует или не совпадает; требуется сверка")
        }
    }

    private fun readLocked(session: SessionId): Outcome<ApiTaskRunRecord?> = when (val result = readRecord(key(session))) {
        is Outcome.Failure -> result
        is Outcome.Success -> if (result.value?.identity?.session.let { it == null || it == session }) result else conflict()
    }

    private fun readRecord(key: String): Outcome<ApiTaskRunRecord?> {
        val document = when (val result = documents.read(key)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> {
                if (result.diagnostics.any { it.code == DiagCode.STORAGE_RECOVERED_LKG } || result.value?.fromLastKnownGood == true)
                    return Outcome.failure(DiagCode.STORAGE_CORRUPTED, "версия намерения API-хода восстановлена; требуется ручная сверка")
                result.value ?: return Outcome.success(null)
            }
        }
        return try {
            Outcome.success(decode(document.content))
        } catch (_: RuntimeException) { Outcome.failure(DiagCode.STORAGE_CORRUPTED, "неверный документ намерения API-хода") }
    }

    private fun encode(r: ApiTaskRunRecord): JsonObject = with(r.identity) {
        val version = when { difficulty != null -> 3; baseHead != null -> 2; else -> 1 }
        val encoded = JsonObject.of("format" to JsonString("dpai.api-task-run"), "version" to JsonNumber.of(version),
            "project" to JsonString(project.value), "task" to JsonString(task.value), "session" to JsonString(session.value),
            "tree" to JsonString(tree.value), "target" to JsonString(target.value), "model" to model.json(),
            "binding" to JsonString(bindingHash), "phase" to JsonString(r.phase.name), "reason" to (r.reason?.name?.let(::JsonString) ?: JsonNull))
        JsonObject(encoded.fields + listOfNotNull(baseHead?.let { "baseHead" to JsonString(it) },
            difficulty?.let { "difficulty" to JsonString(it.name) }))
    }

    private fun decode(o: JsonObject): ApiTaskRunRecord {
        val version = (o["version"] as JsonNumber).toLongExact()
        val keys = setOf("format", "version", "project", "task", "session", "tree", "target", "model", "binding", "phase", "reason")
        require(o.fields.keys == when (version) { 1L -> keys; 2L -> keys + "baseHead"; 3L -> keys + "baseHead" + "difficulty"; else -> error("версия") })
        fun text(name: String) = (o[name] as JsonString).value
        require(text("format") == "dpai.api-task-run")
        val identity = ApiTaskRunIdentity(
            IdKinds.PROJECT.parse(text("project")).valueOrNull()!!, IdKinds.TASK.parse(text("task")).valueOrNull()!!,
            IdKinds.SESSION.parse(text("session")).valueOrNull()!!, IdKinds.WORKTREE.parse(text("tree")).valueOrNull()!!,
            IdKinds.TARGET.parse(text("target")).valueOrNull()!!, AiModelRef.read(o["model"]!!), text("binding"),
            if (version == 1L) null else text("baseHead"), if (version == 3L) TaskDifficulty.valueOf(text("difficulty")) else null)
        return ApiTaskRunRecord(identity, ApiTaskRunPhase.valueOf(text("phase")),
            if (o["reason"] == JsonNull) null else DiagCode.valueOf(text("reason")))
    }

    private fun <T> conflict(): Outcome<T> = Outcome.failure(DiagCode.STATE_CONFLICT, "намерение API-сессии уже существует или не соответствует ходу")
    private fun key(session: SessionId) = "api-run-" + session.value.lowercase()
    private fun verificationKey(session: SessionId) = "api-verify-" + session.value.lowercase()
    private fun acceptanceKey(session: SessionId) = "api-accept-" + session.value.lowercase()
    private fun taskKey(task: TaskId) = "api-task-" + task.value.lowercase()

    companion object { private val lock = Any() }
}

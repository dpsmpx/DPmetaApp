package com.dpsmpx.dpai.orchestrator.control

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.TypedId
import com.dpsmpx.dpai.core.operation.OperationResult
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.notifications.RequestKind
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.tasks.ReviewRole
import com.dpsmpx.dpai.tasks.TaskClass
import com.dpsmpx.dpai.tasks.TaskPolicy
import kotlin.time.Duration.Companion.minutes

/**
 * Команды оркестратора в JSON (D-47): то, что `dpai` шлёт приложению.
 * Поле `command` — имя операции (`task.hold`, `session.send`, …), остальные
 * — аргументы; разбор строгий, неизвестное поле — отказ (D-09).
 * `confirmed` — человек подтвердил опасное (ТЗ, §68): без него отмена и
 * исключение не исполняются.
 */
object CommandCodec {
    data class Parsed(val command: Command, val confirmed: Boolean)

    /** Опасные команды: теряют несохранённую работу или записывают «готово» без проверки. */
    fun dangerous(c: Command): Boolean = c is Command.Cancel || c is Command.Waive

    fun encode(c: Command, confirmed: Boolean = false): JsonObject {
        val f = linkedMapOf<String, JsonValue>("command" to JsonString(name(c)))
        fun id(k: String, v: TypedId) = f.put(k, JsonString(v.value))
        fun str(k: String, v: String?) = v?.let { f.put(k, JsonString(it)) }
        when (c) {
            is Command.AnswerRequest -> { str("uri", c.uri); str("text", c.text); str("channel", c.channel) }
            is Command.Delivered -> { id("request", c.request); str("channel", c.channel) }
            is Command.Probe -> { str("kind", c.kind.name); c.ttl?.let { f["ttlMinutes"] = JsonNumber.of(it.inWholeMinutes) } }
            is Command.AddTask -> {
                str("title", c.title); str("objective", c.objective); str("priority", c.priority.name)
                str("taskClass", c.policy.taskClass.name); str("model", c.policy.model); str("effort", c.policy.effort)
                c.policy.maxBudgetUsdCents?.let { f["budgetCents"] = JsonNumber.of(it) }
                if (c.policy.reviews.isNotEmpty()) f["reviews"] = roles(c.policy.reviews)
                // Исполнитель и ревьюер (D-100): Claude не пишется — прежние команды те же.
                if (c.policy.executor != com.dpsmpx.dpai.core.ids.Executor.CLAUDE) str("executor", c.policy.executor.key)
                str("reviewExecutor", c.policy.reviewExecutor?.key)
                if (c.policy.minimumDifficulty != com.dpsmpx.dpai.tasks.TaskDifficulty.TRIVIAL) str("minimumDifficulty", c.policy.minimumDifficulty.name)
                if (!c.policy.routingFacts.empty) f["routingFacts"] = c.policy.routingFacts.json()
                if (c.policy.routeApi) f["routeApi"] = JsonBool(true)
                if (c.policy.apiRole != com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER) str("apiRole", c.policy.apiRole.name)
                if (c.scope.isNotEmpty()) f["scope"] = JsonArray(c.scope.sorted().map(::JsonString))
                if (c.dependencies.isNotEmpty()) f["dependsOn"] = JsonArray(c.dependencies.map { JsonString(it.value) }.sortedBy { it.value })
                if (!c.earlierChatTokens.empty) f["earlierChatTokens"] = c.earlierChatTokens.toJson()
            }
            is Command.AddTaskPlan -> {
                id("project", c.project)
                f["base"] = encode(c.base)
                if (c.parallel) f["parallel"] = JsonBool(true)
                f["steps"] = JsonArray(c.steps.map { step ->
                    JsonObject.of(
                        "code" to JsonString(step.slug), "title" to JsonString(step.title),
                        "scope" to JsonArray(step.scope.sorted().map(::JsonString)),
                        "after" to JsonArray(step.after.sorted().map(::JsonString)),
                    )
                })
            }
            is Command.SetScope -> { id("task", c.task); f["scope"] = JsonArray(c.scope.sorted().map(::JsonString)) }
            is Command.SetDependencies -> { id("task", c.task); f["dependsOn"] = JsonArray(c.dependencies.map { JsonString(it.value) }.sortedBy { it.value }) }
            is Command.SetPriority -> { id("task", c.task); str("priority", c.priority.name) }
            is Command.SetPolicy -> {
                id("task", c.task); str("taskClass", c.taskClass.name); str("model", c.model); str("effort", c.effort)
                c.maxBudgetUsdCents?.let { f["budgetCents"] = JsonNumber.of(it) }
                c.reviews?.let { f["reviews"] = roles(it) }
                str("minimumDifficulty", c.minimumDifficulty?.name)
                c.routingFacts?.let { f["routingFacts"] = it.json() }
                str("apiRole", c.apiRole?.name)
            }
            is Command.Hold -> id("task", c.task)
            is Command.Resume -> id("task", c.task)
            is Command.Cancel -> id("task", c.task)
            is Command.Retry -> { id("task", c.task); str("text", c.text) }
            is Command.Verify -> id("task", c.task)
            is Command.Waive -> { id("task", c.task); str("reason", c.reason) }
            is Command.StopSession -> id("session", c.session)
            is Command.RunFirst -> id("task", c.task)
            is Command.Reassign -> id("session", c.session)
            is Command.SendToSession -> {
                id("session", c.session); str("text", c.text); str("model", c.model); str("effort", c.effort)
                c.afterCurrent?.let { f["afterCurrent"] = JsonBool(it) }
                c.fileBinding?.let { f["fileBinding"] = it.json() }
            }
            is Command.AnswerChatPoll -> {
                id("session", c.session); id("poll", c.poll); str("text", c.text)
                c.option?.let { f["option"] = JsonNumber.of(it) }
            }
            is Command.WithdrawQueuedMessage -> {
                id("session", c.session); str("revision", c.revision); f["index"] = JsonNumber.of(c.index)
            }
            is Command.AcknowledgeQueueRecovery -> { id("session", c.session); str("revision", c.revision) }
            is Command.SetNearPercent -> { id("subscription", c.subscription); f["percent"] = JsonNumber.of(c.percent) }
            is Command.SetRotation -> { id("subscription", c.subscription); f["allowed"] = JsonBool(c.allowed) }
            is Command.MoveTask -> { id("task", c.task); id("target", c.target) }
            is Command.SetTargetEnabled -> { id("target", c.target); f["enabled"] = JsonBool(c.enabled) }
            is Command.SetSlotEnabled -> { id("slot", c.slot); f["enabled"] = JsonBool(c.enabled) }
            is Command.SetSessionLimit -> c.limit?.let { f["limit"] = JsonNumber.of(it) }
            is Command.SetExecutorSwitch -> f["auto"] = JsonBool(c.auto)
            is Command.SetExecutor -> { id("task", c.task); str("executor", c.executor.key) }
            is Command.Archive -> { id("task", c.task); f["archived"] = JsonBool(c.archived) }
            is Command.ArchiveFinished -> Unit
        }
        str("key", c.key)
        if (confirmed) f["confirmed"] = JsonBool(true)
        return JsonObject(f)
    }

    private fun roles(rs: Set<ReviewRole>) = JsonArray(rs.sorted().map { JsonString(it.name) })

    /** Имя в JSON: операция, у «свежей сессии» — своё. */
    fun name(c: Command): String = c.operation

    /**
     * Разбор команды от `dpai`; [by] — кто (в происхождение итога). Команды,
     * которые только у оболочки (`request.delivered`), снаружи не принимаются.
     */
    fun decode(json: JsonObject, by: String): Outcome<Parsed> {
        val d = DiagnosticCollector()
        val f = JsonFields(json, "$", d)
        val name = f.string("command") ?: return Outcome.Failure(d.all)
        val key = f.optString("key")
        val confirmed = if (f.has("confirmed")) f.boolean("confirmed") ?: false else false
        fun task() = f.string("task")?.let { IdKinds.TASK.parse(it).valueOrNull() ?: null.also { d.error(DiagCode.ID_INVALID, "ожидался TaskId", "$.task") } }
        fun session() = f.string("session")?.let { IdKinds.SESSION.parse(it).valueOrNull() ?: null.also { d.error(DiagCode.ID_INVALID, "ожидался SessionId", "$.session") } }
        // Массив строк: нет поля и не обязателен — пусто; не строки — ошибка с местом.
        fun strings(k: String, required: Boolean): List<String>? {
            if (!required && !f.has(k)) return emptyList()
            val a = f.array(k) ?: return null
            return a.items.mapIndexedNotNull { i, v -> (v as? JsonString)?.value ?: null.also { d.error(DiagCode.VALUE_INVALID, "ожидалась строка", "$.$k[$i]") } }
        }
        fun taskIds(k: String, required: Boolean): Set<com.dpsmpx.dpai.core.ids.TaskId>? = strings(k, required)?.mapNotNull { s ->
            IdKinds.TASK.parse(s).valueOrNull() ?: null.also { d.error(DiagCode.ID_INVALID, "ожидался TaskId", "$.$k") }
        }?.toSet()
        // Роли ревью (D-73): имена ролей; неизвестная — ошибка с местом, а не пропуск.
        fun reviews(required: Boolean): Set<ReviewRole>? = strings("reviews", required)?.let { names ->
            val roles = names.mapIndexedNotNull { i, n -> ReviewRole.entries.firstOrNull { it.name == n } ?: null.also { d.error(DiagCode.VALUE_INVALID, "неизвестная роль ревью: $n", "$.reviews[$i]") } }
            if (roles.size == names.size) roles.toSet() else null
        }
        fun <E : Enum<E>> enum(k: String, values: Array<E>, required: Boolean = true): E? =
            (if (required) f.string(k) else f.optString(k))?.let { v -> values.firstOrNull { it.name == v } ?: null.also { d.error(DiagCode.VALUE_INVALID, "неизвестное значение", "$.$k") } }
        val c: Command? = when (name) {
            "request.answer" -> f.string("uri")?.let { Command.AnswerRequest(it, f.optString("text"), by, f.optString("channel") ?: "cli") }
            "request.probe" -> enum("kind", RequestKind.entries.toTypedArray())?.let { Command.Probe(it, f.optLong("ttlMinutes")?.minutes, key) }
            "task.add" -> {
                val title = f.string("title")
                val objective = f.string("objective")
                val priority = enum("priority", Priority.entries.toTypedArray(), required = false) ?: Priority.NORMAL
                val cls = enum("taskClass", TaskClass.entries.toTypedArray(), required = false) ?: TaskClass.NORMAL_ENGINEERING
                val reviews = reviews(required = false)
                fun executor(k: String): com.dpsmpx.dpai.core.ids.Executor? = f.optString(k)?.let { v ->
                    com.dpsmpx.dpai.core.ids.Executor.byKey(v) ?: null.also { d.error(DiagCode.VALUE_INVALID, "неизвестный исполнитель: $v", "$.$k") }
                }
                val executor = executor("executor") ?: com.dpsmpx.dpai.core.ids.Executor.CLAUDE
                val reviewExecutor = executor("reviewExecutor")
                val minimum = enum("minimumDifficulty", com.dpsmpx.dpai.tasks.TaskDifficulty.entries.toTypedArray(), required = false)
                    ?: com.dpsmpx.dpai.tasks.TaskDifficulty.TRIVIAL
                val routingFacts = f.optObj("routingFacts")?.let(com.dpsmpx.dpai.tasks.TaskFactsDraft::read)
                    ?: com.dpsmpx.dpai.tasks.TaskFactsDraft()
                val policy = reviews?.let { r ->
                    runCatching {
                        TaskPolicy(
                            taskClass = cls, model = f.optString("model"), effort = f.optString("effort"), maxBudgetUsdCents = f.optLong("budgetCents"), reviews = r,
                            executor = executor, reviewExecutor = reviewExecutor, minimumDifficulty = minimum, routingFacts = routingFacts,
                            routeApi = if (f.has("routeApi")) f.boolean("routeApi") == true else false,
                            apiRole = enum("apiRole", com.dpsmpx.dpai.accounts.ModelRole.entries.toTypedArray(), required = false)
                                ?: com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER,
                        )
                    }
                        .getOrElse { d.error(DiagCode.VALUE_INVALID, it.message ?: "политика недопустима", "$"); null }
                }
                val scope = strings("scope", required = false)?.toSet()
                val deps = taskIds("dependsOn", required = false)
                val earlier = f.optObj("earlierChatTokens")?.let(com.dpsmpx.dpai.core.measure.ChatTokens::read) ?: com.dpsmpx.dpai.core.measure.ChatTokens()
                if (title != null && objective != null && policy != null && scope != null && deps != null) Command.AddTask(title, objective, priority, policy, scope, deps, key, earlier) else null
            }
            "task.plan.add" -> {
                val project = f.string("project")?.let { IdKinds.PROJECT.parse(it).valueOrNull() }
                val parallel = f.has("parallel") && f.boolean("parallel") == true
                val base = (f.raw("base") as? JsonObject)?.takeIf { (it["command"] as? JsonString)?.value == "task.add" }?.let {
                    decode(it, by).valueOrNull()?.command as? Command.AddTask
                }
                val items = f.array("steps")?.items.orEmpty()
                val steps = if (items.size in 2..TaskPlan.MAX_STEPS) items.mapIndexedNotNull { i, value ->
                    val obj = value as? JsonObject ?: return@mapIndexedNotNull null
                    val fields = JsonFields(obj, "$.steps[$i]", d)
                    val slug = fields.string("code")
                    val title = fields.string("title")
                    val scope = fields.array("scope")?.items?.map { (it as? JsonString)?.value }
                    val after = fields.array("after")?.items?.map { (it as? JsonString)?.value }
                    fields.finish()
                    if (slug == null || title == null || scope == null || after == null || scope.any { it == null } || after.any { it == null }) null
                    else TaskPlan.Step(slug, title, scope.filterNotNull().toSet(), after.filterNotNull().toSet())
                } else emptyList()
                if (project == null || base == null || key == null || steps.size != items.size || steps.isEmpty()) {
                    d.error(DiagCode.VALUE_INVALID, "план задач неполон", "$")
                    null
                } else Command.AddTaskPlan(project, base, steps, key, parallel)
            }
            "task.scope" -> task()?.let { t -> strings("scope", required = true)?.let { Command.SetScope(t, it.toSet(), key) } }
            "task.dependencies" -> task()?.let { t -> taskIds("dependsOn", required = true)?.let { Command.SetDependencies(t, it, key) } }
            "task.priority" -> task()?.let { t -> enum("priority", Priority.entries.toTypedArray())?.let { Command.SetPriority(t, it, key) } }
            "task.policy" -> task()?.let { t ->
                val cls = enum("taskClass", TaskClass.entries.toTypedArray())
                // Нет поля — роли как были; есть — ровно эти, пустой список снимает все. Неверная роль — ошибка в `d`.
                val reviews = if (f.has("reviews")) reviews(required = true) else null
                cls?.let { Command.SetPolicy(t, it, f.optString("model"), f.optString("effort"), f.optLong("budgetCents"), reviews, key,
                    minimumDifficulty = enum("minimumDifficulty", com.dpsmpx.dpai.tasks.TaskDifficulty.entries.toTypedArray(), required = false),
                    routingFacts = f.optObj("routingFacts")?.let(com.dpsmpx.dpai.tasks.TaskFactsDraft::read),
                    apiRole = enum("apiRole", com.dpsmpx.dpai.accounts.ModelRole.entries.toTypedArray(), required = false)) }
            }
            "task.hold" -> task()?.let { Command.Hold(it, key) }
            "task.resume" -> task()?.let { Command.Resume(it, key) }
            "task.cancel" -> task()?.let { Command.Cancel(it, key) }
            "task.retry" -> task()?.let { Command.Retry(it, f.optString("text"), key) }
            "task.verify" -> task()?.let { Command.Verify(it, key) }
            "task.waive" -> task()?.let { t -> f.string("reason")?.let { Command.Waive(t, it, by, key) } }
            "session.stop" -> session()?.let { Command.StopSession(it, key) }
            "task.run-first" -> task()?.let { Command.RunFirst(it, key) }
            "session.reassign" -> session()?.let { Command.Reassign(it, key) }
            "session.send", "session.fresh" -> session()?.let {
                val binding = if (f.has("fileBinding")) f.obj("fileBinding")?.let { com.dpsmpx.dpai.contexts.CliFileBinding.read(it) } else null
                Command.SendToSession(it, f.optString("text"), f.optString("model"), f.optString("effort"), name == "session.fresh", key, f.optBoolean("afterCurrent"), binding)
            }
            "session.answer-poll" -> session()?.let { id ->
                val poll = f.string("poll")?.let { IdKinds.OPERATION.parse(it).valueOrNull() }
                val option = f.optLong("option")
                val text = f.optString("text")
                if (poll != null && (option == null || option in 0L..5L)) Command.AnswerChatPoll(id, poll, option?.toInt(), text, key)
                else null
            }
            "session.withdraw-queued" -> session()?.let { id ->
                f.string("revision")?.let { revision -> f.int("index")?.let { index -> Command.WithdrawQueuedMessage(id, revision, index, key) } }
            }
            "session.acknowledge-queue-recovery" -> session()?.let { id ->
                f.string("revision")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }?.let { Command.AcknowledgeQueueRecovery(id, it, key) }
            }
            "subscription.near-percent" -> f.string("subscription")?.let { IdKinds.SUBSCRIPTION.parse(it).valueOrNull() }
                ?.let { s -> f.int("percent")?.let { Command.SetNearPercent(s, it, key) } }
            "task.move" -> task()?.let { t -> f.string("target")?.let { IdKinds.TARGET.parse(it).valueOrNull() }?.let { Command.MoveTask(t, it, key) } }
            "subscription.rotation" -> f.string("subscription")?.let { IdKinds.SUBSCRIPTION.parse(it).valueOrNull() }
                ?.let { s -> f.boolean("allowed")?.let { Command.SetRotation(s, it, key) } }
            "target.enabled" -> f.string("target")?.let { IdKinds.TARGET.parse(it).valueOrNull() }?.let { t -> f.boolean("enabled")?.let { Command.SetTargetEnabled(t, it, key) } }
            "slot.enabled" -> f.string("slot")?.let { IdKinds.ACCOUNT.parse(it).valueOrNull() }?.let { s -> f.boolean("enabled")?.let { Command.SetSlotEnabled(s, it, key) } }
            "control.session-limit" -> Command.SetSessionLimit(f.optLong("limit")?.toInt(), key)
            "control.executor-switch" -> f.boolean("auto")?.let { Command.SetExecutorSwitch(it, key) }
            "task.executor" -> task()?.let { t ->
                f.string("executor")?.let { name ->
                    com.dpsmpx.dpai.core.ids.Executor.byKey(name)?.let { Command.SetExecutor(t, it, key) }
                        ?: null.also { d.error(DiagCode.VALUE_INVALID, "неизвестный исполнитель: $name", "$.executor") }
                }
            }
            "task.archive" -> task()?.let { t -> f.boolean("archived")?.let { Command.Archive(t, it, key) } }
            "tasks.archive-done" -> Command.ArchiveFinished(key)
            else -> null.also { d.error(DiagCode.UNSUPPORTED, "неизвестная команда: $name", "$.command") }
        }
        f.finish()
        if (d.hasErrors || c == null) return Outcome.Failure(d.all.ifEmpty { listOf(Diagnostic.error(DiagCode.FIELD_MISSING, "команда «$name» неполна", "$")) })
        return Outcome.success(Parsed(c, confirmed))
    }

    /** Итог команды в JSON: операция, статус, значение строкой, диагностика. */
    fun result(r: OperationResult<*>): JsonObject = JsonObject(
        linkedMapOf<String, JsonValue>(
            "operation" to JsonString(r.operation), "operationId" to JsonString(r.operationId.value), "status" to JsonString(r.status.name),
        ).apply {
            r.value?.let { v -> put("value", JsonString((v as? TypedId)?.value ?: v.toString())) }
            put("diagnostics", diagnostics(r.diagnostics))
        },
    )

    fun diagnostics(ds: List<Diagnostic>): JsonArray = JsonArray(
        ds.map { d ->
            JsonObject(
                linkedMapOf<String, JsonValue>("code" to JsonString(d.code.name), "severity" to JsonString(d.severity.name), "message" to JsonString(d.message)).apply {
                    d.subject?.let { put("subject", JsonString(it)) }
                },
            )
        },
    )
}

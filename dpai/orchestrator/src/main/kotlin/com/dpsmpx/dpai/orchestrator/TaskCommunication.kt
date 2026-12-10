package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.AgentEvidence
import com.dpsmpx.dpai.contexts.AgentEvidenceKind
import com.dpsmpx.dpai.contexts.AgentMessage
import com.dpsmpx.dpai.contexts.AgentMessageStatus
import com.dpsmpx.dpai.contexts.AgentMessageType
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.events.EventEnvelope
import com.dpsmpx.dpai.core.events.EventType
import com.dpsmpx.dpai.core.events.StreamRef
import com.dpsmpx.dpai.core.ids.EventId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.notifications.RequestEvent
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpai.orchestrator.requests.UserRequestsProjection
import com.dpsmpx.dpai.orchestrator.tasks.TaskPlanRecord
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.storage.journal.EventJournal
import com.dpsmpx.dpai.storage.journal.JournalSegmentUnreadable
import java.io.IOException

private const val ORCHESTRATOR = "orchestrator"
private const val OWNER = "owner"
private const val NEXT = "role:NEXT"

/** Протокол поверх основного журнала. Старые события остаются доступными без миграции. */
internal class TaskCommunication(private val project: ProjectId, private val journal: EventJournal) {
    // Граница не выше события создания. Все связанные сессии и запросы появляются после него.
    private val starts = object : LinkedHashMap<TaskId, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TaskId, Long>?) = size > 1_024
    }

    fun rememberStart(task: TaskId, position: Long) = synchronized(starts) { starts[task] = position }

    fun page(task: TaskId, sessions: List<SessionRecord>, requests: List<UserRequest>, before: Long? = null,
        limit: Int = 40, usefulOnly: Boolean = false, onlyRequest: String? = null, evidence: String? = null,
        sameRequest: Triple<AgentMessageType, String, JsonObject>? = null): Outcome<List<AgentMessage>> {
        require(limit in 1..100)
        val start = synchronized(starts) { starts[task] }
        if (start != null && before != null && before <= start) return Outcome.success(emptyList())
        val sessionById = sessions.filter { it.task == task }.associateBy { it.id.value }
        val requestById = requests.filter { it.task == task }.associateBy { it.id.value }
        val taskStream = StreamRef.of(task)
        val messages = ArrayDeque<AgentMessage>()
        val proposals = HashMap<String, Pair<EventId, JsonObject>>()
        val detailedReports = LinkedHashSet<String>()
        val detailedCommits = LinkedHashSet<String>()
        val pendingDelivery = HashMap<String, Pair<EventId, AgentMessageFields>>()
        var creation = start
        return try {
            journal.forEachRecord(start ?: 1L) { record ->
                if (before != null && record.position >= before) return@forEachRecord false
                val event = record.event
                if (creation == null && when (event.type) {
                    EventType.TASK_CREATED -> event.stream == taskStream
                    EventType.TASK_PLAN_CREATED -> TaskPlanRecord.creates(event, task)
                    else -> false
                }) {
                    creation = record.position
                }
                val session = sessionById[event.stream.id]
                val request = requestById[event.stream.id]
                if (event.stream == taskStream || session != null || request != null) {
                    val fields = if (event.type == EventType.SESSION_TURN_FINISHED && session != null) {
                        val prepared = pendingDelivery[session.id.value]
                        if (prepared != null && prepared.second.data["turn"] == event.payload["turn"]) {
                            pendingDelivery.remove(session.id.value)
                            val (id, original) = prepared
                            val completed = event.payload.text("status") == "COMPLETED"
                            original.copy(status = if (completed) AgentMessageStatus.COMPLETED else AgentMessageStatus.INCOMPLETE,
                                sender = session.id.value, recipient = ORCHESTRATOR,
                                evidence = original.evidence + AgentEvidence(AgentEvidenceKind.JOURNAL, id.value))
                        } else null
                    } else fieldsOf(event, session, request, request?.id?.value?.let(proposals::get))
                    if (fields?.type == AgentMessageType.DELIVERY && fields.status == AgentMessageStatus.QUEUED &&
                        sessionById[fields.recipient]?.apiModel == null && fields.recipient in sessionById)
                        pendingDelivery[fields.recipient] = event.id to fields
                    if (session != null && event.type == EventType.SESSION_STATE_CHANGED &&
                        event.payload.text("to") in setOf("CANCELLED", "FAILED")) pendingDelivery.remove(session.id.value)
                    if (fields?.type == AgentMessageType.DECISION_REQUEST && event.type == EventType.TASK_COMMUNICATION_RECORDED)
                        fields.data.text("request")?.let { proposals[it] = event.id to fields.data }
                    if (event.type in setOf(EventType.USER_REQUEST_ANSWERED, EventType.USER_REQUEST_FAILED,
                            EventType.USER_REQUEST_EXPIRED, EventType.USER_REQUEST_CANCELLED))
                        request?.id?.value?.let(proposals::remove)
                    val report = fields?.takeIf { it.type == AgentMessageType.TEST_RESULT }?.data?.text("reportHash")?.removePrefix("sha256:")
                    if (report != null && event.type == EventType.TASK_COMMUNICATION_RECORDED) {
                        detailedReports.add(report)
                        if (detailedReports.size > 40) detailedReports.remove(detailedReports.first())
                    }
                    val commit = fields?.takeIf { it.type == AgentMessageType.IMPLEMENTATION_RESULT }?.data?.text("commit")
                    if (commit != null && event.type == EventType.TASK_COMMUNICATION_RECORDED) {
                        detailedCommits.add(commit)
                        if (detailedCommits.size > 40) detailedCommits.remove(detailedCommits.first())
                    }
                    val summary = event.type == EventType.TASK_VERIFICATION_RECORDED && report in detailedReports ||
                        event.type == EventType.GIT_COMMIT_CREATED && commit in detailedCommits
                    if (fields != null && !summary && (!usefulOnly || fields.type in HANDOFF_TYPES) &&
                        (evidence == null || evidence == event.id.value || fields.evidence.any { it.reference == evidence }) &&
                        (sameRequest == null || fields.type == sameRequest.first &&
                            fields.sender == sameRequest.second && fields.data == sameRequest.third) &&
                        (onlyRequest == null || fields.type == AgentMessageType.DECISION_REQUEST && fields.data.text("request") == onlyRequest)) {
                        if (messages.size == limit) messages.removeFirst()
                        messages.addLast(AgentMessage(event.id, project, task, fields.sender, fields.recipient, record.position,
                            AgentMessage.correlationFor(task), event.occurredAt, fields.type, fields.status, fields.origin, fields.data,
                            (fields.evidence + AgentEvidence(AgentEvidenceKind.JOURNAL, event.id.value)).distinct()))
                    }
                }
                true
            }
            if (start == null) creation?.let { rememberStart(task, it) }
            Outcome.success(messages.toList())
        } catch (_: JournalSegmentUnreadable) {
            Outcome.failure(DiagCode.JOURNAL_CORRUPTED, "история сообщений задачи повреждена")
        } catch (_: IOException) {
            Outcome.failure(DiagCode.STORAGE_IO_FAILED, "журнал сообщений задачи временно недоступен")
        } catch (_: IllegalArgumentException) {
            Outcome.failure(DiagCode.STORAGE_CORRUPTED, "сообщение задачи не соответствует формату")
        } catch (_: ClassCastException) {
            Outcome.failure(DiagCode.STORAGE_CORRUPTED, "сообщение задачи не соответствует формату")
        } catch (_: IllegalStateException) {
            Outcome.failure(DiagCode.STORAGE_CORRUPTED, "сообщение задачи не соответствует формату")
        }
    }

    /** Отдаёт целые сообщения в пределах бюджета и адресата. */
    fun packet(task: TaskId, messages: List<AgentMessage>, contextLimit: Int, role: String = NEXT,
        profile: ContextProfile? = null): List<AgentMessage> {
        val selected = ArrayDeque<AgentMessage>()
        // Скобки массива тоже занимают бюджет; запятая нужна после первого элемента.
        var remaining = minOf(contextLimit, profile?.maxChars ?: contextLimit).coerceAtLeast(0) - 2
        val seen = HashSet<EventId>()
        for (message in messages.sortedByDescending { it.revision }) {
            if (selected.size == 10) break
            if (message.project != project || message.task != task || message.recipient !in setOf(role, NEXT)) continue
            if (profile?.restricted == true) {
                val files = message.data["files"]
                if (message.origin == Origin.MODEL || files != null && (files !is JsonArray ||
                        files.items.any { path -> path !is JsonString || !profile.allowed(path.value) })) continue
            }
            if (!seen.add(message.id)) continue
            val size = CanonicalJson.write(message.json()).length + if (selected.isEmpty()) 0 else 1
            if (size > remaining) continue
            selected.addFirst(message)
            remaining -= size
        }
        return selected.toList()
    }

    private fun fieldsOf(e: EventEnvelope, s: SessionRecord?, r: UserRequest?, proposal: Pair<EventId, JsonObject>?): AgentMessageFields? {
        val p = e.payload
        val session = s?.id?.value
        return when (e.type) {
            EventType.TASK_COMMUNICATION_RECORDED -> AgentMessageFields.read(p)
            EventType.SESSION_CREATED -> {
                if (s == null) return null
                val type = if (s.review == null) AgentMessageType.TASK_ASSIGNED else AgentMessageType.REVIEW_REQUEST
                val data = JsonObject(p.fields.filterKeys { it in setOf("target", "review", "continues", "apiModel") })
                val role = when (s.review) { "SECURITY" -> "role:AUDITOR"; "CODE" -> "role:REVIEWER"; else -> "role:IMPLEMENTER" }
                AgentMessageFields(type, AgentMessageStatus.QUEUED, recipient = s.id.value,
                    data = JsonObject(data.fields + ("role" to JsonString(role.substringAfter(':')))))
            }
            EventType.SESSION_STATE_CHANGED -> {
                if (s == null || session == null) return null
                when (p.text("to")) {
                    "RUNNING" -> if (p.text("from") in setOf("STARTING", "RECOVERY_PENDING"))
                        AgentMessageFields(AgentMessageType.TASK_ACCEPTED, AgentMessageStatus.ACTIVE, sender = session,
                            recipient = ORCHESTRATOR, data = p.without("session")) else null
                    "BLOCKED", "FAILED", "RECOVERY_PENDING" ->
                        AgentMessageFields(AgentMessageType.BLOCKER, AgentMessageStatus.BLOCKED, sender = session,
                            data = p.without("session"))
                    else -> null
                }
            }
            EventType.TASK_STATE_CHANGED -> when (p.text("to")) {
                "DONE" -> AgentMessageFields(AgentMessageType.TASK_COMPLETED, AgentMessageStatus.COMPLETED, data = p.without("task"))
                "FAILED", "CANCELLED" -> AgentMessageFields(AgentMessageType.TASK_FAILED, AgentMessageStatus.FAILED, data = p.without("task"))
                "BLOCKED" -> AgentMessageFields(AgentMessageType.BLOCKER, AgentMessageStatus.BLOCKED, data = p.without("task"))
                else -> null
            }
            EventType.GIT_COMMIT_CREATED -> AgentMessageFields(AgentMessageType.IMPLEMENTATION_RESULT, AgentMessageStatus.REPORTED,
                data = p.without("task"), evidence = listOfNotNull(ref(AgentEvidenceKind.COMMIT, p.text("commit"))))
            EventType.TASK_VERIFICATION_RECORDED -> AgentMessageFields(AgentMessageType.TEST_RESULT, verdict(p.text("verdict")),
                data = p.without("task"), evidence = listOfNotNull(ref(AgentEvidenceKind.VERIFICATION, p.text("reportHash"))))
            EventType.TASK_REVIEW_RECORDED -> {
                val list = (p["findings"] as? JsonArray)?.items.orEmpty()
                AgentMessageFields(AgentMessageType.REVIEW_RESULT, verdict(p.text("verdict")),
                    sender = p.text("session")?.takeIf { IdKinds.SESSION.parse(it).isSuccess } ?: ORCHESTRATOR,
                    origin = if (p.text("by") == null) Origin.MODEL else Origin.USER,
                    data = JsonObject(p.without("task").fields + mapOf("findings" to JsonArray(list.take(6)),
                        "reportedFindings" to JsonNumber.of(list.size))))
            }
            EventType.USER_REQUEST_CREATED -> if (r != null && r.purpose != "task.architecture")
                AgentMessageFields(AgentMessageType.DECISION_REQUEST, AgentMessageStatus.QUEUED, recipient = OWNER,
                    data = JsonObject.of("request" to JsonString(r.id.value), "purpose" to JsonString(r.purpose),
                        "question" to JsonString(r.title), "options" to JsonArray(r.options.map { JsonString(it.label) }))) else null
            EventType.USER_REQUEST_ANSWERED -> {
                val answer = (UserRequestsProjection.decode(e.type, e.occurredAt, p)?.valueOrNull() as? RequestEvent.Answered)?.answer ?: return null
                val option = r?.options?.firstOrNull { it.id == answer.option } ?: return null
                if (option.role.name == "NEUTRAL") return null
                val rejected = option.role.name == "REJECT"
                AgentMessageFields(if (rejected) AgentMessageType.DECISION_REJECTED else AgentMessageType.DECISION_APPROVED,
                    if (rejected) AgentMessageStatus.REJECTED else AgentMessageStatus.APPROVED, sender = OWNER, origin = Origin.USER,
                    data = JsonObject((proposal?.second?.fields ?: emptyMap()) + mapOf(
                        "request" to JsonString(r.id.value), "question" to JsonString(r.title),
                        "purpose" to JsonString(r.purpose), "selected" to JsonString(option.label),
                        "by" to JsonString(clean(answer.by, 120)))),
                    evidence = listOfNotNull(ref(AgentEvidenceKind.JOURNAL, proposal?.first?.value),
                        ref(AgentEvidenceKind.COMMIT, proposal?.second?.text("baseCommit"))))
            }
            EventType.USER_REQUEST_EXPIRED, EventType.USER_REQUEST_FAILED -> r?.let {
                AgentMessageFields(AgentMessageType.BLOCKER, AgentMessageStatus.BLOCKED,
                    data = JsonObject.of("request" to JsonString(it.id.value), "reason" to JsonString(e.type.name)))
            }
            else -> null
        }
    }

    companion object {
        private val HANDOFF_TYPES = setOf(AgentMessageType.IMPLEMENTATION_RESULT, AgentMessageType.TEST_RESULT,
            AgentMessageType.REVIEW_RESULT, AgentMessageType.DECISION_APPROVED, AgentMessageType.DECISION_REJECTED,
            AgentMessageType.BLOCKER)
        fun clean(value: String, limit: Int): String =
            Redactor.STRICT.redact(value).trim().take(limit).map { if (it.isISOControl() && it !in "\r\n\t") ' ' else it }.joinToString("")

        fun verdict(value: String?): AgentMessageStatus = when (value) {
            "PASSED" -> AgentMessageStatus.PASSED
            "FAILED" -> AgentMessageStatus.FAILED
            "BLOCKED" -> AgentMessageStatus.BLOCKED
            else -> AgentMessageStatus.INCOMPLETE
        }

        fun ref(kind: AgentEvidenceKind, value: String?): AgentEvidence? =
            value?.let { runCatching { AgentEvidence(kind, it.removePrefix("sha256:")) }.getOrNull() }
    }
}

internal data class AgentMessageFields(
    val type: AgentMessageType,
    val status: AgentMessageStatus,
    val sender: String = ORCHESTRATOR,
    val recipient: String = NEXT,
    val origin: Origin = Origin.ORCHESTRATOR,
    val data: JsonObject = JsonObject(emptyMap()),
    val evidence: List<AgentEvidence> = emptyList(),
) {
    fun json() = JsonObject.of("version" to JsonNumber.of(1), "type" to JsonString(type.name), "status" to JsonString(status.name),
        "sender" to JsonString(sender), "recipient" to JsonString(recipient), "origin" to JsonString(origin.name),
        "data" to data, "evidence" to JsonArray(evidence.map(AgentEvidence::json)))

    companion object {
        fun read(p: JsonObject): AgentMessageFields {
            require(p.fields.keys == setOf("version", "type", "status", "sender", "recipient", "origin", "data", "evidence"))
            require(p["version"] == JsonNumber.of(1))
            fun required(key: String) = requireNotNull(p.text(key))
            val refs = (p["evidence"] as JsonArray).items
            require(refs.size < 16)
            return AgentMessageFields(AgentMessageType.valueOf(required("type")), AgentMessageStatus.valueOf(required("status")),
                required("sender"), required("recipient"), Origin.valueOf(required("origin")), p["data"] as JsonObject,
                refs.map { raw ->
                    val ref = raw as JsonObject
                    require(ref.fields.keys == setOf("kind", "reference"))
                    AgentEvidence(AgentEvidenceKind.valueOf(requireNotNull(ref.text("kind"))), requireNotNull(ref.text("reference")))
                })
        }
    }
}

internal fun JsonObject.text(name: String): String? = (this[name] as? JsonString)?.value

private fun JsonObject.without(name: String): JsonObject = JsonObject(fields.filterKeys { it != name })

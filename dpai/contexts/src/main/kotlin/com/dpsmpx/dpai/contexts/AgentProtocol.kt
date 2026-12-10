package com.dpsmpx.dpai.contexts

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.CorrelationId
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
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.security.Origin
import com.dpsmpx.dpai.security.Sensitivity

enum class AgentMessageType {
    TASK_ASSIGNED, TASK_ACCEPTED, CONTEXT_REQUEST, IMPLEMENTATION_RESULT, REVIEW_REQUEST, REVIEW_RESULT, TEST_RESULT,
    BLOCKER, DECISION_REQUEST, DECISION_APPROVED, DECISION_REJECTED, TASK_COMPLETED, TASK_FAILED, DELIVERY,
}

enum class AgentMessageStatus { QUEUED, ACTIVE, REPORTED, PASSED, FAILED, BLOCKED, INCOMPLETE, APPROVED, REJECTED, COMPLETED }

enum class AgentEvidenceKind { JOURNAL, COMMIT, VERIFICATION, HANDOFF, CONTEXT }

data class AgentEvidence(val kind: AgentEvidenceKind, val reference: String) {
    init {
        require(when (kind) {
            AgentEvidenceKind.JOURNAL -> IdKinds.EVENT.parse(reference).isSuccess
            AgentEvidenceKind.COMMIT -> reference.length in setOf(40, 64) && HEX.matches(reference)
            else -> reference.length == 64 && HEX.matches(reference)
        })
    }

    fun json() = JsonObject.of("kind" to JsonString(kind.name), "reference" to JsonString(reference))

    companion object {
        private val HEX = Regex("[0-9a-f]+")
    }
}

/** Самодостаточный конверт из журнала. Revision — позиция состояния в контуре проекта. */
data class AgentMessage(
    val id: EventId,
    val project: ProjectId,
    val task: TaskId,
    val sender: String,
    val recipient: String,
    val revision: Long,
    val correlation: CorrelationId,
    val at: Timestamp,
    val type: AgentMessageType,
    val status: AgentMessageStatus,
    val origin: Origin,
    val data: JsonObject,
    val evidence: List<AgentEvidence>,
) {
    init {
        require(revision > 0 && correlation == correlationFor(task))
        require(validEndpoint(sender) && validEndpoint(recipient))
        require(origin in setOf(Origin.USER, Origin.MODEL, Origin.ORCHESTRATOR))
        require(evidence.size <= 16 && evidence.distinct().size == evidence.size)
        require(CanonicalJson.write(data).length <= MAX_DATA)
        require(type != AgentMessageType.CONTEXT_REQUEST || origin == Origin.MODEL)
        require(type != AgentMessageType.DECISION_APPROVED && type != AgentMessageType.DECISION_REJECTED || origin == Origin.USER)
        require(validData())
    }

    private fun validData(): Boolean {
        fun text(key: String) = (data[key] as? JsonString)?.value
        fun requestId() = text("request")?.let { IdKinds.REQUEST.parse(it).isSuccess } == true
        return when (type) {
            AgentMessageType.TASK_ASSIGNED, AgentMessageType.REVIEW_REQUEST -> text("role") in ROLES
            AgentMessageType.TASK_ACCEPTED -> text("to") == "RUNNING"
            AgentMessageType.CONTEXT_REQUEST -> !text("reason").isNullOrBlank() && data["messages"] is JsonArray
            AgentMessageType.IMPLEMENTATION_RESULT -> data.fields.keys.any { it in RESULT_FIELDS }
            AgentMessageType.REVIEW_RESULT -> text("role") in setOf("CODE", "SECURITY")
            AgentMessageType.TEST_RESULT -> text("verdict") in setOf("PASSED", "FAILED", "INCOMPLETE", "WAIVED")
            AgentMessageType.BLOCKER -> data.fields.isNotEmpty()
            AgentMessageType.DECISION_REQUEST -> requestId() && data["options"] is JsonArray
            AgentMessageType.DECISION_APPROVED, AgentMessageType.DECISION_REJECTED -> requestId() && !text("selected").isNullOrBlank()
            AgentMessageType.TASK_COMPLETED -> text("to") == "DONE"
            AgentMessageType.TASK_FAILED -> text("to") in setOf("FAILED", "CANCELLED")
            AgentMessageType.DELIVERY -> ((data["turn"] as? JsonNumber)?.toLongExact() ?: 0) > 0 && evidence.isNotEmpty()
        }
    }

    fun json() = JsonObject.of(
        "format" to JsonString(FORMAT), "version" to JsonNumber.of(1), "id" to JsonString(id.value),
        "project" to JsonString(project.value), "task" to JsonString(task.value), "sender" to JsonString(sender),
        "recipient" to JsonString(recipient), "revision" to JsonNumber.of(revision), "correlation" to JsonString(correlation.value),
        "at" to JsonNumber.of(at.epochMillis), "type" to JsonString(type.name), "status" to JsonString(status.name),
        "origin" to JsonString(origin.name), "data" to data, "evidence" to JsonArray(evidence.map(AgentEvidence::json)),
    )

    companion object {
        const val FORMAT = "dpai.agent-message"
        const val MAX_DATA = 24_000
        private val FIELDS = setOf("format", "version", "id", "project", "task", "sender", "recipient", "revision",
            "correlation", "at", "type", "status", "origin", "data", "evidence")
        private val ROLES = setOf("IMPLEMENTER", "ARCHITECT", "DEBUGGER", "RESEARCHER", "COORDINATOR", "REVIEWER", "AUDITOR", "NEXT")
        private val RESULT_FIELDS = setOf("commit", "summary", "requirements", "remaining", "decisions", "reason")

        fun correlationFor(task: TaskId): CorrelationId =
            requireNotNull(IdKinds.CORRELATION.parse("cor_" + task.value.substringAfter('_')).valueOrNull())

        private fun validEndpoint(value: String): Boolean =
            value in setOf("orchestrator", "owner") ||
                value.startsWith("role:") && value.substringAfter(':') in ROLES || IdKinds.SESSION.parse(value).isSuccess

        fun read(value: JsonValue): Outcome<AgentMessage> = try {
            val o = value as JsonObject
            require(o.fields.keys == FIELDS && o["format"] == JsonString(FORMAT) && o["version"] == JsonNumber.of(1))
            fun text(name: String) = (o[name] as JsonString).value
            fun number(name: String) = requireNotNull((o[name] as JsonNumber).toLongExact())
            val items = (o["evidence"] as JsonArray).items
            require(items.size <= 16)
            val evidence = items.map {
                val e = it as JsonObject
                require(e.fields.keys == setOf("kind", "reference"))
                AgentEvidence(AgentEvidenceKind.valueOf((e["kind"] as JsonString).value), (e["reference"] as JsonString).value)
            }
            Outcome.success(AgentMessage(requireNotNull(IdKinds.EVENT.parse(text("id")).valueOrNull()),
                requireNotNull(IdKinds.PROJECT.parse(text("project")).valueOrNull()),
                requireNotNull(IdKinds.TASK.parse(text("task")).valueOrNull()), text("sender"), text("recipient"), number("revision"),
                requireNotNull(IdKinds.CORRELATION.parse(text("correlation")).valueOrNull()), Timestamp(number("at")),
                AgentMessageType.valueOf(text("type")), AgentMessageStatus.valueOf(text("status")),
                Origin.valueOf(text("origin")), o["data"] as JsonObject, evidence))
        } catch (_: RuntimeException) {
            Outcome.failure(DiagCode.VALUE_INVALID, "неверный конверт dpai.agent-message")
        }
    }
}

/** Данные прошлых исполнителей проходят обычную границу источников промпта (T3). */
fun agentMessageSource(project: ProjectId, messages: List<AgentMessage>): ContextSource? {
    if (messages.isEmpty() || messages.any { it.project != project || it.task != messages.first().task } ||
        messages.map { it.id }.distinct().size != messages.size ||
        messages.zipWithNext().any { (a, b) -> a.revision >= b.revision }) return null
    return ContextSource("task:communication", SourceLevel.HANDOFF, project, Sensitivity.INTERNAL, Origin.MODEL,
        CanonicalJson.write(JsonArray(messages.map(AgentMessage::json))))
}

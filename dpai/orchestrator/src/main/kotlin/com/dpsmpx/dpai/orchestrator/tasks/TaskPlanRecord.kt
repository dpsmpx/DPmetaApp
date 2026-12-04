package com.dpsmpx.dpai.orchestrator.tasks

import com.dpsmpx.dpai.core.events.EventEnvelope
import com.dpsmpx.dpai.core.events.EventType
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.orchestrator.commands.OperationRecord
import com.dpsmpx.dpai.orchestrator.commands.OperationsProjection
import com.dpsmpx.dpai.tasks.TaskCodec
import com.dpsmpx.dpai.tasks.TaskEvent

/** План пишется одной записью. После обрыва восстанавливаются весь граф и ключ повтора. */
internal object TaskPlanRecord {
    fun payload(operation: OperationRecord, events: List<TaskEvent>): JsonObject = JsonObject.of(
        "operation" to OperationsProjection.payload(operation),
        "events" to JsonArray(events.map {
            JsonObject.of("kind" to JsonString(TaskCodec.type(it).name), "payload" to TaskCodec.payload(it))
        }),
    )

    fun creates(envelope: EventEnvelope, task: TaskId): Boolean = (envelope.payload["events"] as? JsonArray)?.items.orEmpty().any { value ->
        val event = value as? JsonObject ?: return@any false
        event["kind"] == JsonString(EventType.TASK_CREATED.name) &&
            (event["payload"] as? JsonObject)?.get("task") == JsonString(task.value)
    }

    fun events(envelope: EventEnvelope): List<TaskEvent> {
        val array = checkNotNull(envelope.payload["events"] as? JsonArray) { "нет событий плана №${envelope.sequence}" }
        return array.items.map { value ->
            val event = value as JsonObject
            val type = EventType.valueOf((event["kind"] as JsonString).value)
            val payload = event["payload"] as JsonObject
            checkNotNull(TaskCodec.decode(type, envelope.occurredAt, payload)?.valueOrNull()) {
                "событие плана №${envelope.sequence} не читается"
            }
        }
    }
}

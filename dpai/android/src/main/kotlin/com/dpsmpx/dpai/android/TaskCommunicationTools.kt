package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.contexts.ArchitectureDecision
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.orchestrator.Orchestrator
import com.dpsmpx.dpai.providers.ToolCall
import com.dpsmpx.dpai.providers.ToolSpec

/** Тот же брокер, что у файлов задачи. Инструменты принимают только данные текущей сессии. */
internal object TaskCommunicationTools {
    private val TEXT = JsonObject.of("type" to JsonString("string"))
    private val TEXTS = JsonObject.of("type" to JsonString("array"), "items" to TEXT)

    val specs = listOf(
        spec("request_task_context", "Запросить журнал задачи или одно доказательство по точной ссылке",
            mapOf("reason" to TEXT, "evidence" to TEXT), listOf("reason")),
        spec("propose_architecture_decision", "Сохранить архитектурное предложение и спросить владельца",
            mapOf("problem" to TEXT, "options" to TEXTS, "rationale" to TEXT, "consequences" to TEXT),
            listOf("problem", "options", "rationale", "consequences")),
        spec("report_task_result", "Передать заявления о выполненных требованиях, оставшихся проблемах и решениях для проверки",
            mapOf("requirements" to TEXTS, "remaining" to TEXTS, "decisions" to TEXTS),
            listOf("requirements", "remaining", "decisions")),
    )

    fun run(orchestrator: Orchestrator, session: SessionId, call: ToolCall): Outcome<String> {
        val input = call.input
        fun text(key: String) = (input[key] as? JsonString)?.value
        fun texts(key: String): List<String>? {
            val values = (input[key] as? JsonArray)?.items ?: return null
            if (values.size > 12) return null
            return values.map { (it as? JsonString)?.value ?: return null }
        }
        fun invalid(): Outcome<String> = Outcome.failure(DiagCode.VALUE_INVALID, "неверные поля сообщения задачи")
        return when (call.name) {
            "request_task_context" -> {
                if (!setOf("reason", "evidence").containsAll(input.fields.keys) || input["evidence"] != null && text("evidence") == null)
                    return invalid()
                orchestrator.requestAgentContext(session, text("reason") ?: return invalid(), text("evidence")).map(CanonicalJson::write)
            }
            "propose_architecture_decision" -> {
                if (input.fields.keys != setOf("problem", "options", "rationale", "consequences")) return invalid()
                val draft = ArchitectureDecision.create(text("problem") ?: return invalid(), texts("options") ?: return invalid(),
                    text("rationale") ?: return invalid(), text("consequences") ?: return invalid())
                when (draft) {
                    is Outcome.Failure -> draft
                    is Outcome.Success -> {
                        val task = orchestrator.sessions.sessions[session]?.task ?: return invalid()
                        orchestrator.proposeArchitectureDecision(task, draft.value, session).map { it.value }
                    }
                }
            }
            "report_task_result" -> {
                if (input.fields.keys != setOf("requirements", "remaining", "decisions")) return invalid()
                orchestrator.reportAgentResult(session, texts("requirements") ?: return invalid(),
                    texts("remaining") ?: return invalid(), texts("decisions") ?: return invalid()).map { "Сообщение записано" }
            }
            else -> invalid()
        }
    }

    private fun spec(name: String, description: String, properties: Map<String, JsonObject>, required: List<String>) =
        ToolSpec(name, description, JsonObject.of("type" to JsonString("object"), "properties" to JsonObject(properties),
            "required" to JsonArray(required.map(::JsonString))))
}

package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.storage.document.DocumentStore

/** Ревизия дерева, с которым начался ход. Лента чата и журнал хранятся в прежних форматах. */
internal object ChatArtifactBinding {
    private const val FORMAT = "dpai.chat-artifact-binding"
    private const val VERSION = 1

    private fun key(session: SessionId) = "artifact-${session.value.lowercase()}"

    fun write(store: DocumentStore, session: SessionId, revision: String) =
        store.write(key(session), JsonObject(linkedMapOf(*FormatHeader.write(FORMAT, VERSION), "revision" to JsonString(revision))))

    fun read(store: DocumentStore, session: SessionId): Outcome<String?> = store.read(key(session)).then { document ->
        if (document == null) return@then Outcome.success(null)
        val diagnostics = DiagnosticCollector()
        val fields = JsonFields(document.content, "$", diagnostics)
        FormatHeader.read(fields, FORMAT, VERSION..VERSION, diagnostics) ?: return@then Outcome.Failure(diagnostics.all)
        val revision = fields.string("revision")
        fields.finish()
        if (diagnostics.hasErrors) Outcome.Failure(diagnostics.all) else Outcome.success(revision)
    }
}

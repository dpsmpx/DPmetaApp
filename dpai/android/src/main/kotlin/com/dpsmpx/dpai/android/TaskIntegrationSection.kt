package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Свидетельство кандидата доступно и после неудачи; оно само по себе не означает слияние. */
@Composable
internal fun TaskIntegrationSection(model: DemoModel, task: TaskId) {
    val scope = rememberCoroutineScope()
    var expanded by remember(task) { mutableStateOf(false) }
    var busy by remember(task) { mutableStateOf(false) }
    var document by remember(task) { mutableStateOf<JsonObject?>(null) }
    var problem by remember(task) { mutableStateOf<String?>(null) }
    fun load() {
        busy = true
        problem = null
        scope.launch {
            try {
                when (val result = withContext(Dispatchers.IO) { model.integrationCheck(task) }) {
                    is Outcome.Failure -> { document = null; problem = result.errors.joinToString("\n") { it.message } }
                    is Outcome.Success -> { document = result.value; problem = result.warnings.takeIf { it.isNotEmpty() }?.joinToString("\n") { it.message } }
                }
            } finally { busy = false }
        }
    }
    TextButton(onClick = { expanded = !expanded; if (expanded) load() }, enabled = !busy) {
        Text(stringResource(R.string.integration_check_title) + if (expanded) " ▾" else " ▸")
    }
    if (!expanded) return
    Column {
        Text(stringResource(R.string.integration_check_explanation), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { load() }, enabled = !busy) { Text(stringResource(R.string.task_communication_refresh)) }
        if (busy) LinearProgressIndicator()
        problem?.let { DiagnosticText(Redactor.STANDARD.redact(it), color = MaterialTheme.colorScheme.error) }
        val value = document
        if (value == null && !busy && problem == null) Text(stringResource(R.string.integration_check_empty))
        if (value != null) {
            fun field(key: String) = (value[key] as? JsonString)?.value ?: "—"
            val label = when (field("state")) {
                "PREPARING" -> R.string.integration_check_preparing
                "CHECKING" -> R.string.integration_check_running
                "VERIFIED" -> R.string.integration_check_verified
                "FAILED" -> R.string.integration_check_failed
                "INCOMPLETE" -> R.string.integration_check_incomplete
                else -> R.string.integration_check_blocked
            }
            val text = stringResource(label) + "\n" + stringResource(R.string.integration_check_details,
                field("target"), field("base"), field("source"), field("candidate"), field("reportHash"), field("reference")) +
                ((value["failure"] as? JsonString)?.value?.let { "\n$it" } ?: "")
            val copy = remember(value) { Redactor.STANDARD.redact(CanonicalJson.write(value)) }
            DiagnosticText(Redactor.STANDARD.redact(text), style = MaterialTheme.typography.bodySmall, copyText = copy)
        }
    }
}

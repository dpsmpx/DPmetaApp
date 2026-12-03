package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.contexts.AgentMessage
import com.dpsmpx.dpai.contexts.AgentMessageType
import com.dpsmpx.dpai.contexts.ArchitectureDecision
import com.dpsmpx.dpai.core.clock.DisplayZone
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TaskCommunicationSection(model: DemoModel, task: TaskId, canPropose: Boolean) {
    val scope = rememberCoroutineScope()
    var expanded by remember(task) { mutableStateOf(false) }
    var busy by remember(task) { mutableStateOf(false) }
    var proposal by remember(task) { mutableStateOf(false) }
    var detail by remember(task) { mutableStateOf<AgentMessage?>(null) }
    var problem by remember(task) { mutableStateOf<String?>(null) }
    var items by remember(task) { mutableStateOf<List<AgentMessage>>(emptyList()) }
    var older by remember(task) { mutableStateOf(false) }

    fun load(before: Long? = null) {
        busy = true
        problem = null
        scope.launch {
            try {
                when (val result = withContext(Dispatchers.IO) { model.agentMessages(task, before) }) {
                    is Outcome.Failure -> problem = result.errors.first().message
                    is Outcome.Success -> {
                        items = if (before == null) result.value else (result.value + items).takeLast(200)
                        older = result.value.size == 40 && items.size < 200
                    }
                }
            } finally { busy = false }
        }
    }

    HorizontalDivider()
    TextButton(onClick = {
        expanded = !expanded
        if (expanded) load()
    }, enabled = !busy) {
        Text(stringResource(R.string.task_communication_title) + if (expanded) " ▾" else " ▸")
    }
    if (!expanded) return
    Row {
        TextButton(onClick = { load() }, enabled = !busy) { Text(stringResource(R.string.task_communication_refresh)) }
        if (canPropose) TextButton(onClick = { proposal = true }, enabled = !busy) {
            Text(stringResource(R.string.task_communication_propose))
        }
    }
    problem?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
    if (busy) Text(stringResource(R.string.task_communication_loading), style = MaterialTheme.typography.labelSmall)
    else if (items.isEmpty() && problem == null) Text(stringResource(R.string.task_communication_empty), style = MaterialTheme.typography.bodySmall)
    for (item in items.asReversed()) {
        TextButton(onClick = { detail = item }, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth()) {
                Text(messageLabel(item.type))
                Text("${communicationDate(item)} · ${item.status.name} · ${item.evidence.size}",
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (older) TextButton(onClick = { load(items.first().revision) }, enabled = !busy) {
        Text(stringResource(R.string.task_communication_older))
    }
    detail?.let { item ->
        AlertDialog(onDismissRequest = { detail = null }, title = { Text(messageLabel(item.type)) },
            text = {
                SelectionContainer {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${item.sender} → ${item.recipient}", style = MaterialTheme.typography.labelSmall)
                        Text(CanonicalJson.write(item.data), style = MaterialTheme.typography.bodySmall)
                        for (reference in item.evidence) Text("${reference.kind.name} · ${reference.reference}",
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
            }, confirmButton = { TextButton(onClick = { detail = null }) { Text(stringResource(R.string.task_communication_close)) } })
    }

    if (proposal) ArchitectureDecisionDialog(model, task, onClose = { proposal = false }, onSaved = {
        proposal = false
        load()
    })
}

@Composable
private fun ArchitectureDecisionDialog(model: DemoModel, task: TaskId, onClose: () -> Unit, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var issue by remember { mutableStateOf("") }
    var alternatives by remember { mutableStateOf("") }
    var rationale by remember { mutableStateOf("") }
    var impact by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text(stringResource(R.string.task_communication_propose)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(issue, { issue = it.take(ArchitectureDecision.MAX_PROBLEM) }, enabled = !busy,
                    label = { Text(stringResource(R.string.task_decision_problem)) })
                OutlinedTextField(alternatives, { alternatives = it.take(4 * (ArchitectureDecision.MAX_OPTION + 1)) }, enabled = !busy,
                    label = { Text(stringResource(R.string.task_decision_options)) }, minLines = 2)
                OutlinedTextField(rationale, { rationale = it.take(ArchitectureDecision.MAX_DETAIL) }, enabled = !busy,
                    label = { Text(stringResource(R.string.task_decision_rationale)) })
                OutlinedTextField(impact, { impact = it.take(ArchitectureDecision.MAX_DETAIL) }, enabled = !busy,
                    label = { Text(stringResource(R.string.task_decision_impact)) })
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                when (val draft = ArchitectureDecision.create(issue, alternatives.lines().filter { it.isNotBlank() }, rationale, impact)) {
                    is Outcome.Failure -> error = draft.errors.first().message
                    is Outcome.Success -> {
                        busy = true
                        scope.launch {
                            try {
                                when (val result = withContext(Dispatchers.IO) { model.proposeArchitectureDecision(task, draft.value) }) {
                                    is Outcome.Failure -> error = result.errors.first().message
                                    is Outcome.Success -> onSaved()
                                }
                            } finally { busy = false }
                        }
                    }
                }
            }) { Text(stringResource(R.string.task_decision_submit)) }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.task_communication_close)) } },
    )
}

@Composable
private fun messageLabel(type: AgentMessageType): String = stringResource(when (type) {
    AgentMessageType.TASK_ASSIGNED -> R.string.task_message_assigned
    AgentMessageType.TASK_ACCEPTED -> R.string.task_message_accepted
    AgentMessageType.CONTEXT_REQUEST -> R.string.task_message_context
    AgentMessageType.IMPLEMENTATION_RESULT -> R.string.task_message_implementation
    AgentMessageType.REVIEW_REQUEST -> R.string.task_message_review_request
    AgentMessageType.REVIEW_RESULT -> R.string.task_message_review_result
    AgentMessageType.TEST_RESULT -> R.string.task_message_test
    AgentMessageType.BLOCKER -> R.string.task_message_blocker
    AgentMessageType.DECISION_REQUEST -> R.string.task_message_decision
    AgentMessageType.DECISION_APPROVED -> R.string.task_message_approved
    AgentMessageType.DECISION_REJECTED -> R.string.task_message_rejected
    AgentMessageType.TASK_COMPLETED -> R.string.task_message_completed
    AgentMessageType.TASK_FAILED -> R.string.task_message_failed
    AgentMessageType.DELIVERY -> R.string.task_message_delivery
})

private fun communicationDate(item: AgentMessage): String =
    DateTimeFormatter.ofPattern("dd.MM HH:mm").withZone(DisplayZone.current).format(Instant.ofEpochMilli(item.at.epochMillis))

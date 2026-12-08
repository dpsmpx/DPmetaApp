package com.dpsmpx.dpai.android

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.monitoring.TaskCycleUsage
import com.dpsmpx.dpai.monitoring.UsagePhase
import com.dpsmpx.dpai.tasks.EconomyMode
import com.dpsmpx.dpai.tasks.TaskEconomy
import com.dpsmpx.dpai.ui.ProjectEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TaskCycleUsageRows(task: String, cycle: TaskCycleUsage) {
    val phases = cycle.phases
    if (phases.isEmpty()) return
    DetailSection(stringResource(R.string.task_economy_breakdown), "task-economy:$task", expandedInitially = false) {
        for (phase in phases) {
            val label = when (phase.phase) {
                UsagePhase.PLANNING -> R.string.task_economy_planning
                UsagePhase.WORK -> R.string.task_economy_work
                UsagePhase.PRIMARY_AUDIT -> R.string.task_economy_primary
                UsagePhase.EXPERT_AUDIT -> R.string.task_economy_expert
            }
            val tokens = phase.tokens.known?.let { (if (phase.tokens.incomplete) "≥" else "") + it } ?: "—"
            Text(stringResource(R.string.task_economy_phase, stringResource(label), phase.calls, tokens, phase.durationMs / 1000),
                style = MaterialTheme.typography.labelSmall)
        }
        CopyDiagnostic(com.dpsmpx.dpai.core.serialization.CanonicalJson.write(cycle.experimentJson()),
            copyLabel = R.string.task_economy_export_metrics)
    }
}

@Composable
internal fun TaskEconomyDialog(model: DemoModel, project: ProjectEntry, dismiss: () -> Unit, saved: () -> Unit) {
    val p = project.economy
    val scope = rememberCoroutineScope()
    var mode by rememberSaveable(project.project.value) { mutableStateOf(p.mode) }
    var fields by rememberSaveable(project.project.value) {
        mutableStateOf(listOf(p.taskCalls, p.sessionCalls, p.projectCalls, p.accountCalls, p.providerCalls,
            p.taskTokens, p.projectTokens, p.auditReserve.takeIf { it > 0 }).map { it?.toString().orEmpty() })
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val invalid = stringResource(R.string.task_economy_invalid)
    val limits = listOf(R.string.task_economy_task_calls, R.string.task_economy_session_calls, R.string.task_economy_project_calls,
        R.string.task_economy_account_calls, R.string.task_economy_provider_calls, R.string.task_economy_task_tokens,
        R.string.task_economy_project_tokens, R.string.task_economy_audit_reserve)
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(stringResource(R.string.task_economy_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for (option in EconomyMode.entries) {
                        FilterChip(selected = mode == option, enabled = !busy, onClick = { mode = option },
                            label = { Text(stringResource(when (option) {
                                EconomyMode.ECONOMY -> R.string.task_economy_economy
                                EconomyMode.BALANCED -> R.string.task_economy_balanced
                                EconomyMode.QUALITY -> R.string.task_economy_quality
                                EconomyMode.CUSTOM -> R.string.task_economy_custom
                            })) })
                    }
                }
                Text(stringResource(R.string.task_economy_hint), style = MaterialTheme.typography.bodySmall)
                limits.forEachIndexed { index, label ->
                    OutlinedTextField(fields[index], { value ->
                        if (value.length < 20 && value.all { it in '0'..'9' }) {
                            fields = fields.mapIndexed { i, previous -> if (i == index) value else previous }
                        }
                    }, Modifier.fillMaxWidth(), enabled = !busy, label = { Text(stringResource(label)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                val policy = runCatching {
                    val n = fields.map { if (it.isBlank()) null else it.toLong() }
                    TaskEconomy(mode, n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7] ?: 0L)
                }.getOrNull()
                if (policy == null) {
                    error = invalid
                } else {
                    busy = true
                    scope.launch {
                        when (val result = withContext(Dispatchers.IO) { model.saveTaskEconomy(project, policy) }) {
                            is Outcome.Failure -> error = result.errors.first().message
                            is Outcome.Success -> saved()
                        }
                        busy = false
                    }
                }
            }) { Text(stringResource(R.string.verification_save_profile)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

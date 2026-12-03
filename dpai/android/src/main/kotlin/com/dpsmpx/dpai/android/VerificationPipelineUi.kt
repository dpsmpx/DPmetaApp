package com.dpsmpx.dpai.android

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.tasks.AcceptanceVerdict
import com.dpsmpx.dpai.tasks.TaskAcceptance
import com.dpsmpx.dpai.ui.ManualProfile
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.VerifyStepDraft
import com.dpsmpx.dpai.verification.VerifyStage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun acceptanceLabel(verdict: AcceptanceVerdict): Int = when (verdict) {
    AcceptanceVerdict.PASS -> R.string.acceptance_pass
    AcceptanceVerdict.FAIL -> R.string.acceptance_fail
    AcceptanceVerdict.BLOCKED -> R.string.acceptance_blocked
    AcceptanceVerdict.NEEDS_REVIEW -> R.string.acceptance_needs_review
    AcceptanceVerdict.INCOMPLETE -> R.string.acceptance_incomplete
}

@Composable
internal fun VerificationAcceptance(acceptance: TaskAcceptance, showStatus: Boolean = true) {
    if (showStatus) Text(
        stringResource(R.string.acceptance_status, stringResource(acceptanceLabel(acceptance.verdict))),
        style = MaterialTheme.typography.titleSmall,
    )
    acceptance.verification?.reportHash?.let { hash ->
        SelectionContainer {
            Text(stringResource(R.string.acceptance_report_hash, hash.removePrefix("sha256:")), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
internal fun VerificationProfileDialog(model: DemoModel, project: ProjectEntry, dismiss: () -> Unit, saved: () -> Unit) {
    val rows = remember(project) { mutableStateListOf(*project.checks.sortedBy { it.stage }.map(VerifyStepDraft::of).toTypedArray()) }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text(stringResource(R.string.verification_task_profile)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.verification_profile_hint), style = MaterialTheme.typography.bodySmall)
                rows.forEachIndexed { index, step ->
                    OutlinedTextField(step.name, { rows[index] = step.copy(name = it) }, Modifier.fillMaxWidth(),
                        enabled = !saving, label = { Text(stringResource(R.string.verification_step_name)) }, singleLine = true)
                    OutlinedTextField(step.command, { rows[index] = step.copy(command = it) }, Modifier.fillMaxWidth(),
                        enabled = !saving, label = { Text(stringResource(R.string.verification_step_command)) })
                    OutlinedTextField(step.timeout, { rows[index] = step.copy(timeout = it) }, Modifier.fillMaxWidth(),
                        enabled = !saving, label = { Text(stringResource(R.string.verification_step_timeout)) }, singleLine = true)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        VerifyStage.entries.forEach { stage ->
                            val label = when (stage) {
                                VerifyStage.MECHANICAL -> R.string.verification_mechanical
                                VerifyStage.INSTRUMENTAL -> R.string.verification_instrumental
                                VerifyStage.SPECIALIZED -> R.string.verification_specialized
                            }
                            FilterChip(selected = step.stage == stage, enabled = !saving, onClick = { rows[index] = step.copy(stage = stage) },
                                label = { Text(stringResource(label)) })
                        }
                    }
                    Row {
                        FilterChip(selected = step.required, enabled = !saving, onClick = { rows[index] = step.copy(required = !step.required) },
                            label = { Text(stringResource(R.string.verification_step_required)) })
                        TextButton(enabled = !saving, onClick = { rows.removeAt(index) }) { Text(stringResource(R.string.verification_remove_step)) }
                    }
                }
                TextButton(enabled = !saving && rows.size < ManualProfile.MAX_STEPS, onClick = {
                    rows += VerifyStepDraft("", "", "1800", VerifyStage.INSTRUMENTAL, true)
                }) { Text(stringResource(R.string.verification_add_step)) }
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = {
                when (val profile = VerifyStepDraft.validate(rows)) {
                    is Outcome.Failure -> error = profile.errors.first().message
                    is Outcome.Success -> {
                        saving = true
                        scope.launch {
                            when (val result = withContext(Dispatchers.IO) { model.saveVerificationProfile(project, profile.value) }) {
                                is Outcome.Failure -> error = result.errors.first().message
                                is Outcome.Success -> saved()
                            }
                            saving = false
                        }
                    }
                }
            }) { Text(stringResource(R.string.verification_save_profile)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.app.R
import com.dpsmpx.dpmeta.app.screens.Screens

@Composable
internal fun SyncReportScreen(view: PultView, loader: Loader, back: () -> Unit, project: String? = null) {
    val state = view.state
    val projects = state?.projects.orEmpty().filter { project == null || it.name == project }
    var submitting by remember(project) { mutableStateOf<String?>(null) }
    var feedback by remember(project) { mutableStateOf<Pair<String, String>?>(null) }
    val sent = stringResource(R.string.pult_sync_report_sent)
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            TextButton(onClick = back) { Text(stringResource(R.string.pult_sync_report_back)) }
            Text(stringResource(R.string.pult_sync_report_title), style = MaterialTheme.typography.titleLarge)
            project?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
            state?.let { Text(stringResource(R.string.pult_sync_report_time, Screens.time(it.asOf))) }
            view.syncFailure?.takeIf(String::isNotBlank)?.let { Text(Redactor.STANDARD.redact(it), color = MaterialTheme.colorScheme.error) }
            view.syncSummary?.takeIf { project == null && view.syncFailure == null }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            view.backgroundLine?.takeIf(String::isNotBlank)?.let { Text(Redactor.STANDARD.redact(it), style = MaterialTheme.typography.bodySmall) }
            if (view.busy) view.progress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if ((state == null || project != null && projects.isEmpty()) && !view.busy && !view.loading && view.syncFailure == null) {
                Text(stringResource(if (project == null) R.string.pult_sync_report_empty else R.string.pult_project_no_snapshot))
            }
        }
        items(projects, key = { it.name }) { entry ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (project == null) Text(entry.name, style = MaterialTheme.typography.titleMedium)
                val errors = entry.errors
                if (errors.isEmpty()) Text(stringResource(R.string.pult_sync_report_ok, entry.sections.size))
                else {
                    for (error in errors) {
                        Text("${error.kind} · ${error.code} · ${Screens.time(error.at)}", style = MaterialTheme.typography.labelLarge)
                        Text(Redactor.STANDARD.redact(error.message), style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(enabled = submitting == null && !view.busy, onClick = {
                        submitting = entry.name
                        feedback = null
                        loader.repairSync(entry.name, errors) { result ->
                            submitting = null
                            feedback = entry.name to when (result) {
                                is Outcome.Failure -> result.errors.first().message
                                is Outcome.Success -> sent
                            }
                        }
                    }) { Text(stringResource(R.string.pult_sync_report_repair)) }
                    feedback?.takeIf { it.first == entry.name }?.let { Text(it.second, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

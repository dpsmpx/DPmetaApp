package com.dpsmpx.dpai.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.tasks.ApiQueueRoute
import com.dpsmpx.dpai.tasks.ModelRouteRejection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Явный диагностический запрос; не меняет очередь и не запускает API-чат. */
@Composable
internal fun ApiQueueRouteSection(model: DemoModel, task: TaskId) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var loading by remember(task) { mutableStateOf(false) }
    var loaded by remember(task) { mutableStateOf(false) }
    var route by remember(task) { mutableStateOf<ApiQueueRoute?>(null) }
    var error by remember(task) { mutableStateOf<String?>(null) }
    TextButton(enabled = !loading, onClick = {
        loading = true
        loaded = false
        error = null
        route = null
        scope.launch {
            try {
                when (val result = withContext(Dispatchers.IO) {
                    ModelsStore.init(context)
                    model.apiQueueRoute(task)
                }) {
                    is Outcome.Failure -> error = result.errors.first().message
                    is Outcome.Success -> { route = result.value; loaded = true }
                }
            } finally { loading = false }
        }
    }) { Text(stringResource(if (loading) R.string.api_queue_route_loading else R.string.api_queue_route_button)) }
    error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
    if (loaded) {
        Text(stringResource(R.string.api_queue_route_notice), style = MaterialTheme.typography.bodySmall)
        val current = route
        if (current == null) {
            Text(stringResource(R.string.api_queue_route_not_ready), style = MaterialTheme.typography.bodySmall)
        } else {
            Text(stringResource(R.string.task_difficulty_result, current.assessment.difficulty.name))
            if (current.assessment.independentAudit) Text(stringResource(R.string.task_route_audit))
            val selection = current.selection
            val blocked = selection.blocked
            if (blocked == ModelRouteRejection.CONFIRMATION_REQUIRED) {
                Text(stringResource(R.string.api_queue_route_confirmation), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (blocked != null) {
                Text(blocked.name, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(stringResource(R.string.task_route_candidates, selection.candidates.size))
                selection.candidates.forEach { Text(it.ref.model.orEmpty(), style = MaterialTheme.typography.bodySmall) }
                selection.rejected.forEach { (ref, reason) ->
                    Text("${ref.model}: ${routeReason(reason)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
internal fun ApiTaskActions(model: DemoModel, session: SessionId) {
    val scope = rememberCoroutineScope()
    var busy by remember(session) { mutableStateOf(false) }
    var confirm by remember(session) { mutableStateOf(false) }
    var error by remember(session) { mutableStateOf<String?>(null) }
    fun perform(action: () -> Outcome<*>) {
        busy = true
        error = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { action() }
                error = (result as? Outcome.Failure)?.errors?.first()?.message
            } finally { busy = false }
        }
    }
    if (model.isApiTaskActive(session)) {
        TextButton(enabled = !busy, onClick = { perform { model.requestApiTaskCancel(session) } }) {
            Text(stringResource(R.string.api_task_stop))
        }
    } else {
        if (!model.isApiReview(session)) {
            TextButton(enabled = !busy, onClick = { perform { model.finishApiTaskFromUi(session, reconcile = false) } }) {
                Text(stringResource(R.string.api_task_verify))
            }
        }
        TextButton(enabled = !busy, onClick = { confirm = true }) { Text(stringResource(R.string.api_task_reconcile)) }
    }
    error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.api_task_reconcile)) },
        text = { Text(stringResource(R.string.api_task_reconcile_note)) },
        confirmButton = { TextButton(onClick = {
            confirm = false
            perform { model.finishApiTaskFromUi(session, reconcile = true) }
        }) { Text(stringResource(R.string.api_task_reconcile)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.routing_cancel)) } },
    )
}

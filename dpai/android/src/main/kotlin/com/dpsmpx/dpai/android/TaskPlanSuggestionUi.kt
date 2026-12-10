package com.dpsmpx.dpai.android

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.dpsmpx.dpai.core.ids.CorrelationId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.EntryStatus
import com.dpsmpx.dpai.ui.NewTaskForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PlanSuggestion(val chat: CorrelationId, val title: String, val objective: String, val paths: String)

/** Модель выдаёт проверяемый черновик в обычном API-чате без доступа к дереву проекта. */
@Composable
internal fun TaskPlanSuggestion(title: String, objective: String, paths: String, apply: (String) -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val profiles by ModelsStore.profiles.collectAsState()
    val chats by ModelsStore.chats.collectAsState()
    val running by ModelsStore.running.collectAsState()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<PlanSuggestion?>(null) }
    var starting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val label = stringResource(R.string.task_plan_ask_model)
    LaunchedEffect(app) { withContext(Dispatchers.IO) { ModelsStore.init(app) } }
    if (profiles.isEmpty()) return

    DetailSection(label, "task-plan-suggestion", expandedInitially = false) {
        val profile = if (selected == null) profiles.singleOrNull() else profiles.firstOrNull { it.id.value == selected }
        val request = pending
        val active = request?.let { running[it.chat] }
        val reply = request?.let { asked ->
            chats.firstOrNull { it.id == asked.chat }?.entries?.lastOrNull()?.takeIf { it.role == ChatRole.ASSISTANT }
        }
        val matches = request?.let { it.title == title && it.objective == objective && it.paths == paths } == true
        Pick(stringResource(R.string.task_plan_model), profile?.name ?: stringResource(R.string.task_plan_choose_model),
            profiles.map { it.id.value to "${it.name} · ${it.model}" }) { selected = it }
        Text(stringResource(R.string.task_plan_model_context), style = MaterialTheme.typography.bodySmall)
        if (active == null) {
            TextButton(enabled = !starting && profile != null && title.isNotBlank() && objective.isNotBlank(), onClick = {
                if (starting || profile == null) return@TextButton
                starting = true
                error = null
                pending = null
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            val text = TaskPlan.suggestionPrompt(title, objective, paths)
                            val chat = ModelsStore.newChat(profile, "$label · ${title.trim().take(80)}")
                            val refused = ModelsStore.send(chat.id, ModelsStore.Submission(text, text, emptyList(), profile, null, null, null, null))
                            if (refused != null) {
                                ModelsStore.deleteChat(chat.id)
                                Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.OPERATION_NOT_ALLOWED, refused)
                            } else Outcome.success(PlanSuggestion(chat.id, title, objective, paths))
                        }
                        error = result.errors.firstOrNull()?.message
                        pending = result.valueOrNull()
                    } finally {
                        starting = false
                    }
                }
            }) { Text(stringResource(R.string.task_plan_request)) }
        } else {
            TextButton(onClick = { ModelsStore.stop(request.chat, active.cancel) }) { Text(stringResource(android.R.string.cancel)) }
        }
        error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
        when {
            active != null || starting -> Text(stringResource(R.string.task_plan_waiting), style = MaterialTheme.typography.bodySmall)
            reply != null && !matches -> Text(stringResource(R.string.task_plan_changed), style = MaterialTheme.typography.bodySmall)
            reply != null && reply.status != EntryStatus.OK -> DiagnosticText(reply.note ?: reply.text, color = MaterialTheme.colorScheme.error)
            reply != null -> when (val parsed = remember(reply, paths) { TaskPlan.suggestion(reply.text, NewTaskForm.scopePaths(paths)) }) {
                is Outcome.Failure -> DiagnosticText(parsed.diagnostics.first().message, style = MaterialTheme.typography.bodySmall)
                is Outcome.Success -> TextButton(onClick = {
                    apply(parsed.value)
                    pending = null
                }) { Text(stringResource(R.string.task_plan_apply_draft)) }
            }
        }
    }
}

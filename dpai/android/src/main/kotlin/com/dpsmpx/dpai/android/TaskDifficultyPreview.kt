package com.dpsmpx.dpai.android

import androidx.compose.material3.MaterialTheme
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
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.tasks.TaskClass
import com.dpsmpx.dpai.tasks.TaskDifficulty
import com.dpsmpx.dpai.ui.NewTaskForm
import com.dpsmpx.dpai.ui.ProjectTaskEstimate
import com.dpsmpx.dpai.ui.ProjectTaskFacts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Предпросмотр по явному запросу, отдельно от постановки CLI-задачи. */
@Composable
internal fun TaskDifficultyPreview(model: DemoModel, paths: String, minimum: TaskDifficulty,
    onMinimum: (TaskDifficulty) -> Unit, taskClass: TaskClass, enabled: Boolean,
    savedFacts: com.dpsmpx.dpai.tasks.TaskFactsDraft, onSaveFacts: (com.dpsmpx.dpai.tasks.TaskFactsDraft) -> Unit,
    role: com.dpsmpx.dpai.accounts.ModelRole = com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var project by remember { mutableStateOf(model.workspace()?.project) }
    Poll(periodMs = 2_000) { project = model.workspace()?.project }
    var result by remember(paths, minimum, taskClass, project) { mutableStateOf<ProjectTaskEstimate?>(null) }
    var problem by remember(paths, minimum, taskClass, project) { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf<Job?>(null) }
    val unknown = stringResource(R.string.task_difficulty_unknown)
    Pick(stringResource(R.string.task_difficulty_minimum), minimum.name,
        TaskDifficulty.entries.map { it.name to it.name }) {
        if (enabled && running == null) onMinimum(TaskDifficulty.valueOf(it))
    }
    Text(stringResource(R.string.task_difficulty_intro), style = MaterialTheme.typography.bodySmall)
    TextButton(enabled = enabled && project != null && running == null, onClick = {
        val expected = project ?: return@TextButton
        val selected = NewTaskForm.scopePaths(paths)
        result = null
        problem = null
        running = scope.launch {
            try {
                val read = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()[Job]
                    val view = model.workspace()
                    val target = view?.target
                    if (view == null || view.project != expected || target == null || !view.ready) {
                        Outcome.failure(DiagCode.STATE_CONFLICT, "проект изменился или недоступен")
                    } else when (val place = ChatProjectFiles.place(context, view.project, target, view.main)) {
                        is Outcome.Failure -> place
                        is Outcome.Success -> {
                            val snapshot = place.value
                            val estimate = snapshot.read(context) { tree ->
                                ProjectTaskFacts.estimate(tree, selected, minimum, taskClass, cancelled = { job?.isActive == false })
                            }
                            val fresh = model.workspace()
                            if (fresh == null || fresh.project != expected || fresh.target != target || fresh.main != view.main) {
                                Outcome.failure(DiagCode.STATE_CONFLICT, "проект изменился во время оценки")
                            } else when (val current = ChatProjectFiles.place(context, fresh.project, target, fresh.main)) {
                                is Outcome.Failure -> current
                                is Outcome.Success -> if (current.value.revision == snapshot.revision) estimate
                                    else Outcome.failure(DiagCode.STATE_CONFLICT, "профиль контекста изменился во время оценки")
                            }
                        }
                    }
                }
                when (read) {
                    is Outcome.Failure -> problem = read.errors.first().message
                    is Outcome.Success -> result = read.value
                }
            } finally { running = null }
        }
    }) { Text(stringResource(R.string.task_difficulty_estimate)) }
    if (running != null) TextButton(onClick = { running?.cancel() }) { Text(stringResource(R.string.routing_cancel)) }
    result?.let { estimate ->
        Text(stringResource(R.string.task_difficulty_result, estimate.assessment.difficulty.name), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.task_difficulty_matches, estimate.visibleMatches, estimate.declaredPaths))
        Text(stringResource(R.string.task_difficulty_modules, estimate.facts.modules.orNull()?.toString() ?: unknown))
        if (estimate.incomplete || estimate.assessment.confirmation) {
            Text(stringResource(R.string.task_difficulty_incomplete), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TaskRoutePreview(estimate, minimum, taskClass, enabled, savedFacts, onSaveFacts, role)
    }
    problem?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
}

package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Новая задача контроллеру: название и цель — что Claude должен сделать
 * (ТЗ, §21); под «Дополнительно» — приоритет, класс, модель, усилие,
 * предел хода, ревью (D-73), область (ТЗ, §31) и зависимости (D-42, п. 1).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun NewTaskDialog(model: DemoModel, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val planProject = remember(model) { model.projects().current?.project }
    val noPlanProject = stringResource(R.string.task_plan_no_project)
    var title by rememberSaveable { mutableStateOf("") }
    var objective by rememberSaveable { mutableStateOf("") }
    // Всё, что задаётся при создании (D-42, п. 1), — под «Дополнительно»: обычно хватает названия и цели.
    var more by remember { mutableStateOf(false) }
    var priority by remember { mutableStateOf(com.dpsmpx.dpai.tasks.Priority.NORMAL) }
    var taskClass by remember { mutableStateOf(com.dpsmpx.dpai.tasks.TaskClass.NORMAL_ENGINEERING) }
    var minimumDifficulty by remember { mutableStateOf(com.dpsmpx.dpai.tasks.TaskDifficulty.TRIVIAL) }
    var modelName by remember { mutableStateOf("") }
    var effort by remember { mutableStateOf("") }
    var budget by remember { mutableStateOf("") }
    var paths by remember { mutableStateOf("") }
    var deps by remember { mutableStateOf(setOf<com.dpsmpx.dpai.core.ids.TaskId>()) }
    var reviews by remember { mutableStateOf(setOf<com.dpsmpx.dpai.tasks.ReviewRole>()) }
    var executor by remember { mutableStateOf(com.dpsmpx.dpai.core.ids.Executor.CLAUDE) }
    var reviewer by remember { mutableStateOf<com.dpsmpx.dpai.core.ids.Executor?>(null) }
    var routeApi by remember { mutableStateOf(false) }
    var apiRole by remember { mutableStateOf(com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER) }
    var routingFacts by remember(title, objective, paths, deps, minimumDifficulty, taskClass, executor) { mutableStateOf(com.dpsmpx.dpai.tasks.TaskFactsDraft()) }
    val choices = remember { model.dependencyChoices() }
    // Ключ нажатия (D-42): повтор «Поставить» в этом диалоге — та же задача, а не вторая.
    val keys = remember { com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM, com.dpsmpx.dpai.core.clock.RandomSource.secure()) }
    // После настоящего отказа ключ новый: исправленная задача — новая команда, а не «уже исполнена: отказ».
    var key by remember { mutableStateOf(keys.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value) }
    var error by remember { mutableStateOf<String?>(null) }
    var planMode by rememberSaveable { mutableStateOf(false) }
    var planParallel by rememberSaveable { mutableStateOf(false) }
    var planText by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<Command.AddTaskPlan?>(null) }
    // Второе нажатие, пока первое ставит задачу, не создаёт дубль (два хода Claude с одной целью).
    var busy by remember { mutableStateOf(false) }
    fun submit(confirmed: Command.AddTaskPlan? = null) {
        if (busy) return
        error = null
        busy = true
        scope.launch {
            val r = if (confirmed != null) {
                withContext(Dispatchers.IO) { model.command(confirmed) }
            } else {
                val steps = if (planMode) when (val parsed = TaskPlan.parse(planText)) {
                    is Outcome.Failure -> {
                        error = parsed.diagnostics.first().message
                        busy = false
                        return@launch
                    }
                    is Outcome.Success -> parsed.value
                } else emptyList()
                val form = com.dpsmpx.dpai.ui.NewTaskForm.command(
                    title, objective, key, priority,
                    // Скрытое не уходит в политику: класс — только у Claude, усилие — не у Gemini (AI:A-10).
                    if (com.dpsmpx.dpai.ui.ExecutorOptions.hasClass(executor)) taskClass else com.dpsmpx.dpai.tasks.TaskClass.NORMAL_ENGINEERING,
                    modelName, effort.takeIf { routeApi || com.dpsmpx.dpai.ui.ExecutorOptions.efforts(executor).isNotEmpty() }.orEmpty(),
                    budget, paths.ifBlank { steps.flatMap { it.scope }.distinct().joinToString(",") },
                    deps, reviews, executor, reviewer, minimumDifficulty, routingFacts, routeApi, apiRole,
                )
                when (form) {
                    is Outcome.Failure -> form
                    is Outcome.Success -> if (!planMode) {
                        withContext(Dispatchers.IO) { model.addTask(form.value) }
                    } else {
                        val project = planProject
                        if (project == null || model.projects().current?.project != project) {
                            Outcome.failure(DiagCode.STATE_CONFLICT, noPlanProject)
                        } else {
                            preview = Command.AddTaskPlan(project, form.value, steps, key, planParallel)
                            busy = false
                            return@launch
                        }
                    }
                }
            }
            when (r) {
                is Outcome.Failure -> {
                    val d = r.diagnostics.first()
                    // «В очереди» — команда применится в такте: окно закрывается, задача появится на доске.
                    if (d.code == com.dpsmpx.dpai.core.diagnostics.DiagCode.COMMAND_QUEUED) {
                        onDone()
                    } else {
                        error = d.message
                        key = keys.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
                    }
                }
                is Outcome.Success -> onDone()
            }
            busy = false
        }
    }
    // Во весь экран (AI:A-9): «×», название и «Поставить» сверху; «Дополнительно» — как прежде.
    FullScreenDialog(
        onDismissRequest = onDone,
        title = "Новая задача",
        action = { TextButton(enabled = !busy, onClick = { submit() }) {
            Text(if (busy) "Ставлю…" else if (planMode) stringResource(R.string.task_plan_preview) else "Поставить")
        } },
    ) {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Название") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(objective, { objective = it }, label = { Text("Что сделать") }, minLines = 3)
                if (planProject != null) {
                    androidx.compose.material3.FilterChip(selected = planMode, onClick = { planMode = !planMode },
                        label = { Text(stringResource(R.string.task_plan_mode)) })
                    if (planMode) {
                        OutlinedTextField(planText, { planText = it.take(TaskPlan.MAX_DRAFT) }, modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.task_plan_steps)) }, minLines = 3, maxLines = 8,
                            supportingText = { Text(stringResource(R.string.task_plan_format)) })
                        TaskPlanSuggestion(title, objective, paths) { planText = it }
                        androidx.compose.material3.FilterChip(selected = planParallel, onClick = { planParallel = !planParallel },
                            label = { Text(stringResource(R.string.task_plan_allow_parallel)) })
                    }
                }
                TextButton(onClick = { more = !more }) { Text(if (more) "Дополнительно ▾" else "Дополнительно ▸") }
                if (more) {
                    Text("Приоритет", style = MaterialTheme.typography.labelSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (p in com.dpsmpx.dpai.tasks.Priority.entries) {
                            androidx.compose.material3.FilterChip(selected = priority == p, onClick = { priority = p }, label = { Text(Words.priority(p.name)) })
                        }
                    }
                    // Исполнитель задачи и ревью (D-100): у предела — следующий по кругу с контекстом.
                    // Он — первым: от него зависят класс, модель и усилие ниже (AI:A-10).
                    Text("Исполнитель", style = MaterialTheme.typography.labelSmall)
                    androidx.compose.material3.FilterChip(selected = routeApi, onClick = {
                        routeApi = !routeApi
                        modelName = ""
                        effort = ""
                        if (!routeApi) apiRole = com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER
                    }, label = { Text(stringResource(R.string.api_task_route)) })
                    if (routeApi) {
                        Text(stringResource(R.string.api_task_consent), style = MaterialTheme.typography.bodySmall)
                        ApiTaskRolePicker(apiRole) { apiRole = it }
                        OutlinedTextField(modelName, { modelName = it }, label = { Text(stringResource(R.string.api_task_exact_model)) }, singleLine = true)
                        OutlinedTextField(effort, { effort = it }, label = { Text(stringResource(R.string.api_task_effort)) }, singleLine = true)
                    }
                    if (!routeApi) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (x in com.dpsmpx.dpai.core.ids.Executor.entries) {
                            androidx.compose.material3.FilterChip(selected = executor == x, onClick = { executor = x }, label = { Text(x.title) })
                        }
                    }
                    if (com.dpsmpx.dpai.ui.ExecutorOptions.hasClass(executor)) {
                        Text("Класс — какую модель брать", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (c in com.dpsmpx.dpai.tasks.TaskClass.entries) {
                                androidx.compose.material3.FilterChip(selected = taskClass == c, onClick = { taskClass = c }, label = { Text(Words.taskClass(c.name)) })
                            }
                        }
                    }
                    // Модель и усилие — выбором из вариантов исполнителя (AI:A-9, A-10); свободным текстом — только модель Codex и Gemini.
                    val models = com.dpsmpx.dpai.ui.ExecutorOptions.models(executor)
                    if (models.isNotEmpty()) {
                        Pick("Модель", modelName.ifEmpty { "по классу" }, listOf("" to "по классу") + models.map { it to it }) { modelName = it }
                    } else {
                        OutlinedTextField(modelName, { modelName = it }, label = { Text(com.dpsmpx.dpai.ui.ExecutorOptions.modelHint(executor)) }, singleLine = true)
                    }
                    if (com.dpsmpx.dpai.ui.ExecutorOptions.efforts(executor).isNotEmpty()) {
                        val byClass = if (com.dpsmpx.dpai.ui.ExecutorOptions.hasClass(executor)) "по классу" else "по умолчанию"
                        Pick("Усилие", effort.ifEmpty { byClass }, listOf("" to byClass) + com.dpsmpx.dpai.ui.ExecutorOptions.efforts(executor).map { it to it }) { effort = it }
                    }
                    }
                    OutlinedTextField(budget, { budget = it }, label = { Text("Предел стоимости хода, $ (пусто — без предела)") }, singleLine = true)
                    ReviewChips(reviews) { reviews = it }
                    if (reviews.isNotEmpty()) {
                        Text("Ревьюер", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            androidx.compose.material3.FilterChip(selected = reviewer == null, onClick = { reviewer = null }, label = {
                                Text(if (routeApi) stringResource(R.string.api_task_review_route) else "как задача")
                            })
                            for (x in com.dpsmpx.dpai.core.ids.Executor.entries) {
                                androidx.compose.material3.FilterChip(selected = reviewer == x, onClick = { reviewer = x }, label = { Text(x.title) })
                            }
                        }
                    }
                    OutlinedTextField(paths, { paths = it }, label = { Text("Область: пути в репозитории, через запятую или с новой строки") }, minLines = 2)
                    TaskDifficultyPreview(model, paths, minimumDifficulty, { minimumDifficulty = it },
                        if (com.dpsmpx.dpai.ui.ExecutorOptions.hasClass(executor)) taskClass else com.dpsmpx.dpai.tasks.TaskClass.NORMAL_ENGINEERING,
                        !busy, routingFacts, { routingFacts = it }, apiRole)
                    if (choices.isNotEmpty()) {
                        Text("Зависит от (начнётся после них)", style = MaterialTheme.typography.labelSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (c in choices) {
                                androidx.compose.material3.FilterChip(
                                    selected = c.id in deps,
                                    onClick = { deps = if (c.id in deps) deps - c.id else deps + c.id },
                                    label = { Text(c.title, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp)) },
                                )
                            }
                        }
                    }
                }
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
    }
    preview?.let { plan ->
        val checkedSchedule = remember(plan) { TaskPlan.schedule(plan.steps, plan.base.scope, plan.parallel) }
        val schedule = checkedSchedule.valueOrNull().orEmpty()
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(stringResource(R.string.task_plan_preview)) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (plan.parallel) R.string.task_plan_parallel else R.string.task_plan_sequential))
                    checkedSchedule.errors.firstOrNull()?.let { DiagnosticText(it.message, color = MaterialTheme.colorScheme.error) }
                    schedule.forEachIndexed { index, step ->
                        Text("${index + 1}. ${step.title}")
                        if (step.scope.isNotEmpty()) {
                            Text(step.scope.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                        }
                        if (step.after.isNotEmpty()) {
                            val prerequisites = schedule.filter { it.slug in step.after }.joinToString(", ") { it.title }
                            Text(stringResource(R.string.task_plan_after, prerequisites), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = {
                TextButton(enabled = checkedSchedule is Outcome.Success, onClick = { preview = null; submit(plan) }) {
                    Text(androidx.compose.ui.res.pluralStringResource(R.plurals.task_plan_confirm, plan.steps.size, plan.steps.size))
                }
            },
        )
    }
}

@Composable
internal fun ApiTaskRolePicker(role: com.dpsmpx.dpai.accounts.ModelRole, select: (com.dpsmpx.dpai.accounts.ModelRole) -> Unit) {
    val choices = com.dpsmpx.dpai.tasks.TaskPolicy.API_TASK_ROLES.map { it.name to stringResource(apiTaskRoleLabel(it)) }
    Pick(stringResource(R.string.api_task_role), stringResource(apiTaskRoleLabel(role)), choices) {
        select(com.dpsmpx.dpai.accounts.ModelRole.valueOf(it))
    }
}

private fun apiTaskRoleLabel(role: com.dpsmpx.dpai.accounts.ModelRole): Int = when (role) {
    com.dpsmpx.dpai.accounts.ModelRole.IMPLEMENTER -> R.string.api_task_implementer
    com.dpsmpx.dpai.accounts.ModelRole.ARCHITECT -> R.string.api_task_architect
    com.dpsmpx.dpai.accounts.ModelRole.RESEARCHER -> R.string.api_task_researcher
    com.dpsmpx.dpai.accounts.ModelRole.DEBUGGER -> R.string.api_task_debugger
    com.dpsmpx.dpai.accounts.ModelRole.COORDINATOR -> R.string.api_task_coordinator
    com.dpsmpx.dpai.accounts.ModelRole.REVIEWER, com.dpsmpx.dpai.accounts.ModelRole.AUDITOR -> R.string.api_task_review_route
}

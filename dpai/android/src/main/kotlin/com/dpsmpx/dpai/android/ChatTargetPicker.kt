package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.dpsmpx.dpai.core.result.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.ui.ProjectEntry

/** Подключение к проекту прямо из чата (D-219): существующий target или штатные мастера создания. */
@Composable
internal fun ChatTargetPicker(controller: Controller, selected: ProjectEntry?, onPick: (ProjectEntry) -> Unit, onDismiss: () -> Unit,
                              registeredOnly: Boolean = false) {
    var targets by remember { mutableStateOf(controller.targets()) }
    var projects by remember { mutableStateOf(controller.projects().projects) }
    var target by remember { mutableStateOf<com.dpsmpx.dpai.core.ids.ExecutionTargetId?>(null) }
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var clones by remember { mutableStateOf<List<ApiProjectRuntime.Choice>>(emptyList()) }
    var note by remember { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf(false) }
    if (!registeredOnly) LaunchedEffect(projects, targets) {
        when (val r = withContext(Dispatchers.IO) { ApiProjectRuntime.choices(context) }) {
            is Outcome.Success -> clones = r.value.filter { it.project == null }
            is Outcome.Failure -> note = r.diagnostics.first().message
        }
    }
    var newTarget by remember { mutableStateOf(false) }
    var newProject by remember { mutableStateOf(false) }
    val chosen = targets.firstOrNull { it.id == target } ?: targets.singleOrNull()

    var github by remember { mutableStateOf(false) }
    val source = AutomationBridge.chatRepositories
    if (github && source != null) {
        ChatGitHubPicker(source, query, onPick, onBack = { github = false })
    } else if (newTarget) {
        AddTargetDialog(controller) { created ->
            newTarget = false
            targets = controller.targets()
            if (created != null) target = created.id
        }
    } else if (newProject && chosen != null) {
        ProjectDialog(controller, chosen, targets.filter { it.configDir != null }) { created ->
            newProject = false
            projects = controller.projects().projects
            if (created != null) onPick(created)
        }
    } else {
        AlertDialog(
            onDismissRequest = { if (!preparing) onDismiss() },
            title = { Text("Проект и target чата") },
            text = {
                Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (registeredOnly) "Выберите источник снимков для скрепки. Команды останутся в проекте задачи."
                        else "История остаётся в чате. Полный доступ на новый проект не переносится.", style = MaterialTheme.typography.bodySmall)
                    if (source != null) TextButton(enabled = !preparing, onClick = { github = true }) {
                        Text(androidx.compose.ui.res.stringResource(R.string.chat_github_choose))
                    }
                    OutlinedTextField(query, { query = it }, singleLine = true, enabled = !preparing,
                        label = { Text("Название, путь или ветка") }, modifier = Modifier.fillMaxWidth())
                    fun matches(root: String, branch: String) = root.contains(query.trim(), true) || branch.contains(query.trim(), true)
                    val rows = projects.filter { matches(it.root, it.integrationBranch) }
                    val found = clones.filter { matches(it.root, it.branch) }
                    if (found.isNotEmpty()) {
                        Text("Клоны Linux · быстрая настройка", style = MaterialTheme.typography.titleSmall)
                        Text("При необходимости установится Linux приложения.", style = MaterialTheme.typography.bodySmall)
                        for (clone in found) {
                            ProjectChoice(clone.title, clone.branch, false, !preparing) {
                                preparing = true
                                note = "Подготовка проекта…"
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) { ApiProjectRuntime.prepare(context, clone, select = false) }
                                    preparing = false
                                    when (result) {
                                        is Outcome.Failure -> note = result.diagnostics.first().message
                                        is Outcome.Success -> { note = null; onPick(result.value) }
                                    }
                                }
                            }
                        }
                    }
                    if (rows.isEmpty() && found.isEmpty()) Text("Подходящих проектов нет", style = MaterialTheme.typography.bodySmall)
                    for (t in targets.sortedByDescending { it.id == selected?.target }) {
                        val group = rows.filter { it.target == t.id }
                        if (group.isEmpty() && query.isNotBlank()) continue
                        if (registeredOnly) Text(t.label, style = MaterialTheme.typography.titleSmall)
                        else FilterChip(selected = chosen?.id == t.id, enabled = !preparing, onClick = { target = t.id },
                            label = { Text(t.label + if (t.inApp) " · Linux" else " · SSH") })
                        for (project in group) ProjectChoice(project.root, project.integrationBranch,
                            selected?.project == project.project, !preparing) { onPick(project) }
                        if (!registeredOnly && chosen?.id == t.id) TextButton(enabled = !preparing, onClick = { newProject = true }) { Text("Новый проект на ${t.label}") }
                    }
                    note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = { if (!registeredOnly) TextButton(enabled = !preparing, onClick = { newTarget = true }) { Text("Новый target") } },
            dismissButton = { TextButton(enabled = !preparing, onClick = onDismiss) { Text("Закрыть") } },
        )
    }
}

@Composable
private fun ProjectChoice(path: String, branch: String, current: Boolean, enabled: Boolean, onPick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(path.substringAfterLast('/').substringAfterLast('\\') + " · " + branch, style = MaterialTheme.typography.bodyMedium)
            Text(path, style = MaterialTheme.typography.labelSmall)
        }
        TextButton(enabled = enabled, onClick = onPick) { Text(if (current) "Выбран" else "Подключить") }
    }
}

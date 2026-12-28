package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.providers.ChatMessage
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.ui.SessionScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Продолжить CLI-чат на другом официальном CLI или вручную перенести переписку в API (D-219). */
@Composable
internal fun CliExecutorPicker(screen: SessionScreen, model: DemoModel, controller: Controller,
                               onApiChat: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ready by ModelsStore.ready.collectAsState()
    val profiles by ModelsStore.profiles.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var pickingProject by remember { mutableStateOf(false) }
    var destination by remember { mutableStateOf<com.dpsmpx.dpai.ui.ProjectEntry?>(null) }
    var addingProfile by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            ModelsStore.init(context)
            ProfileMarks.init(context)
        }
    }
    val enabled = controller.targets().flatMap { model.slotsOf(it.id) }.filter { !it.disabled }.map { it.executor }.toSet()
    val messages = screen.chat.filter { !it.event && !it.thinking && it.text.isNotBlank() }
        .map { ChatMessage(if (it.mine) ChatRole.USER else ChatRole.ASSISTANT, it.text) }

    fun transfer(profile: ApiProfile) {
        if (busy || screen.task == null) return
        busy = true
        scope.launch {
            val chat = withContext(Dispatchers.IO) {
                ModelsStore.importCliChat(profile.id, destination?.project ?: screen.project, screen.title ?: "Чат из CLI", messages, screen.executor.title, screen.chatTokens)
            }
            busy = false
            if (chat == null) note = "Не удалось сохранить переданный контекст"
            else onApiChat(chat.id.value)
        }
    }

    if (pickingProject) {
        ChatTargetPicker(controller, destination ?: controller.projects().projects.firstOrNull { it.project == screen.project },
            onPick = { project ->
                destination = project.takeUnless { it.project == screen.project }
                pickingProject = false
                note = null
            }, onDismiss = { pickingProject = false })
        return
    }

    if (addingProfile) {
        ProfileDialog(null, onCreatedForChat = ::transfer) { addingProfile = false }
        return
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Исполнитель и контекст") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val selected = destination
                TextButton(enabled = !busy, onClick = { pickingProject = true }) { Text(stringResource(R.string.chat_switch_project)) }
                if (selected == null) {
                    Text("CLI продолжит текущую задачу. Для другого проекта выберите его выше.", style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(selected.root + " · " + selected.integrationBranch, style = MaterialTheme.typography.titleSmall)
                    Text("Кнопка «Новая задача» передаст до 32 последних реплик выбранному исполнителю. Исходная сессия останется в своём проекте.", style = MaterialTheme.typography.bodySmall)
                }
                Text("При выборе API создаётся чат с историей. Ключи и разрешения не передаются.", style = MaterialTheme.typography.bodySmall)
                for (executor in Executor.entries) {
                    if (selected != null) {
                        val available = model.slotsOf(selected.target).any { !it.disabled && it.executor == executor }
                        TextButton(enabled = !busy && available && screen.task != null, onClick = {
                            busy = true
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    val key = IdGenerator(Clock.SYSTEM, RandomSource.secure()).next(IdKinds.OPERATION).value
                                    val title = screen.title.orEmpty().ifBlank { "Продолжение чата" }.take(60)
                                    val objective = "Продолжи работу в выбранном пользователем проекте. Сверь пути заново.\n" +
                                        com.dpsmpx.dpai.providers.ChatHandoff.format(messages)
                                    val form = com.dpsmpx.dpai.ui.NewTaskForm.command(title, objective, key, executor = executor)
                                    when (form) {
                                        is Outcome.Failure -> form
                                        is Outcome.Success -> when (val choice = model.selectProject(selected.project)) {
                                            is Outcome.Failure -> choice
                                            is Outcome.Success -> model.addTask(form.value.copy(earlierChatTokens = screen.chatTokens), selected)
                                        }
                                    }
                                }
                                busy = false
                                when (result) {
                                    is Outcome.Failure -> note = result.diagnostics.first().message
                                    is Outcome.Success -> { destination = null; note = "Задача создана в ${selected.root}. Откройте её в списке задач." }
                                }
                            }
                        }) { Text("Новая задача · ${executor.title}" + if (available) "" else " · нет слота") }
                    } else TextButton(enabled = !busy && screen.task != null && executor in enabled, onClick = {
                        val task = screen.task ?: return@TextButton
                        busy = true
                        scope.launch {
                            val key = IdGenerator(Clock.SYSTEM, RandomSource.secure()).next(IdKinds.OPERATION).value
                            val result = withContext(Dispatchers.IO) { model.command(Command.SetExecutor(task, executor, key)) }
                            busy = false
                            when (result) {
                                is Outcome.Failure -> note = result.diagnostics.first().message
                                is Outcome.Success -> note = "Следующий ход — ${executor.title}; контекст задачи сохранён в handoff."
                            }
                        }
                    }) { Text("CLI · ${executor.title}" + (if (screen.executor == executor) " ✓" else "") + (if (executor !in enabled) " · нет слота" else "")) }
                }
                Text("API-профили", style = MaterialTheme.typography.titleSmall)
                if (!ready) Text("Загрузка…", style = MaterialTheme.typography.labelSmall)
                TextButton(enabled = ready && !busy && screen.task != null, onClick = { addingProfile = true }) {
                    Text(stringResource(com.dpsmpx.dpai.chatui.R.string.chat_add_api_profile))
                }
                for (profile in profiles) {
                    TextButton(enabled = !busy && screen.task != null, onClick = { transfer(profile) }) {
                        Text("API · ${profile.name}")
                    }
                }
                note?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Закрыть") } },
    )
}

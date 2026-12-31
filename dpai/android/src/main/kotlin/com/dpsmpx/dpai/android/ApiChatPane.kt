package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.EntryStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Чат с моделью профиля: ответ идёт кусками; «Стоп» прерывает его. */
@Composable
internal fun ChatPane(c: Conversation, p: ApiProfile?, profiles: List<ApiProfile>, live: ModelsStore.Running?,
                     controller: Controller, model: DemoModel, onBack: () -> Unit) {
    EnvironmentApprovalUi(EnvironmentApprovalBroker.chat(c.id.value))
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draftKey = Drafts.chat("api:${c.id.value}")
    var input by rememberSaveable(c.id.value) { mutableStateOf(Drafts.get(draftKey).orEmpty()) }
    androidx.compose.runtime.SideEffect { Drafts.set(draftKey, input) }
    val scheduled by ModelsStore.scheduled.collectAsState()
    val pending = scheduled[c.id]
    val queueUnreadable = remember(c.id) { ModelsStore.queueUnreadable(c.id) }
    var note by remember(c.id) { mutableStateOf<String?>(null) }
    var pickingTarget by remember(c.id.value) { mutableStateOf(false) }
    var choosingExecutor by remember(c.id.value) { mutableStateOf(false) }
    var addingProfile by remember(c.id.value) { mutableStateOf(false) }
    var choosingModel by remember(c.id.value) { mutableStateOf(false) }
    var choosingAccess by remember(c.id.value) { mutableStateOf(false) }
    var selectedModel by remember(c.id.value, p) { mutableStateOf<String?>(null) }
    var effort by remember(c.id.value, p) { mutableStateOf<String?>(null) }
    var handoverRevision by remember(c.id.value, p) { mutableStateOf<String?>(null) }
    val currentModel = live?.model ?: selectedModel ?: p?.model
    var transferring by remember(c.id.value) { mutableStateOf(false) }
    var access by remember(c.id.value) { mutableStateOf(ModelsStore.chatAccess(c.id)) }
    val fullAccess = access == ApiChatAccess.FULL
    var showFullAccess by remember(c.id.value) { mutableStateOf(false) }
    var typedFullAccess by remember(c.id.value) { mutableStateOf("") }
    var authenticating by remember(c.id.value) { mutableStateOf(false) }
    val projectForAccess = c.project?.let { id -> Controller.get(context.filesDir).projects().projects.firstOrNull { it.project == id } }
    val fullAccessName = projectForAccess?.root?.trimEnd('/')?.substringAfterLast('/')
    val fullAccessTarget = projectForAccess?.let { project -> Controller.get(context.filesDir).targets().firstOrNull { it.id == project.target }?.label }
    val fullAccessTitle = androidx.compose.ui.res.stringResource(R.string.chat_full_access_title)
    val fullAccessFailed = androidx.compose.ui.res.stringResource(R.string.chat_full_access_failed)
    val fullAccessScope = ModelsStore.chatFullAccessScope(c.id)
    LaunchedEffect(c.project, fullAccessScope) { access = ModelsStore.chatAccess(c.id) }
    if (pickingTarget) androidx.compose.runtime.key(c.id) { ChatTargetPicker(controller, projectForAccess, onPick = { project ->
        note = ModelsStore.connectProject(c.id, project)
        pickingTarget = false
        if (note == null) {
            access = ModelsStore.chatAccess(c.id)
            choosingAccess = true
        }
    }, onDismiss = { pickingTarget = false }) }
    if (addingProfile) ProfileDialog(null, onCreatedForChat = { created ->
        note = ModelsStore.switchProfile(c.id, created.id)
        choosingExecutor = note != null
        access = ModelsStore.chatAccess(c.id)
    }) { addingProfile = false }
    if (choosingModel && p != null) ApiChatModelDialog(p, selectedModel, effort, fullAccess, handoverRevision,
        onApply = { choice, depth, revision ->
            selectedModel = choice
            effort = depth
            handoverRevision = revision
            choosingModel = false
        },
        onDismiss = { choosingModel = false })
    if (choosingExecutor && !addingProfile) AlertDialog(
        onDismissRequest = { if (!transferring) choosingExecutor = false },
        title = { Text("Сменить исполнителя") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("После смены API-профиля история останется в чате, доступ к проекту будет сброшен до текста. При передаче терминальному исполнителю будет создана задача с ограниченным контекстом. Секреты, полномочия и «Полный доступ» не передаются.", style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = live == null && !transferring, onClick = { addingProfile = true }) {
                    Text(stringResource(com.dpsmpx.dpai.chatui.R.string.chat_add_api_profile))
                }
                for (profile in profiles) {
                    TextButton(enabled = live == null && !transferring, onClick = {
                        note = ModelsStore.switchProfile(c.id, profile.id)
                        access = ModelsStore.chatAccess(c.id)
                        if (note == null) choosingExecutor = false
                    }) { Text("API · ${profile.name}" + if (p?.id == profile.id) " ✓" else "") }
                }
                for (executor in com.dpsmpx.dpai.core.ids.Executor.entries) {
                    TextButton(enabled = live == null && !transferring && projectForAccess != null, onClick = {
                        val project = c.project ?: return@TextButton
                        transferring = true
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                val chosen = model.selectProject(project)
                                when (chosen) {
                                    is Outcome.Failure -> chosen
                                    is Outcome.Success -> {
                                        val key = com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM,
                                            com.dpsmpx.dpai.core.clock.RandomSource.secure()).next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
                                        val title = c.title.ifBlank { "Продолжение API-чата" }.take(60)
                                        val objective = "Продолжи проектную задачу после явной передачи пользователем.\n" +
                                            com.dpsmpx.dpai.providers.ChatHandoff.prompt(c)
                                        when (val form = com.dpsmpx.dpai.ui.NewTaskForm.command(title, objective, key, executor = executor)) {
                                            is Outcome.Failure -> form
                                            is Outcome.Success -> model.addTask(form.value.copy(earlierChatTokens = c.tokens), projectForAccess)
                                        }
                                    }
                                }
                            }
                            transferring = false
                            when (outcome) {
                                is Outcome.Failure -> note = outcome.diagnostics.first().message
                                is Outcome.Success -> {
                                    choosingExecutor = false
                                    note = "Контекст передан ${executor.title}: задача ${outcome.value.value}. Откройте её в списке CLI-сессий после запуска."
                                }
                            }
                        }
                    }) { Text("CLI · ${executor.title}" + if (projectForAccess == null) " · нужен проект" else "") }
                }
            }
        },
        confirmButton = { TextButton(enabled = !transferring, onClick = { choosingExecutor = false }) { Text("Закрыть") } },
    )
    val imageTypes = p?.let { com.dpsmpx.dpai.providers.ApiChatOptions.imageTypes(it, selectedModel ?: it.model) }.orEmpty()
    val allowPdf = p?.let { com.dpsmpx.dpai.providers.ApiChatOptions.supportsPdf(it, selectedModel ?: it.model) } == true
    val attachments = rememberChatAttachments(c.id.value, com.dpsmpx.dpai.providers.ChatBook.MAX_TEXT,
        c.project?.let { id -> { ChatProjectFiles.api(context.applicationContext, id) } }, imageTypes = imageTypes, allowPdf = allowPdf, agentModel = model.takeIf { live == null && pending == null && !queueUnreadable })
    var sending by remember(c.id.value) { mutableStateOf(false) }
    fun pickProject() {
        choosingAccess = false
        when {
            pending != null || queueUnreadable -> note = "Сначала верните сообщение из очереди в черновик"
            attachments.reading || attachments.hasProjectFiles ->
                note = "Перед сменой проекта завершите чтение и уберите из черновика файлы прежнего проекта"
            else -> pickingTarget = true
        }
    }
    val list = rememberLazyListState()
    val count = c.entries.size + if (live != null) 1 else 0
    val accessFailed = stringResource(R.string.chat_access_failed)
    if (choosingAccess) ApiChatAccessDialog(access, fullAccessName, fullAccessTarget,
        canChange = live == null && !sending,
        canChoosePolicy = fullAccessScope != null,
        canGrant = p != null && selectedModel == null,
        onChooseProject = { pickProject() },
        onChoose = { chosen ->
            if (chosen == ApiChatAccess.FULL) {
                typedFullAccess = ""
                choosingAccess = false
                showFullAccess = true
            } else if (ModelsStore.setChatAccess(c.id, chosen, fullAccessScope)) {
                access = ModelsStore.chatAccess(c.id)
                choosingAccess = false
            } else {
                note = accessFailed
                choosingAccess = false
            }
        },
        onDismiss = { choosingAccess = false },
    )

    if (showFullAccess && fullAccessName != null) AlertDialog(
        onDismissRequest = { if (!authenticating) showFullAccess = false },
        containerColor = MaterialTheme.colorScheme.errorContainer,
        title = { Text(fullAccessTitle) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_warning))
                Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_project, fullAccessName),
                    style = MaterialTheme.typography.titleSmall)
                fullAccessTarget?.let { Text(it) }
                OutlinedTextField(typedFullAccess, { typedFullAccess = it }, singleLine = true,
                    label = { Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_type, fullAccessName)) })
            }
        },
        confirmButton = {
            TextButton(enabled = !authenticating && typedFullAccess == fullAccessName, onClick = {
                val scopeBeforeAuth = ModelsStore.chatFullAccessScope(c.id)
                if (scopeBeforeAuth == null) {
                    note = fullAccessFailed
                    return@TextButton
                }
                authenticating = true
                DeviceConfirm.ask(context, fullAccessTitle, onOk = {
                    val ok = ModelsStore.enableChatFullAccess(c.id, typedFullAccess, scopeBeforeAuth)
                    access = ModelsStore.chatAccess(c.id)
                    authenticating = false
                    if (ok && fullAccess) showFullAccess = false
                    else note = fullAccessFailed
                }, onDenied = { error -> authenticating = false; note = error })
            }) { Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_confirm)) }
        },
        dismissButton = {
            TextButton(enabled = !authenticating, onClick = { showFullAccess = false }) {
                Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_cancel))
            }
        },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
    Column(Modifier.fillMaxSize()) {
        com.dpsmpx.dpai.chatui.ChatHeader(
            title = c.title.ifBlank { "Новый чат" },
            subtitle = listOfNotNull(
                projectForAccess?.let { if (it.root.startsWith("/root/projects/")) it.root.removePrefix("/root/projects/") else fullAccessName }
                    ?: stringResource(if (c.project == null) R.string.chat_attach_project else R.string.chat_switch_project),
                p?.name ?: "профиль удалён", currentModel?.takeIf(String::isNotBlank), effort).joinToString(" · "),
            onBack = onBack,
            onTitle = if (live == null && !sending && !transferring) ({ pickProject() }) else null,
            conversation = c.id.value,
            controls = { close ->
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(enabled = live == null && !sending, onClick = { close(); pickProject() }) {
                        Text(stringResource(if (c.project == null) R.string.chat_attach_project else R.string.chat_switch_project))
                    }
                    if (c.project != null) TextButton(onClick = { close(); choosingAccess = true }) {
                        Text(stringResource(R.string.chat_project_access_summary, stringResource(access.label())))
                    }
                    TextButton(enabled = live == null, onClick = { close(); choosingExecutor = true }) { Text("Исполнитель / контекст") }
                    TextButton(enabled = p != null && live == null, onClick = { close(); choosingModel = true }) {
                        Text(androidx.compose.ui.res.stringResource(R.string.chat_model_effort))
                    }
                }
                if (c.project != null) FlowRow(Modifier.fillMaxWidth()) {
                    if (live != null && access.files) TextButton(onClick = {
                        close()
                        if (!ModelsStore.setChatAccess(c.id, ApiChatAccess.TEXT, fullAccessScope, live.cancel)) note = accessFailed
                        access = ModelsStore.chatAccess(c.id)
                    }) { Text(stringResource(R.string.agent_revoke)) }
                    if (fullAccess) FilterChip(selected = true, onClick = {
                        ModelsStore.revokeChatFullAccess(c.id)
                        access = ModelsStore.chatAccess(c.id)
                        if (access == ApiChatAccess.FULL) note = accessFailed
                    }, label = { Text(stringResource(R.string.chat_full_access_on)) })
                    TextButton(enabled = live == null, onClick = { close(); scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            val choice = projectForAccess?.let(ApiProjectRuntime::choice)
                            if (choice == null) Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.STATE_CONFLICT, "проект удалён")
                            else ApiProjectRuntime.prepare(context, choice)
                        }
                        when (result) {
                            is Outcome.Failure -> note = result.diagnostics.first().message
                            is Outcome.Success -> context.startActivity(MainActivity.workspace(context))
                        }
                    } }) { Text(androidx.compose.ui.res.stringResource(R.string.api_work_open_project)) }
                }
            },
        )
        // Разрешение видно даже при свёрнутых настройках подключения.
        if (fullAccess) Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_on),
            Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        OutputFollow(list, count to live?.text?.length, count - 1)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (c.entries.isEmpty() && live == null) item { Text("Напишите вопрос — ответит ${currentModel ?: "модель"}.", style = MaterialTheme.typography.bodySmall) }
            // Ответы только дописываются в конец: ключ — номер (AI:A-25).
            items(c.entries.size, key = { it }) { i ->
                val entry = c.entries[i]
                val artifacts = c.project?.let { project -> entry.contextScope?.let { ChatArtifactFiles.Api(project, c.id, it) } }
                val poll = entry.poll
                val answer: ((Int?, String) -> Unit)? = if (poll != null && i == c.entries.lastIndex && poll.answer == null &&
                    profiles.firstOrNull { it.id == poll.profile }?.let { ModelsStore.matchesPoll(c, poll, it) } == true) { option, text ->
                    if (!sending) {
                        sending = true
                        scope.launch {
                            try {
                                note = withContext(Dispatchers.IO) { ModelsStore.answerPoll(c.id, poll.id, option, text) }
                                access = ModelsStore.chatAccess(c.id)
                            } finally { sending = false }
                        }
                    }
                } else null
                EntryView(entry, files = artifacts, pollBusy = live != null || sending, onPollAnswer = answer)
            }
            live?.let { r -> item {
                r.handover?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                r.tools?.let { com.dpsmpx.dpai.chatui.ChatToolSummary(it) }
                EntryView(ChatEntry(ChatRole.ASSISTANT, r.text.ifEmpty { "…" }, r.model), streaming = true)
            } }
        }
        pending?.let { item ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(item.problem ?: stringResource(R.string.chat_scheduled),
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = if (item.problem == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    when (val result = ModelsStore.returnToDraft(c.id, item)) {
                        is Outcome.Failure -> note = result.errors.first().message
                        is Outcome.Success -> {
                            val restored = result.value
                            input = restored.question
                            Drafts.set(draftKey, input)
                            attachments.restore(restored.attachments, restored.images, restored.pdfs)
                            if (p == restored.profile) {
                                selectedModel = restored.model
                                effort = restored.effort
                                handoverRevision = restored.handoverRevision
                            }
                            note = null
                        }
                    }
                }) { Text(stringResource(R.string.chat_return_to_draft)) }
            }
        }
        if (queueUnreadable) DiagnosticText(stringResource(R.string.chat_scheduled_unreadable),
            Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        val attachmentProblem = when {
            attachments.images.any { it.mediaType !in imageTypes } -> stringResource(R.string.chat_image_model_required)
            attachments.pdfs.isNotEmpty() && !allowPdf -> stringResource(R.string.chat_pdf_model_required)
            else -> null
        }
        (attachments.error ?: attachmentProblem ?: note)?.let { DiagnosticText(it, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        com.dpsmpx.dpai.chatui.ChatTotalUsage(remember(c) { c.tokens })
        val canCompose = pending == null && !queueUnreadable && !sending
        val last = c.entries.lastOrNull()
        if (canCompose && live == null && input.isEmpty() && attachments.files.isEmpty() &&
            attachments.images.isEmpty() && attachments.pdfs.isEmpty() && last != null) {
            if (last.status == EntryStatus.CANCELLED) {
                val resume = stringResource(R.string.agent_continue_body)
                TextButton(onClick = { input = resume }) { Text(stringResource(R.string.agent_continue)) }
            } else if (last.imported && last.role == ChatRole.USER && c.project != null) {
                val resume = stringResource(R.string.agent_accept_body)
                TextButton(onClick = {
                    input = if (last.contextScope == access.scope(requireNotNull(c.project).value)) resume else last.text
                }) { Text(stringResource(R.string.agent_accept)) }
            }
        }
        com.dpsmpx.dpai.chatui.ChatComposer(
            voiceKey = draftKey,
            value = pending?.submission?.question ?: input, onValueChange = { if (canCompose) input = it }, canEdit = canCompose,
            canSend = canCompose && p != null && !attachments.reading && attachmentProblem == null,
            queued = live != null, hasAttachments = attachments.files.isNotEmpty() || attachments.images.isNotEmpty() || attachments.pdfs.isNotEmpty(),
            onStop = live?.let { { ModelsStore.stop(c.id, it.cancel) } },
            onAttach = if (canCompose && !attachments.reading) attachments.pick else null,
            attachments = {
                ChatAttachmentChips(attachments, enabled = canCompose, files = pending?.submission?.attachments ?: attachments.files,
                    images = pending?.submission?.images ?: attachments.images, pdfs = pending?.submission?.pdfs ?: attachments.pdfs)
            },
            onSend = {
                if (!canCompose || sending || attachments.reading || attachmentProblem != null) return@ChatComposer
                val profile = p ?: return@ChatComposer
                val project = c.project
                val draft = input
                val chosen = Triple(selectedModel, effort, handoverRevision)
                val files = attachments.files
                val images = attachments.images
                val pdfs = attachments.pdfs
                val after = live?.cancel
                val selectedAccess = access
                sending = true
                attachments.error = null
                scope.launch {
                    try {
                        val prepared = withContext(Dispatchers.IO) {
                            val place = if (after != null && project != null && selectedAccess.files)
                                ChatProjectFiles.api(context.applicationContext, project) else Outcome.success(null)
                            when (place) {
                                is Outcome.Failure -> place
                                is Outcome.Success -> {
                                    val workspace = place.value
                                    val message = if (workspace == null) attachments.message(draft)
                                    else attachments.message(draft) { Outcome.success(workspace) }
                                    message.map { it to workspace }
                                }
                            }
                        }
                        note = when (prepared) {
                            is Outcome.Failure -> prepared.diagnostics.first().message
                            is Outcome.Success -> {
                                val (text, place) = prepared.value
                                val message = ApiChatSubmission(draft, text, files, profile, project, chosen.first, chosen.second, chosen.third,
                                    images.firstOrNull(), pdfs.firstOrNull(), images.drop(1), pdfs.drop(1))
                                withContext(Dispatchers.IO) { ModelsStore.send(c.id, message, after, place, expectedAccess = selectedAccess) }
                            }
                        }
                        access = ModelsStore.chatAccess(c.id)
                        if (note == null) {
                            input = ""
                            Drafts.set(draftKey, "")
                            attachments.clear()
                        }
                    } finally { sending = false }
                }
            },
        )
    }

}

@Composable
private fun EntryView(e: ChatEntry, streaming: Boolean = false, files: ChatArtifactFiles? = null,
                      pollBusy: Boolean = false, onPollAnswer: ((Int?, String) -> Unit)? = null) {
    com.dpsmpx.dpai.chatui.ChatMessageView(
        line = com.dpsmpx.dpai.chatui.ChatMessage(e.text, "", mine = e.role == ChatRole.USER, work = e.chatWork), author = e.model,
        streaming = streaming, failed = e.status == EntryStatus.FAILED || e.status == EntryStatus.REFUSED,
        metadata = listOfNotNull(e.note),
        poll = e.poll?.let { poll ->
            { com.dpsmpx.dpai.chatui.ChatPollCard(poll.id.value, poll.question.text, poll.question.options,
                if (poll.question.allowText) com.dpsmpx.dpai.core.chat.PollQuestion.MAX_ANSWER else 0,
                poll.answer, pollBusy, onPollAnswer) }
        },
        attachment = if (e.images.isEmpty()) null else ({ Column { e.images.forEach { picture -> ChatPicture(picture) } } }),
        artifacts = { rendered -> if (files != null && (e.status == EntryStatus.OK || e.status == EntryStatus.LENGTH)) ChatArtifactCards(files, rendered) },
    )
}

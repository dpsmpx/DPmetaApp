package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.ChatPollCard
import com.dpsmpx.dpai.core.chat.PollQuestion
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.app.data.AskSession
import com.dpsmpx.dpmeta.app.screens.AskActions

/**
 * «Спросить Claude» (F-21): модель API-профиля Anthropic из «AI» отвечает о состоянии
 * экосистемы, читая срез инструментами; ответ потоком, под ним — расход токенов. Файл
 * репозитория и файлы с устройства уходят только вместе с вопросом автора.
 * История — на телефоне, зашифрованно. Действий отсюда нет.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun AskScreen(nav: Nav.Ask, hasSnapshot: Boolean, projects: List<String>, loader: Loader, askProfileDialog: AskProfileDialog?, onBack: () -> Unit) {
    LaunchedEffect(Unit) { loader.askOpen() }
    var profiles by remember { mutableStateOf<List<AskActions.Profile>?>(null) }
    LaunchedEffect(Unit) { loader.askProfiles { profiles = it } }
    val saved = AskSession.saved
    val running = AskSession.running
    val pending = saved?.queued
    val saving = AskSession.saving
    var addingProfile by remember(nav) { mutableStateOf(false) }
    var refreshingProfiles by remember(nav) { mutableStateOf(false) }
    val canChoose = running == null && pending == null && !saving && !refreshingProfiles
    val ready = profiles.orEmpty().filter { it.hasKey }
    val profile = ready.firstOrNull { it.id == saved?.profile } ?: ready.firstOrNull()
    var models by remember(profile?.id) { mutableStateOf<Outcome<List<AskActions.Model>>?>(null) }
    LaunchedEffect(profile?.id) { profile?.let { p -> loader.askModels(p.id) { models = it } } }
    val modelIds = (models as? Outcome.Success)?.value?.map { it.id }.orEmpty()
    val model = saved?.model?.takeIf { saved.profile == profile?.id && (modelIds.isEmpty() || it in modelIds) }
        ?: AskActions.DEFAULT_MODEL.takeIf { modelIds.isEmpty() || it in modelIds }
        ?: profile?.model?.takeIf { it.isNotBlank() }
        ?: modelIds.firstOrNull()
        ?: AskActions.DEFAULT_MODEL
    val effort = saved?.effort
    var pickModel by remember { mutableStateOf(false) }
    val draftKey = "pult:${Nav.encode(nav)}"
    var asking by rememberSaveable(draftKey) { mutableStateOf(com.dpsmpx.dpai.ui.ChatDrafts.get(draftKey).orEmpty()) }
    androidx.compose.runtime.SideEffect { com.dpsmpx.dpai.ui.ChatDrafts.set(draftKey, asking) }
    var submissionProblem by remember(draftKey) { mutableStateOf<String?>(null) }
    var checkingPoll by remember(draftKey) { mutableStateOf(false) }
    val openPoll = saved?.openPoll()?.takeIf { poll -> ready.any { it.id == poll.profile.value && it.binding == poll.binding } }
    var clearing by remember { mutableStateOf(false) }
    var withFile by rememberSaveable(nav) { mutableStateOf(nav.path != null) }
    var selectedFiles by remember(draftKey) { mutableStateOf<List<AskActions.AttachedDocument>>(emptyList()) }
    var attachmentProblem by remember(draftKey) { mutableStateOf<String?>(null) }
    var file by remember(nav) { mutableStateOf<Outcome<String>?>(null) }
    LaunchedEffect(nav) { if (nav.project != null && nav.path != null) loader.document(nav.project, nav.path) { file = it } }
    val fileText = (file as? Outcome.Success)?.value
    val fileWhy = fileText?.let(AskActions::fileRefusal)
    val documentPath = nav.path?.takeIf { withFile }
    val includeDocument = documentPath != null
    val fromDocument = if (documentPath != null && fileText != null && fileWhy == null) {
        AskActions.AttachedDocument("${nav.project}:$documentPath", documentPath, fileText)
    } else null
    val attached = listOfNotNull(fromDocument) + selectedFiles
    val canCompose = pending == null && !saving
    val room = com.dpsmpx.dpai.files.ChatAttachments.MAX_FILES - selectedFiles.size - if (includeDocument) 1 else 0
    fun addAttachments(incoming: List<AskActions.AttachedDocument>, problems: List<String>) {
        if (pending != null) return
        var next = selectedFiles
        val errors = problems.toMutableList()
        for (document in incoming) {
            if (document == fromDocument || document in next) continue
            val expanded = next + document
            val problem = AskActions.attachmentsRefusal(listOfNotNull(fromDocument) + expanded)
            if (problem == null) next = expanded else errors += "${document.source} — $problem"
        }
        selectedFiles = next
        attachmentProblem = errors.distinct().joinToString("\n").ifEmpty { null }
    }
    val picker = rememberAskDevicePicker(draftKey, room, pending == null, ::addAttachments)
    var chooseAttachmentSource by remember(draftKey, projects) { mutableStateOf(false) }
    var chooseProjectFiles by remember(draftKey, projects) { mutableStateOf(false) }
    if (chooseAttachmentSource && pending == null && projects.isNotEmpty()) com.dpsmpx.dpai.chatui.ChatAttachmentSource(
        onProject = { chooseAttachmentSource = false; chooseProjectFiles = true },
        onDevice = { chooseAttachmentSource = false; picker.pick() },
        onDismiss = { chooseAttachmentSource = false },
    )
    if (chooseProjectFiles && pending == null && projects.isNotEmpty()) androidx.compose.runtime.key(draftKey, projects) {
        AskProjectAttachmentPicker(projects, nav.project, room, loader, ::addAttachments) { chooseProjectFiles = false }
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val entries = saved?.entries.orEmpty()
    LaunchedEffect(entries.size, running != null) { if (entries.isNotEmpty() || running != null) list.animateScrollToItem(entries.size + 1) }
    if (addingProfile && askProfileDialog != null) {
        askProfileDialog({ id, selectedModel ->
            refreshingProfiles = true
            AskSession.choose(id, selectedModel, null)
            loader.askProfiles {
                profiles = it
                refreshingProfiles = false
            }
        }, { addingProfile = false })
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Новый разговор?") },
            text = { Text(if (pending == null) "Прежние вопросы и ответы сотрутся с телефона. Вернуть их нельзя."
                else "Переписка и отложенный вопрос будут удалены с телефона.") },
            confirmButton = { TextButton(enabled = !saving, onClick = { clearing = false; AskSession.clear() }) { Text("Стереть", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("Отмена") } },
        )
    }
    Column(Modifier.fillMaxSize()) {
        com.dpsmpx.dpai.chatui.ChatHeader(
            title = "Спросить Claude",
            subtitle = profile?.let { "${it.name} · $model" },
            onBack = onBack,
            controls = { close ->
                Text(androidx.compose.ui.res.stringResource(com.dpsmpx.dpai.chatui.R.string.chat_access_pult),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
                if (saved != null && ready.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (ready.size > 1) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (p in ready) {
                                    FilterChip(
                                        selected = p.id == profile?.id, enabled = canChoose, onClick = { AskSession.choose(p.id, null, effort) },
                                        label = { ProfileName(p.name, p.color) },
                                    )
                                }
                            }
                        }
                        TextButton(enabled = canChoose, onClick = { pickModel = !pickModel }) { Text("Модель: $model " + if (pickModel) "▴" else "▾") }
                        if (pickModel) {
                            when (val m = models) {
                                null -> Text("Читаю список моделей…", style = MaterialTheme.typography.bodySmall)
                                is Outcome.Failure -> Text("Список моделей не получен: ${m.errors.first().message}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                is Outcome.Success -> for (x in m.value) {
                                    Row(Modifier.fillMaxWidth().toggleable(value = x.id == model, enabled = canChoose, role = Role.RadioButton) { AskSession.choose(profile?.id, x.id, effort); pickModel = false }.padding(vertical = 4.dp)) {
                                        Text((if (x.id == model) "● " else "○ ") + (x.name?.let { "$it (${x.id})" } ?: x.id), style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        Text("Глубина ответа", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = effort == null, enabled = canChoose, onClick = { AskSession.choose(profile?.id, model, null) }, label = { Text("как у модели") })
                            for (e in AskActions.EFFORTS) FilterChip(selected = effort == e, enabled = canChoose, onClick = { AskSession.choose(profile?.id, model, e) }, label = { Text(e) })
                        }
                    }
                }
                if (askProfileDialog != null && profiles != null && saved != null) {
                    TextButton(enabled = canChoose, onClick = { close(); addingProfile = true }) {
                        Text(androidx.compose.ui.res.stringResource(com.dpsmpx.dpai.chatui.R.string.chat_add_api_profile))
                    }
                }
                if (entries.isNotEmpty() || pending != null) {
                    TextButton(enabled = !saving, onClick = { close(); clearing = true }) { Text("Новый разговор") }
                }
            },
        )
        LazyColumn(Modifier.weight(1f), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "head") {
                AskSession.problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                when {
                    saved == null && AskSession.problem != null -> Unit
                    profiles == null || saved == null -> Text("Читаю профили и историю…", style = MaterialTheme.typography.bodySmall)
                    ready.isEmpty() -> Text("Нет API-профиля Anthropic с ключом.", style = MaterialTheme.typography.bodySmall)
                }
                if (!hasSnapshot) Text("Нет среза состояния проекта.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            items(entries.size, key = { "e:$it:${entries[it].at}" }) { i ->
                val e = entries[i]
                val poll = e.poll
                val sendAnswer: ((Int?, String) -> Unit)? = if (poll != null && openPoll?.id == poll.id) {
                    { option, answer ->
                        if (!checkingPoll) {
                            checkingPoll = true
                            loader.askAnswerPoll(poll.id, option, answer) { result ->
                                submissionProblem = (result as? Outcome.Failure)?.errors?.first()?.message
                                checkingPoll = false
                            }
                        }
                    }
                } else null
                com.dpsmpx.dpai.chatui.ChatMessageView(
                    com.dpsmpx.dpai.chatui.ChatMessage(e.text, "", mine = e.user, work = e.chatWork), failed = e.failed, author = e.model,
                    metadata = buildList {
                        e.files.forEach { add("Файл: ${it.source}") }
                        e.note?.let { add(it) }
                    },
                    poll = poll?.let { question ->
                        { ChatPollCard(question.id.value, question.question.text, question.question.options,
                            if (question.question.allowText) PollQuestion.MAX_ANSWER else 0, question.answer,
                            running != null || saving || checkingPoll, sendAnswer) }
                    },
                    artifacts = { rendered ->
                        val question = entries.getOrNull(i - 1)
                        val documents = remember(e, question, rendered) { AskActions.artifacts(e, question, rendered) }
                        for (document in documents) com.dpsmpx.dpai.chatui.ChatArtifactCard(AskArtifactFile(document))
                    },
                )
            }
            item(key = "running") {
                running?.let { r ->
                    r.step?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                    com.dpsmpx.dpai.chatui.ChatMessageView(com.dpsmpx.dpai.chatui.ChatMessage(r.text.ifEmpty { "…" }, ""), author = r.model, streaming = true)
                }
            }
        }

        if (pending != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(AskSession.queueProblem ?: "Отправится после текущего ответа", style = MaterialTheme.typography.labelSmall)
                    if (pending.files.isNotEmpty()) Text(pending.files.joinToString { it.source },
                        maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                }
                TextButton(enabled = !saving, onClick = {
                    AskSession.returnToDraft(pending) { result ->
                        when (result) {
                            is Outcome.Failure -> submissionProblem = result.errors.first().message
                            is Outcome.Success -> {
                                val q = result.value
                                asking = q.question
                                com.dpsmpx.dpai.ui.ChatDrafts.set(draftKey, q.question)
                                selectedFiles = q.files
                                withFile = false
                                attachmentProblem = null
                                submissionProblem = null
                            }
                        }
                    }
                }) { Text("Вернуть в черновик") }
            }
        } else if (includeDocument) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(
                    "Файл: ${nav.project}:${nav.path}" + when {
                        file == null -> " — читаю…"
                        file is Outcome.Failure -> " — не прочитан"
                        fileWhy != null -> " — $fileWhy"
                        else -> " (${fileText?.length ?: 0} знаков)"
                    },
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                    color = if (file is Outcome.Failure || fileWhy != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
                TextButton(enabled = !saving && !picker.reading, onClick = { withFile = false }) { Text("Убрать") }
            }
        }
        submissionProblem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        val limitProblem = AskActions.attachmentsRefusal(attached)
        (limitProblem ?: attachmentProblem)?.let {
            Text(it, Modifier.heightIn(max = 80.dp).verticalScroll(rememberScrollState()),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        val filesReady = (!includeDocument || fromDocument != null) && limitProblem == null
        saved?.let { com.dpsmpx.dpai.chatui.ChatTotalUsage(remember(it) { it.tokens }) }
        com.dpsmpx.dpai.chatui.ChatComposer(
            voiceKey = draftKey,
            value = pending?.question ?: asking, onValueChange = { if (canCompose) asking = it }, canEdit = canCompose,
            canSend = canCompose && !picker.reading && !refreshingProfiles && profile != null && saved != null && filesReady, queued = running != null,
            onAttach = if (canCompose && saved != null && !picker.reading && room > 0) {
                { if (projects.isEmpty()) picker.pick() else chooseAttachmentSource = true }
            } else null,
            attachments = {
                if (picker.reading) Text("Читаю вложения…", style = MaterialTheme.typography.labelSmall)
                if (pending == null && selectedFiles.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (document in selectedFiles) FilterChip(
                            selected = true, enabled = canCompose && !picker.reading,
                            onClick = { selectedFiles = selectedFiles - document; attachmentProblem = null },
                            label = { Text(document.source + " ✕", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            },
            onStop = if (running != null) ({ AskSession.stop() }) else null,
            onSend = {
                val p = profile ?: return@ChatComposer
                val prompt = AskActions.Prompt(p.id, model, effort, asking, attached, p.binding)
                loader.askSend(prompt, running?.id) { result ->
                    when (result) {
                        is Outcome.Failure -> submissionProblem = result.errors.first().message
                        is Outcome.Success -> {
                            asking = ""
                            com.dpsmpx.dpai.ui.ChatDrafts.set(draftKey, null)
                            withFile = false
                            selectedFiles = emptyList()
                            attachmentProblem = null
                            submissionProblem = null
                        }
                    }
                }
            },
        )
    }

}

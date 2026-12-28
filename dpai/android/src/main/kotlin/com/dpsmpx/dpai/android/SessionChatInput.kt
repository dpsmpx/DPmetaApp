package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.orchestrator.QueuedMessages
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.ui.SessionScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ввод внизу чата (D-59, D-60): сообщение в сессию — сразу, если ход не
 * идёт; во время хода — в очередь задачи: ход, рассуждения и фоновые
 * процессы сессии не прерываются, сообщение уходит в ту же сессию после
 * хода. Остановка, свежая сессия, модель и усилие — здесь же.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ChatInput(screen: SessionScreen, model: DemoModel, maxHeight: androidx.compose.ui.unit.Dp) {
    val scope = rememberCoroutineScope()
    val keys = remember { com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM, com.dpsmpx.dpai.core.clock.RandomSource.secure()) }
    // Черновик — по сессии и вне окна: смена вкладки или сессии его не теряет (AI:A-13).
    val draftKey = Drafts.chat(screen.session.value)
    val restored by Drafts.chatRestored.collectAsState()
    var text by remember(draftKey, restored) { mutableStateOf(Drafts.get(draftKey).orEmpty()) }
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var contextProject by remember(screen.session) { mutableStateOf<com.dpsmpx.dpai.ui.ProjectEntry?>(null) }
    var choosingContext by remember(screen.session) { mutableStateOf(false) }
    val source = contextProject
    val attachments = rememberChatAttachments(screen.session.value, com.dpsmpx.dpai.notifications.UserRequest.MAX_TEXT,
        screen.task?.let { task -> {
            if (source == null) ChatProjectFiles.session(app, model, screen.session, task)
            else ChatProjectFiles.api(app, source.project).then { place ->
                if (place.project == source) Outcome.success(place)
                else Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.STATE_CONFLICT, "проект изменился, выберите заново")
            }
        } }, allowProjectReferences = true, snapshotOnly = source != null,
        session = screen, agentModel = model,
        copyDevice = screen.task?.let { task -> { place, file, existing, cancelled ->
            place.importDevice(app, model, screen.session, task, file, existing, cancelled)
        } })
    if (choosingContext) {
        val controller = Controller.get(app.filesDir)
        ChatTargetPicker(controller, source ?: controller.projects().projects.firstOrNull { it.project == screen.project },
            onPick = { project ->
                choosingContext = false
                if (!attachments.hasProjectFiles && !attachments.reading) contextProject = project.takeUnless { it.project == screen.project }
            }, onDismiss = { choosingContext = false }, registeredOnly = true)
    }
    var modelName by remember(screen.session) { mutableStateOf("") }
    var effort by remember(screen.session) { mutableStateOf("") }
    var params by remember(screen.session) { mutableStateOf(false) }
    var showQueue by remember(screen.session) { mutableStateOf(false) }
    var showQueueArchives by remember(screen.session) { mutableStateOf(false) }
    if (showQueueArchives) screen.task?.let { task ->
        QueueArchivesDialog(screen.session, task, model) { showQueueArchives = false }
    }
    var confirmQueueRecovery by remember(screen.session) { mutableStateOf<String?>(null) }
    var status by remember(screen.session) { mutableStateOf<String?>(null) }
    var busy by remember(screen.session) { mutableStateOf(false) }
    val canSend = com.dpsmpx.dpai.ui.SessionAction.SEND in screen.actions
    val running = com.dpsmpx.dpai.ui.SessionAction.STOP in screen.actions
    val fresh = com.dpsmpx.dpai.ui.SessionAction.FRESH in screen.actions
    val afterCurrent = canSend && !fresh
    fun send(c: (String) -> Outcome<Command>, onCommit: () -> Unit = {}, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        attachments.error = null
        val key = keys.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
        scope.launch {
            try {
                val later = CompletableDeferred<Outcome<Any?>>()
                val accepted = withContext(Dispatchers.IO) {
                    c(key).then { command ->
                        model.command(command, onLater = { result ->
                            if (result.isSuccess) onCommit()
                            later.complete(result)
                        }).also { result -> if (result.isSuccess) onCommit() }
                    }
                }
                val result = if (Answers.queued(accepted)) {
                    status = accepted.diagnostics.first().message
                    later.await()
                } else accepted
                status = when (result) {
                    is Outcome.Success -> null.also { after() }
                    is Outcome.Failure -> "Не принято: ${result.diagnostics.first().message}"
                }
            } finally { busy = false }
        }
    }
    fun submit(fresh: Boolean) {
        if (screen.queueUnavailable) return
        val draft = text
        val name = modelName.ifEmpty { null }
        val depth = effort.ifEmpty { null }
        send({ key -> when (val message = attachments.cliSubmission(draft) { place, entries ->
            verifyChatReferences(app, place, entries)
        }) {
            is Outcome.Failure -> message
            is Outcome.Success -> Outcome.success(Command.SendToSession(
                screen.session, message.value.text.takeIf { it.isNotBlank() }, name, depth, fresh = fresh, key = key,
                afterCurrent = !fresh && afterCurrent, fileBinding = message.value.binding))
        } }) { text = ""; Drafts.set(draftKey, null); attachments.clear() }
    }
    val recovery = screen.queueRecovery
    if (showQueue && confirmQueueRecovery == null) {
        val revision = remember(screen.queued) { QueuedMessages.revision(screen.queued) }
        val canRestore = text.isBlank() && attachments.files.isEmpty() && !attachments.reading
        AlertDialog(
            onDismissRequest = { showQueue = false },
            title = { Text(stringResource(R.string.cli_queue_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    status?.let { DiagnosticText(it, style = MaterialTheme.typography.labelSmall) }
                    if (screen.queueUnavailable) {
                        Text(stringResource(R.string.cli_queue_unavailable), color = MaterialTheme.colorScheme.error)
                        if (recovery != null) {
                            if (recovery.rawOnly) {
                                Text(stringResource(R.string.cli_queue_recovery_raw))
                                Text(stringResource(R.string.cli_queue_recovery_raw_sizes,
                                    recovery.rawSizes.getOrNull(0)?.toString() ?: "—",
                                    recovery.rawSizes.getOrNull(1)?.toString() ?: "—",
                                    recovery.rawSizes.getOrNull(2)?.toString() ?: "—"),
                                    style = MaterialTheme.typography.labelSmall)
                            } else Text(pluralStringResource(R.plurals.cli_queue_recovery_summary, recovery.messages.size, recovery.messages.size))
                            LazyColumn(Modifier.heightIn(max = 240.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(recovery.messages.size) { index ->
                                    val message = recovery.messages[index]
                                    Column {
                                        Text(Redactor.STANDARD.redact(message.text))
                                        message.fileBinding?.let { binding ->
                                            Text(stringResource(R.string.cli_queue_recovery_links, binding.paths.size),
                                                style = MaterialTheme.typography.labelSmall)
                                        }
                                        if (canRestore && message.fileBinding == null) {
                                            TextButton(enabled = !busy, onClick = {
                                                text = message.text
                                                Drafts.set(draftKey, message.text)
                                                modelName = message.model.orEmpty()
                                                effort = message.effort.orEmpty()
                                            }) { Text(stringResource(R.string.cli_queue_recovery_copy)) }
                                        }
                                    }
                                }
                            }
                            if (running) Text(stringResource(R.string.cli_queue_recovery_wait))
                            TextButton(enabled = !busy && !running, onClick = { confirmQueueRecovery = recovery.revision }) {
                                Text(stringResource(R.string.cli_queue_recovery_archive))
                            }
                        } else Text(stringResource(R.string.cli_queue_recovery_unreadable))
                    } else if (screen.queued.isEmpty()) Text(stringResource(R.string.cli_queue_empty))
                    LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(screen.queued.size) { index ->
                            val message = screen.queued[index]
                            Column {
                                Text(Redactor.STANDARD.redact(message.text), maxLines = 5, overflow = TextOverflow.Ellipsis)
                                message.fileBinding?.let { binding ->
                                    Text(stringResource(R.string.cli_queue_bound_files, binding.paths.size),
                                        style = MaterialTheme.typography.labelSmall)
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    fun withdraw(restore: Boolean) {
                                        send({ key -> Outcome.success(Command.WithdrawQueuedMessage(screen.session, revision, index, key)) },
                                            onCommit = { if (restore) Drafts.restoreChat(draftKey, message.text) }) {
                                            if (restore) {
                                                modelName = message.model.orEmpty()
                                                effort = message.effort.orEmpty()
                                                showQueue = false
                                            }
                                        }
                                    }
                                    if (canRestore && message.fileBinding == null) TextButton(enabled = !busy, onClick = { withdraw(true) }) {
                                        Text(stringResource(R.string.chat_return_to_draft))
                                    }
                                    TextButton(enabled = !busy, onClick = { withdraw(false) }) {
                                        Text(stringResource(R.string.cli_queue_withdraw))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showQueue = false }) { Text(stringResource(R.string.cli_queue_close)) } },
        )
    }
    confirmQueueRecovery?.let { revision ->
        AlertDialog(
            onDismissRequest = { confirmQueueRecovery = null },
            title = { Text(stringResource(R.string.cli_queue_recovery_title)) },
            text = { Text(stringResource(R.string.cli_queue_recovery_confirm)) },
            confirmButton = {
                TextButton(enabled = !busy && !running && recovery?.revision == revision, onClick = {
                    confirmQueueRecovery = null
                    send({ key -> Outcome.success(Command.AcknowledgeQueueRecovery(screen.session, revision, key)) }) {
                        showQueue = false
                    }
                }) { Text(stringResource(R.string.cli_queue_recovery_archive)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmQueueRecovery = null }) { Text(stringResource(R.string.cli_queue_close)) }
            },
        )
    }
    // «■» — с подтверждением и с тем, как продолжить (аудит удобства, A-13): одно касание ставило задачу на паузу.
    var confirmStop by remember(screen.session) { mutableStateOf(false) }
    if (params) {
        AlertDialog(
            onDismissRequest = { params = false },
            title = { Text("Модель и усилие") },
            text = {
                FlowRow(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Параметры — текущего исполнителя; длинный список не вытесняет ввод и остановку.
                    for (m in listOf("") + com.dpsmpx.dpai.ui.ExecutorOptions.models(screen.executor)) {
                        androidx.compose.material3.FilterChip(selected = modelName == m, onClick = { modelName = m }, label = { Text(m.ifEmpty { "модель задачи" }) })
                    }
                    for (e in com.dpsmpx.dpai.ui.ExecutorOptions.efforts(screen.executor).let { if (it.isEmpty()) it else listOf("") + it }) {
                        androidx.compose.material3.FilterChip(selected = effort == e, onClick = { effort = e }, label = { Text(e.ifEmpty { "усилие задачи" }) })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { params = false }) { Text("Готово") } },
        )
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Остановить ход?") },
            text = { Text("Ход остановится, задача встанет на паузу. Продолжить — «Продолжить» в листе задачи («⚙») или сообщением сюда.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    send({ k -> Outcome.success(Command.StopSession(screen.session, k)) })
                }) { Text("Остановить", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Отмена") } },
        )
    }
    Column {
        if (source != null) TextButton(enabled = !busy && !attachments.reading && !attachments.hasProjectFiles,
            onClick = { contextProject = null }) { Text("Только снимки из ${source.root} · вернуть проект задачи") }
        (attachments.error ?: status)?.let { DiagnosticText(it, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        com.dpsmpx.dpai.chatui.ChatComposer(
            voiceKey = draftKey,
            value = text, onValueChange = { text = it; Drafts.set(draftKey, it) }, canEdit = canSend && !busy, canSend = canSend && !busy && !attachments.reading && !screen.queueUnavailable,
            queued = afterCurrent, maxHeight = maxHeight, hasAttachments = attachments.files.isNotEmpty(),
            onAttach = attachments.pick.takeIf { canSend && !busy && !attachments.reading },
            attachments = { ChatAttachmentChips(attachments, enabled = !busy) },
            placeholder = if (canSend) null else screen.noSend,
            onStop = if (running && !busy) ({ confirmStop = true }) else null,
            onSend = { submit(false) },
            actions = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (screen.queueUnavailable || screen.queued.isNotEmpty()) TextButton(enabled = !busy, onClick = { showQueue = true }) {
                        Text(if (screen.queueUnavailable) stringResource(R.string.cli_queue_problem)
                            else stringResource(R.string.cli_queue_count, screen.queued.size))
                    }
                    if (screen.task != null) TextButton(enabled = !busy, onClick = { showQueueArchives = true }) {
                        Text(stringResource(R.string.cli_queue_archives))
                    }
                    if (screen.task != null) TextButton(enabled = !busy && !attachments.reading && !attachments.hasProjectFiles,
                        onClick = { choosingContext = true }) { Text("Проект для вложений") }
                    val tunable = com.dpsmpx.dpai.ui.ExecutorOptions.models(screen.executor).isNotEmpty() || com.dpsmpx.dpai.ui.ExecutorOptions.efforts(screen.executor).isNotEmpty()
                    if (tunable) TextButton(onClick = { params = true }) { Text("Модель и усилие") }
                    if (fresh) TextButton(enabled = !busy && !attachments.reading && !screen.queueUnavailable, onClick = { submit(true) }) { Text("Свежая сессия") }
                }
            },
        )
    }

}

package com.dpsmpx.dpai.android

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.ui.RequestCard
import com.dpsmpx.dpai.ui.SessionScreen
import com.dpsmpx.dpai.ui.Tone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SessionPane(screen: SessionScreen?, model: DemoModel, events: Boolean, requests: List<RequestCard> = emptyList(),
                        onBack: () -> Unit, onRename: () -> Unit, onExecutor: () -> Unit, onTask: () -> Unit, onEvents: () -> Unit) {
    if (screen == null) {
        Column(Modifier.fillMaxSize()) {
            com.dpsmpx.dpai.chatui.ChatHeader("Чат", onBack = onBack)
            Box(Modifier.weight(1f).fillMaxWidth()) { CircularProgressIndicator(Modifier.align(Alignment.Center)) }
        }
        return
    }
    // Чат сессии (D-59): все сообщения задачи в одной ленте, ввод внизу, управление ходом; имя и состояние — в заголовке (D-61).
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    val ids = remember { com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM, com.dpsmpx.dpai.core.clock.RandomSource.secure()) }
    var answering by remember(screen.session) { mutableStateOf(false) }
    var pollProblem by remember(screen.session) { mutableStateOf<String?>(null) }
    val shown = if (events) screen.timeline.size else screen.chat.size

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    val inputMax = maxHeight - 56.dp
    Column(Modifier.fillMaxSize()) {
        com.dpsmpx.dpai.chatui.ChatHeader(
            title = SessionNames.name(androidx.compose.ui.platform.LocalContext.current, screen.task) ?: screen.title ?: "Чат",
            subtitle = screen.executor.title, onBack = onBack, onTitle = onRename.takeIf { screen.task != null },
            status = { StatusDot(screen.status) },
            conversation = screen.session.value,
            controls = { close ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (screen.task != null) {
                        TextButton(onClick = { close(); onExecutor() }) { Text("Исполнитель / контекст") }
                        TextButton(onClick = { close(); onTask() }) { Text("Лист задачи") }
                    }
                    TextButton(onClick = { close(); onEvents() }) { Text(if (events) "Чат" else "События") }
                }
                SessionExtras(screen, model)
                Text(androidx.compose.ui.res.stringResource(com.dpsmpx.dpai.chatui.R.string.chat_access_cli),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp))
            },
        )

        // Ждущий запрос задачи — закреплён над лентой (AI:A-7): все варианты сразу, без поиска вкладки «Запросы».
        val waiting = requests.filter { it.task != null && it.task == screen.task }
        if (waiting.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 4.dp)) {
                for (r in waiting) RequestItem(model, r)
            }
        }
        OutputFollow(list, Triple(screen.session, shown, events), shown)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // Расход и строка состояния — мелко в начале ленты, а не над ней (D-61).
            item {
                // Сессия ревью (D-73) — с ролью: она только читает, её не продолжают запросом.
                screen.line?.let { l -> Text(listOfNotNull(l.review, l.state, l.next).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (events) screen.usage?.let { Text("Расход: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (events) {
                // Ключи по содержимому (AI:A-25): обрезка начала ленты не перерисовывает её целиком.
                val keys = contentKeys(screen.timeline) { "${it.time}|${it.text.hashCode()}" }
                items(screen.timeline.size, key = { "t:${keys[it]}" }) { i ->
                    val e = screen.timeline[i]
                    Row {
                        Text(e.time, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(64.dp))
                        Text(e.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            } else {
                if (screen.chat.isEmpty()) item { Text("Сообщений пока нет: лента пишется с этой версии приложения.", style = MaterialTheme.typography.bodySmall) }
                val keys = contentKeys(screen.chat) { "${it.time}|${it.mine}|${it.event}|${it.thinking}|${it.assistantSession?.value}|${it.text.hashCode()}|${it.work.hashCode()}|${it.poll?.id?.value}" }
                items(screen.chat.size, key = { "c:${keys[it]}" }) { i ->
                    val line = screen.chat[i]
                    val poll = line.poll
                    val onAnswer: ((Int?, String) -> Unit)? = if (poll != null && poll.id == screen.openPoll) {
                        { option, text ->
                            if (!answering) {
                                answering = true
                                pollProblem = null
                                val key = ids.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
                                scope.launch {
                                    try {
                                        val later = CompletableDeferred<Outcome<Any?>>()
                                        val immediate = withContext(Dispatchers.IO) {
                                            model.command(Command.AnswerChatPoll(screen.session, poll.id, option, text.takeIf { option == null }, key),
                                                onLater = { later.complete(it) })
                                        }
                                        val result = if (Answers.queued(immediate)) later.await() else immediate
                                        pollProblem = (result as? Outcome.Failure)?.errors?.firstOrNull()?.message
                                    } finally { answering = false }
                                }
                            }
                        }
                    } else null
                    com.dpsmpx.dpai.chatui.ChatMessageView(
                        com.dpsmpx.dpai.chatui.ChatMessage(line.text, line.time, line.mine, line.thinking, line.event, line.here, line.work),
                        author = poll?.executor?.title ?: screen.executor.title.takeIf { line.here },
                        poll = poll?.let {
                            { com.dpsmpx.dpai.chatui.ChatPollCard(it.id.value, it.question.text, it.question.options,
                                if (it.question.allowText) com.dpsmpx.dpai.core.chat.PollQuestion.MAX_ANSWER else 0,
                                it.answer, answering, onAnswer) }
                        },
                        artifacts = { rendered ->
                            val task = screen.task
                            val session = line.assistantSession
                            if (task != null && session != null) ChatArtifactCards(ChatArtifactFiles.Cli(model, session, task), rendered)
                        },
                    )
                }
            }
            // Ход идёт (D-59): одной строкой — медленно крутящийся кружок и «работает N мин»; без инструментов и команд.
            if (screen.live != null || screen.workingFor != null) {
                item { WorkingLine(screen.workingFor) }
            }
        }
        HorizontalDivider()
        pollProblem?.let { DiagnosticText(it, Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
        if (!events) com.dpsmpx.dpai.chatui.ChatTotalUsage(screen.chatTokens)
        ChatInput(screen, model, inputMax)
    }
    }
}

/**
 * Мелкие кнопки в начале ленты (D-61 — место чату): что видел Claude в
 * последнем ходе (окно «Контекст», ТЗ, §74) и «Перенести» (D-77): ход
 * останавливается с handoff, следующая сессия — на другом слоте.
 */
@Composable
private fun SessionExtras(screen: SessionScreen, model: DemoModel) {
    val scope = rememberCoroutineScope()
    val keys = remember { com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM, com.dpsmpx.dpai.core.clock.RandomSource.secure()) }
    var context by remember(screen.session) { mutableStateOf(false) }
    var status by remember(screen.session) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val reassign = com.dpsmpx.dpai.ui.SessionAction.REASSIGN in screen.actions
    screen.task?.let { t -> if (context) ContextDialog(model, t) { context = false } }
    if (screen.task == null && !reassign) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (screen.task != null) TextButton(onClick = { context = true }) { Text("Контекст", style = MaterialTheme.typography.labelSmall) }
        if (reassign) {
            // Прерывает идущий ход (D-77) — с подтверждением (аудит удобства, A-13).
            var confirm by remember(screen.session) { mutableStateOf(false) }
            TextButton(enabled = !busy, onClick = { confirm = true }) { Text(com.dpsmpx.dpai.ui.SessionAction.REASSIGN.label, style = MaterialTheme.typography.labelSmall) }
            if (confirm) {
                AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text("Прервать ход и перенести?") },
                    text = { Text("Идущий ход остановится с передачей контекста; следующая сессия задачи пойдёт на другом слоте. Выбрать слот следующего хода без прерывания — в листе задачи («⚙»).") },
                    confirmButton = {
                        TextButton(onClick = {
                            confirm = false
                            busy = true
                            val key = keys.next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
                            scope.launch {
                                status = when (val r = withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.Reassign(screen.session, key)) }) {
                                    is Outcome.Success -> null
                                    is Outcome.Failure -> "Не принято: ${r.diagnostics.first().message}"
                                }
                                busy = false
                            }
                        }) { Text("Прервать и перенести", color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } },
                )
            }
        }
    }
    status?.let { DiagnosticText(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error) }
}

/** «работает N мин» с медленно крутящимся кружком — ровно одна строка. */
@Composable
private fun WorkingLine(duration: String?) {
    val spin = androidx.compose.animation.core.rememberInfiniteTransition(label = "spin")
    val angle by spin.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(2400, easing = androidx.compose.animation.core.LinearEasing)),
        label = "angle",
    )
    Row(Modifier.fillMaxWidth().heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CircularProgressIndicator(
            progress = { 0.3f }, modifier = Modifier.size(12.dp).graphicsLayer { rotationZ = angle }, strokeWidth = 2.dp,
        )
        Text("работает" + (duration?.let { " $it" } ?: ""), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Состояние сессии кружком (D-61): идёт — пульсирует цветом акцента,
 * готово — зелёный, ошибка — красный, ждёт — серый.
 */
@Composable
private fun StatusDot(status: com.dpsmpx.dpai.ui.SessionStatus) {
    val base = when (status) {
        com.dpsmpx.dpai.ui.SessionStatus.RUNNING -> MaterialTheme.colorScheme.primary
        com.dpsmpx.dpai.ui.SessionStatus.DONE -> toneColor(Tone.DONE)
        com.dpsmpx.dpai.ui.SessionStatus.ERROR -> MaterialTheme.colorScheme.error
        com.dpsmpx.dpai.ui.SessionStatus.IDLE -> MaterialTheme.colorScheme.outline
    }
    val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "dot")
    val scale by pulse.animateFloat(
        initialValue = 0.7f, targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(700), androidx.compose.animation.core.RepeatMode.Reverse),
        label = "scale",
    )
    val k = if (status == com.dpsmpx.dpai.ui.SessionStatus.RUNNING) scale else 1f
    // Состояние — и словом для TalkBack, а не только цветом (AI:A-5).
    val word = when (status) {
        com.dpsmpx.dpai.ui.SessionStatus.RUNNING -> "идёт"
        com.dpsmpx.dpai.ui.SessionStatus.DONE -> "готово"
        com.dpsmpx.dpai.ui.SessionStatus.ERROR -> "ошибка"
        com.dpsmpx.dpai.ui.SessionStatus.IDLE -> "ждёт"
    }
    Box(Modifier.size(14.dp).semantics { stateDescription = word }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(12.dp * k).background(base.copy(alpha = if (status == com.dpsmpx.dpai.ui.SessionStatus.RUNNING) 0.5f + 0.5f * k else 1f), androidx.compose.foundation.shape.CircleShape))
    }
}

/** Имя сессии (D-61): пусто — снова название задачи. */
@Composable
internal fun RenameSessionDialog(current: String, onDone: (String?) -> Unit) {
    var name by remember { mutableStateOf(current) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Имя сессии") },
        text = { OutlinedTextField(name, { name = it.take(80) }, singleLine = true, label = { Text("Имя (пусто — название задачи)") }) },
        confirmButton = { TextButton(onClick = { onDone(name) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Отмена") } },
    )
}

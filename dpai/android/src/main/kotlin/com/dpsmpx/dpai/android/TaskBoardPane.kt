package com.dpsmpx.dpai.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.ui.TaskBoard
import com.dpsmpx.dpai.ui.TaskCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BoardPane(board: TaskBoard, model: DemoModel, archived: Int, onSession: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var showArchived by remember { mutableStateOf(model.showArchived) }
    var opened by remember { mutableStateOf<com.dpsmpx.dpai.core.ids.TaskId?>(null) }
    // Снизу — место плавающей «Новой задаче» (AI:A-6): последняя карточка не прячется под ней.
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = FAB_ROOM), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Экосистема (ТЗ, §43–§46; политика авто-задач — D-106) — здесь и в окне «Новой задачи» (AI:A-6).
        // Архив (D-42): завершённые — с доски, история в журнале остаётся.
        item(key = "archive") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val undo = LocalUndo.current
                TextButton(onClick = {
                    // Отклик и «Отменить» (AI:A-26): сколько убрано — снэкбаром, отмена возвращает те же задачи.
                    scope.launch {
                        val (ids, r) = withContext(Dispatchers.IO) {
                            val before = model.liveOrchestrator()?.tasks?.tasks?.values?.filter { it.terminal && !it.archived }?.map { it.id }.orEmpty()
                            before to model.command(com.dpsmpx.dpai.orchestrator.commands.Command.ArchiveFinished())
                        }
                        val n = (r as? Outcome.Success)?.value as? Int
                        when {
                            Answers.queued(r) -> undo?.say("Уберу после текущего шага контура")
                            r is Outcome.Failure -> undo?.say("Не убрано: ${r.diagnostics.first().message}")
                            n == 0 -> undo?.say("Завершённых нет")
                            ids.isNotEmpty() && undo != null -> undo.revertible("Убрано: ${n ?: ids.size}") {
                                ids.forEach { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.Archive(it, archived = false)) }
                            }
                            else -> undo?.say("Убрано: ${n ?: "?"}")
                        }
                    }
                }) { Text("Убрать завершённые") }
                // Вся надпись с переключателем — одна цель нажатия (на Redmi нажимали надпись — ничего).
                Row(
                    Modifier.weight(1f).toggleable(value = showArchived, role = androidx.compose.ui.semantics.Role.Switch) {
                        showArchived = it
                        model.showArchived = it
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Показать архив ($archived)", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    androidx.compose.material3.Switch(checked = showArchived, onCheckedChange = null)
                }
            }
        }
        board.columns.forEach { col ->
            item(key = "h:${col.title}") { Text("${col.title} (${col.cards.size})", style = MaterialTheme.typography.titleMedium) }
            // Нажатие — сразу чат задачи (D-62); сессий ещё не было — лист задачи.
            items(col.cards, key = { it.id.value }) { c ->
                TaskRow(c, Modifier.clickable { model.sessionOf(c.id)?.let { s -> onSession(s.value) } ?: run { opened = c.id } })
            }
        }
    }
    opened?.let { t -> TaskSheet(model, t, onSession = { s -> opened = null; onSession(s) }) { opened = null } }
}

@Composable
private fun TaskRow(card: TaskCard, modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth().padding(start = (card.level * 16).dp)) {
        Column(Modifier.padding(10.dp)) {
            Row {
                // Имя, заданное человеком в окне сессии (D-61), — и на карточке.
                Text(SessionNames.name(androidx.compose.ui.platform.LocalContext.current, card.id) ?: card.title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Слово, а не идентификатор: `COMPLETION_UNVERIFIED` человеку ничего не говорит (D-88, U-3).
                Text(Words.task(card.state) + if (card.held) " · пауза" else "", color = toneColor(card.tone), style = MaterialTheme.typography.labelMedium)
            }
            Text(
                "приоритет ${Words.priority(card.priority)}" + if (card.dependsOn.isEmpty()) "" else " · ждёт: ${card.dependsOn.joinToString()}",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

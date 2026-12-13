package com.dpsmpx.dpai.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.ui.DashboardScreen
import com.dpsmpx.dpai.ui.Tone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DashboardPane(screen: DashboardScreen, quick: com.dpsmpx.dpai.ui.QuickActions, model: DemoModel, onTargets: () -> Unit, onTask: (com.dpsmpx.dpai.core.ids.TaskId) -> Unit) {
    // Загрузка окон — из `/usage` раз в минуту, пока сводка видна (D-48).
    if (screen.limits.isNotEmpty() && rememberVisible()) {
        LaunchedEffect(Unit) {
            while (true) {
                withContext(Dispatchers.IO) { model.refreshUsage() }
                kotlinx.coroutines.delay(60_000)
            }
        }
    }
    var usageOpen by rememberSaveable { mutableStateOf(false) }
    // Сводка — подписки (D-65): лимиты сверху, затем состояние, «Ждёт вас» одним списком и ненулевые счётчики (AI:A-6);
    // задачи и их сессии — во вкладке «Задачи», оттуда — сразу чат (D-62).
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, top = 12.dp, end = 12.dp, bottom = FAB_ROOM), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (screen.limits.isEmpty()) {
            item {
                // Пустое состояние — с действием (AI:A-17): войти в слот на Targets.
                Column {
                    Text("Подписок пока нет: они появятся после первой пробы входа слотов.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onTargets) { Text("Войти в слот ▸") }
                }
            }
        }
        items(screen.limits, key = { "limits:${it.subscription.value}" }) { LimitsCard(it, model) }
        item {
            Text("Состояние: ${screen.health}", color = toneColor(screen.healthTone), fontWeight = FontWeight.Bold)
            screen.reasons.forEach { Text("· $it", style = MaterialTheme.typography.bodySmall) }
        }
        // «Ждут человека» и «Внимание» — один список (AI:A-6): задача — касанием к её листу.
        if (quick.waiting.isNotEmpty() || screen.attention.isNotEmpty()) {
            item { Text("Ждёт вас", style = MaterialTheme.typography.titleMedium) }
            items(quick.waiting, key = { "w:${it.id.value}" }) { c ->
                Column(Modifier.fillMaxWidth().clickable { onTask(c.id) }.padding(vertical = 4.dp)) {
                    Text(c.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(Words.task(c.state) + (if (c.held) " · пауза" else "") + " ▸", style = MaterialTheme.typography.labelSmall, color = toneColor(Tone.WARNING))
                }
            }
            val keys = contentKeys(screen.attention) { it }
            items(screen.attention.size, key = { "attention:${keys[it]}" }) { Text("· ${screen.attention[it]}", color = toneColor(Tone.WARNING), style = MaterialTheme.typography.bodySmall) }
        }
        if (screen.shownCounters.isNotEmpty()) item { Counters(screen.shownCounters) }
        if (screen.usage.isNotEmpty()) {
            item { TextButton(onClick = { usageOpen = !usageOpen }) { Text(if (usageOpen) "Расход ▾" else "Расход ▸") } }
            if (usageOpen) item { Counters(screen.usage) }
        }
        // Подсказки локальной модели (D-105): карточкой, только если модель выбрана (AI:A-6).
        item { LocalHintsCard(screen) }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Counters(counters: List<com.dpsmpx.dpai.ui.Counter>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        counters.forEach { c ->
            Card {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(c.value, style = MaterialTheme.typography.titleLarge, color = toneColor(c.tone))
                    Text(c.label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

/**
 * Подписка на сводке (D-42, D-45): загрузка окон «5 ч» и «неделя» со
 * временем сброса и порог «у предела» — выше него несрочные задачи ждут
 * сброса окна, а контур экономит (D-40).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun LimitsCard(l: com.dpsmpx.dpai.ui.SubscriptionLimits, model: DemoModel) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(l.label + if (l.near) " · у предела" else "", fontWeight = FontWeight.Bold, color = if (l.near) toneColor(Tone.WARNING) else Color.Unspecified)
            for (w in l.windows) {
                Text("${w.window}: ${w.percent}${w.reset?.let { " · сброс $it" } ?: ""}", color = toneColor(w.tone), style = MaterialTheme.typography.bodySmall)
            }
            var usage by remember { mutableStateOf(model.usageState()) }
            Poll(periodMs = 1000) { usage = model.usageState() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                val (refreshing, at) = usage
                Text(
                    when {
                        refreshing -> "Обновляю…"
                        at != null -> "Обновлено в ${java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(com.dpsmpx.dpai.core.clock.DisplayZone.current).format(java.time.Instant.ofEpochMilli(at.epochMillis))}"
                        else -> "Из последнего хода"
                    },
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                )
                TextButton(enabled = !refreshing, onClick = { scope.launch { withContext(Dispatchers.IO) { model.refreshUsage() } } }) { Text("Обновить") }
            }
            // Намерения (D-57): выбор виден сразу и применится, когда контур освободится.
            var tick by remember { mutableStateOf(0) }
            val wantNear = remember(tick, l) { model.desired(com.dpsmpx.dpai.orchestrator.commands.Command.SetNearPercent(l.subscription, l.nearPercent)) as? com.dpsmpx.dpai.orchestrator.commands.Command.SetNearPercent }
            val wantRotation = remember(tick, l) { model.desired(com.dpsmpx.dpai.orchestrator.commands.Command.SetRotation(l.subscription, l.rotation)) as? com.dpsmpx.dpai.orchestrator.commands.Command.SetRotation }
            // Порог и передачу меняют редко — одной строкой с раскрытием (AI:A-6); D-65: они на сводке, у подписки.
            var setting by rememberSaveable(l.subscription.value) { mutableStateOf(false) }
            val near = wantNear?.percent ?: l.nearPercent
            val rotation = wantRotation?.allowed ?: l.rotation
            Text(
                "Порог $near %" + (if (rotation) " · берёт чужие задачи" else "") + (if (wantNear != null || wantRotation != null) " · применится" else "") + if (setting) " ▾" else " ▸",
                Modifier.fillMaxWidth().clickable { setting = !setting }.padding(vertical = 6.dp),
                style = MaterialTheme.typography.labelMedium,
            )
            if (setting) Text("Порог «у предела»: выше — несрочные задачи ждут сброса окна, чужие задачи сюда не передаются", style = MaterialTheme.typography.labelSmall)
            if (setting) FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (p in listOf(50, 60, 70, 80, 90, 95, 100)) {
                    androidx.compose.material3.FilterChip(selected = (wantNear?.percent ?: l.nearPercent) == p, onClick = {
                        scope.launch {
                            status = when (val r = withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.SetNearPercent(l.subscription, p)) }) {
                                is Outcome.Success -> null
                                is Outcome.Failure -> "Не принято: ${r.diagnostics.first().message}"
                            }
                            tick++
                        }
                    }, label = { Text("$p %") })
                }
            }
            // Передача задач при пределе (D-56): подписка берёт задачи других подписок, упёршихся в 5 ч или неделю.
            if (setting) {
                SwitchRow(wantRotation?.allowed ?: l.rotation, onChange = { on ->
                    scope.launch {
                        status = when (val r = withContext(Dispatchers.IO) { model.command(com.dpsmpx.dpai.orchestrator.commands.Command.SetRotation(l.subscription, on)) }) {
                            is Outcome.Success -> null
                            is Outcome.Failure -> "Не принято: ${r.diagnostics.first().message}"
                        }
                        tick++
                    }
                }) {
                    Text("Брать задачи подписок у предела (с handoff)" + if (wantRotation != null) " · применится" else "", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                }
            }
            status?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

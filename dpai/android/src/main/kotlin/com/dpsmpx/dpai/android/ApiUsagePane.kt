package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.providers.AdminReports
import com.dpsmpx.dpai.providers.UsageText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Расход и лимиты API-профиля Anthropic (`DPmetaApp:D-44`, ТЗ DPmetaApp, F-19): стоимость и
 * токены по дням и моделям за 7 или 30 полных суток по UTC и лимиты скорости. Только
 * чтение отчётов Admin API; неизвестное показывается «неизвестно», не нулём (D-13).
 */
@Composable
internal fun UsagePane(p: ApiProfile, onBack: () -> Unit) {
    var days by rememberSaveable { mutableIntStateOf(7) }
    var view by remember(p.id) { mutableStateOf<Outcome<ModelsStore.AdminView>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(p.id, days, reload) {
        view = null
        view = withContext(Dispatchers.IO) { ModelsStore.adminReport(p.id, days) }
    }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onBack) { Text("← Модели") }
                Text("Расход и лимиты — ${p.name}", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (d in listOf(7, 30)) FilterChip(selected = days == d, onClick = { days = d }, label = { Text("$d дней") })
                }
                Text("Полные сутки по UTC, до вчера. Данные Anthropic приходят с задержкой до суток.", style = MaterialTheme.typography.labelSmall)
            }
        }
        when (val v = view) {
            null -> item(key = "wait") { CircularProgressIndicator() }
            is Outcome.Failure -> item(key = "fail") {
                Column {
                    DiagnosticText(v.errors.first().let { "${Words.reason(it.code.name)}: ${it.message}" }, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { reload++ }) { Text("Повторить") }
                }
            }
            is Outcome.Success -> {
                val r = v.value
                item(key = "total") {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Стоимость за период: " + UsageText.usd(AdminReports.total(r.cost).takeIf { r.cost.isNotEmpty() }), style = MaterialTheme.typography.titleSmall)
                            Text(r.refreshedAt?.let { "Данные полны до ${UsageText.stamp(it)}" } ?: "Данных за период ещё нет", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                val totals = AdminReports.totals(r.usage)
                if (totals.isNotEmpty()) item(key = "models-title") { Text("По моделям", style = MaterialTheme.typography.titleSmall) }
                items(totals, key = { "m:${it.model}" }) { m ->
                    Column {
                        Text(m.model ?: "без модели", style = MaterialTheme.typography.bodyMedium)
                        Text(UsageText.tokens(m), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val byDay = AdminReports.days(r.usage, r.cost).reversed()
                if (byDay.isNotEmpty()) item(key = "days-title") { Text("По дням", style = MaterialTheme.typography.titleSmall) }
                items(byDay, key = { "d:${it.day}" }) { d ->
                    Column {
                        Text("${d.day} — ${UsageText.usd(d.usd)}", style = MaterialTheme.typography.bodyMedium)
                        for (m in d.models) {
                            Text("${m.model ?: "без модели"}: ${UsageText.tokens(m)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (r.limits.isNotEmpty()) item(key = "limits-title") { Text("Лимиты скорости", style = MaterialTheme.typography.titleSmall) }
                items(r.limits.size, key = { "l:$it" }) { i ->
                    val l = r.limits[i]
                    Column {
                        Text(l.group.ifEmpty { "группа" }, style = MaterialTheme.typography.bodyMedium)
                        Text(UsageText.limits(l), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

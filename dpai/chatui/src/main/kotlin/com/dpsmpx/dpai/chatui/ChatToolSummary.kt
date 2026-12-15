package com.dpsmpx.dpai.chatui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTools

/** Общая карточка наблюдений за ходом, без вывода инструментов и параметров. */
@Composable
fun ChatToolSummary(summary: ChatTools) {
    if (!summary.partial && summary.commands == 0L && summary.tools == 0L) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    var visible by rememberSaveable { mutableIntStateOf(20) }
    fun count(value: Long): String = when {
        !summary.partial -> value.toString()
        value == 0L -> "?"
        else -> "≥$value"
    }
    val label = stringResource(R.string.chat_tools_summary, count(summary.tools), count(summary.commands), chatDuration(summary.elapsedMs))
    Column(Modifier.fillMaxWidth()) {
        Text(label + if (expanded) " ▾" else " ▸",
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(
                if (expanded) R.string.chat_tools_collapse else R.string.chat_tools_expand,
            )) { expanded = !expanded }.padding(vertical = 8.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (expanded) Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (summary.sumMs != null && summary.sumMs != summary.elapsedMs) {
                Text(stringResource(R.string.chat_tools_sum, chatDuration(summary.sumMs)), style = MaterialTheme.typography.labelSmall)
            }
            summary.calls.take(visible).forEach { call ->
                HorizontalDivider()
                val state = stringResource(when (call.state) {
                    ChatToolState.FINISHED -> R.string.chat_tools_finished
                    ChatToolState.FAILED -> R.string.chat_tools_failed
                    ChatToolState.STOPPED -> R.string.chat_tools_stopped
                    ChatToolState.UNKNOWN -> R.string.chat_tools_unknown
                })
                val title = if (call.command) stringResource(R.string.chat_tools_command, call.name) else call.name
                Text(title, style = MaterialTheme.typography.labelMedium)
                Text(call.purpose ?: stringResource(R.string.chat_tools_unknown_purpose), style = MaterialTheme.typography.bodySmall)
                val result = stringResource(R.string.chat_tools_detail, state, chatDuration(call.durationMs), call.resultBytes?.toString() ?: "?")
                val exit = call.exitCode?.let { stringResource(R.string.chat_tools_exit, it) }
                Text(listOfNotNull(result, exit).joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (visible < summary.calls.size) TextButton(onClick = { visible += 20 }) {
                Text(stringResource(R.string.chat_tools_more))
            }
            if (summary.omitted > 0) Text(stringResource(R.string.chat_tools_omitted, summary.omitted), style = MaterialTheme.typography.labelSmall)
            if (summary.partial) Text(stringResource(R.string.chat_tools_partial), style = MaterialTheme.typography.labelSmall)
        }
    }
}

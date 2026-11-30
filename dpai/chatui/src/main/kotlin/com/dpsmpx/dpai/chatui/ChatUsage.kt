package com.dpsmpx.dpai.chatui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.ui.ChatUsageText

@Composable
fun ChatTotalUsage(tokens: ChatTokens) {
    if (tokens.empty) return
    UsageLine(stringResource(R.string.chat_token_total, ChatUsageText.tokens(tokens)),
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), TextAlign.End)
}

@Composable
internal fun CompletedChatWork(work: ChatWork, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start) {
    UsageLine(stringResource(R.string.chat_turn_usage, ChatUsageText.tokens(work.tokens), chatDuration(work.durationMs)), modifier, align)
    work.tools?.let { ChatToolSummary(it) }
}

@Composable
internal fun chatDuration(ms: Long?): String = when {
    ms == null -> "?"
    ms < 1_000 -> stringResource(R.string.chat_time_ms, ms)
    ms < 60_000 -> stringResource(R.string.chat_time_seconds, ms / 1_000)
    ms < 3_600_000 -> stringResource(R.string.chat_time_minutes, ms / 60_000, ms % 60_000 / 1_000)
    else -> stringResource(R.string.chat_time_hours, ms / 3_600_000, ms % 3_600_000 / 60_000)
}

@Composable
private fun UsageLine(text: String, modifier: Modifier, align: TextAlign) {
    Text(text, modifier, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = align, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

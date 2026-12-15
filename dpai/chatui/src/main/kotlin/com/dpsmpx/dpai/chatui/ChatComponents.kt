package com.dpsmpx.dpai.chatui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.ui.Markdown
import com.dpsmpx.dpai.ui.appendDictation

/** Один заголовок для всех подключений; действия и состояние предоставляет прежняя оболочка. */
@Composable
fun ChatHeader(title: String, subtitle: String? = null, onBack: () -> Unit,
               onTitle: (() -> Unit)? = null, status: @Composable () -> Unit = {},
               conversation: String? = null, controls: (@Composable (close: () -> Unit) -> Unit)? = null) {
    var controlsOpen by rememberSaveable(conversation) { mutableStateOf(false) }
    val controlsTitle = stringResource(R.string.chat_controls)
    StudioBar {
        Row(Modifier.fillMaxWidth().padding(horizontal = StudioLayout.extraSmall), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text(stringResource(R.string.chat_back)) }
            status()
            Column(Modifier.weight(1f).clickable(enabled = onTitle != null) { onTitle?.invoke() }.padding(horizontal = StudioLayout.extraSmall)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                subtitle?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (controls != null) {
                IconButton(onClick = { controlsOpen = true }, modifier = Modifier.semantics { contentDescription = controlsTitle }) {
                    Text("⋮", style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
    if (controlsOpen && controls != null) AlertDialog(
        onDismissRequest = { controlsOpen = false },
        title = { Text(controlsTitle) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                controls { controlsOpen = false }
            }
        },
        confirmButton = { TextButton(onClick = { controlsOpen = false }) { Text(stringResource(R.string.chat_artifact_close)) } },
    )
}

/** Только сведения отрисовки: опросы, ссылки передачи и действия остаются у владельца чата. */
data class ChatMessage(
    val text: String,
    val time: String,
    val mine: Boolean = false,
    val thinking: Boolean = false,
    val event: Boolean = false,
    val here: Boolean = true,
    val work: ChatWork? = null,
)

/** Общая лента: сведения исполнителя не становятся разрешениями, история не переписывается. */
@Composable
fun ChatMessageView(line: ChatMessage, author: String? = null, metadata: List<String> = emptyList(),
                    failed: Boolean = false, streaming: Boolean = false,
                    poll: @Composable (() -> Unit)? = null,
                    attachment: @Composable (() -> Unit)? = null,
                    artifacts: @Composable (com.dpsmpx.dpai.ui.Rendered) -> Unit = {}) {
    val context = LocalContext.current
    val alpha = if (line.here) 1f else 0.6f
    if (line.event) {
        line.work?.let {
            CompletedChatWork(it, Modifier.fillMaxWidth().padding(vertical = 2.dp), TextAlign.Center)
            return
        }
        Text(listOf(line.time, line.text).filter(String::isNotBlank).joinToString(" · "), Modifier.fillMaxWidth().padding(vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
            textAlign = TextAlign.Center)
        return
    }
    if (line.thinking) {
        var open by remember(line) { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(8.dp)) {
            Text(listOf(stringResource(R.string.chat_thinking), line.time).filter(String::isNotBlank).joinToString(" · ") + if (open) " ▾" else " ▸",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
            Clipboard.Sensitive { SelectionContainer {
                Text(line.text, style = MaterialTheme.typography.bodySmall, maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
            } }
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (line.mine) Arrangement.End else Arrangement.Start) {
        Card(Modifier.padding(start = if (line.mine) 40.dp else 0.dp, end = if (line.mine) 0.dp else 24.dp),
            colors = CardDefaults.cardColors(containerColor = (if (line.mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant).copy(alpha = alpha))) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (line.mine) stringResource(R.string.chat_you) else author ?: stringResource(R.string.chat_model), style = MaterialTheme.typography.labelMedium,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                val code = MaterialTheme.colorScheme.surface
                val link = MaterialTheme.colorScheme.primary
                val tap = rememberLinkTap()
                val rendered = remember(line.text, line.mine, streaming) { if (line.mine || streaming) null else Markdown.render(line.text) }
                val shown = remember(rendered, code, link, tap) { rendered?.let { annotated(it, code, link, tap) } }
                if (line.text.isNotBlank() || poll == null) Clipboard.Sensitive { SelectionContainer {
                    if (shown == null) Text(line.text, style = MaterialTheme.typography.bodyMedium)
                    else Text(shown, style = MaterialTheme.typography.bodyMedium)
                } }
                attachment?.invoke()
                if (rendered != null) artifacts(rendered)
                poll?.invoke()
                if (!streaming) line.work?.let { CompletedChatWork(it) }
                if (metadata.isNotEmpty()) Text(metadata.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                    color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(line.time, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                    if (line.text.isNotEmpty() && !streaming) {
                        val label = stringResource(R.string.chat_copy)
                        val copied = stringResource(R.string.chat_copied)
                        TextButton(onClick = {
                            Clipboard.copy(context, label, line.text, sensitive = true)
                            if (!Clipboard.systemConfirms) android.widget.Toast.makeText(context, copied, android.widget.Toast.LENGTH_SHORT).show()
                        }) { Text(label, style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        }
    }
}

/** Общий ввод; остановка доступна и при непустом черновике. Реальное исполнение остаётся у вызывающего. */
@Composable
fun ChatComposer(value: String, onValueChange: (String) -> Unit, onSend: () -> Unit,
                 canSend: Boolean, canEdit: Boolean = true, onStop: (() -> Unit)? = null,
                 queued: Boolean = false, hasAttachments: Boolean = false, placeholder: String? = null,
                 maxHeight: Dp = 240.dp, onAttach: (() -> Unit)? = null, attachments: @Composable () -> Unit = {},
                 voiceKey: String? = null, actions: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().heightIn(max = maxHeight.coerceAtLeast(56.dp)).padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Много вложений не должны вытеснять ввод и остановку за экран.
        Column(Modifier.heightIn(max = 56.dp).verticalScroll(rememberScrollState())) { attachments() }
        Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            onAttach?.let {
                val description = stringResource(R.string.chat_attach)
                TextButton(enabled = canEdit, onClick = it, modifier = Modifier.semantics { contentDescription = description }) { Text("📎") }
            }
            OutlinedTextField(value, onValueChange, Modifier.weight(1f).heightIn(max = maxHeight.coerceAtLeast(56.dp)),
                enabled = canEdit, placeholder = { Text(placeholder ?: stringResource(R.string.chat_message)) },
                maxLines = Int.MAX_VALUE, textStyle = MaterialTheme.typography.bodyMedium)
            if (voiceKey != null) key(voiceKey, canEdit) {
                ChatVoiceInput(canEdit) { spoken -> onValueChange(appendDictation(value, spoken)) }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(enabled = canSend && (value.isNotBlank() || hasAttachments), onClick = onSend) { Text(stringResource(if (queued) R.string.chat_queue else R.string.chat_send)) }
            onStop?.let { TextButton(onClick = it) { Text(stringResource(R.string.chat_stop)) } }
        }
        actions()
    }
}

package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.git.RepoRef
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.ChatRepositories
import com.dpsmpx.dpai.ui.ProjectEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Экран выбора общий для API, переноса CLI, скрепки и быстрого старта. */
@Composable
internal fun ChatGitHubPicker(source: ChatRepositories, initial: String, onPick: (ProjectEntry) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(initial) }
    var rows by remember { mutableStateOf<List<ChatRepositories.Row>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf<RepoRef?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var needsAccount by remember { mutableStateOf(false) }
    val confirm = stringResource(R.string.chat_github_confirm)
    val failed = stringResource(R.string.chat_github_failed)

    fun <T> request(repo: RepoRef?, read: (active: () -> Boolean) -> Outcome<T>, show: (T) -> Unit, retry: Boolean = true) {
        if (busy) return
        busy = true
        opening = repo
        note = null
        needsAccount = false
        if (repo == null) rows = emptyList()
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { read { isActive } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Outcome.failure(DiagCode.INTERNAL_ERROR, failed)
            }
            when (result) {
                is Outcome.Failure -> {
                    val error = result.errors.first()
                    if (error.code == DiagCode.DEVICE_AUTH_REQUIRED && retry) {
                        DeviceConfirm.ask(context, confirm, onOk = {
                            if (scope.isActive) { busy = false; request(repo, read, show, false) }
                        }, onDenied = { busy = false; note = it })
                        return@launch
                    }
                    needsAccount = error.code == DiagCode.GITHUB_AUTH_EXPIRED
                    note = error.message
                }
                is Outcome.Success -> show(result.value)
            }
            busy = false
        }
    }

    fun refresh() = request(null, { source.list() }, { rows = it })
    fun open(repo: RepoRef) = request(repo, { active -> ApiProjectRuntime.fromGitHub(app, source, repo, active) }, onPick)
    LaunchedEffect(source) { refresh() }
    val listState = rememberLazyListState()
    LaunchedEffect(query, note, rows) { listState.scrollToItem(0) }
    val filtered = remember(query, rows) { ChatRepositories.filter(rows, query) }
    val exact = ChatRepositories.exact(query)?.takeIf { id -> filtered.none { it.repo.toString().equals(id.toString(), true) } }
    AlertDialog(
        onDismissRequest = onBack,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.chat_github_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(query, { query = it }, singleLine = true, enabled = !busy,
                    label = { Text(stringResource(R.string.chat_github_search)) }, modifier = Modifier.fillMaxWidth())
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(opening?.let { stringResource(R.string.chat_github_loading, it.toString()) }
                        ?: stringResource(R.string.chat_github_catalog), style = MaterialTheme.typography.bodySmall)
                } else {
                    LazyColumn(Modifier.heightIn(max = 360.dp), state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            Text(stringResource(R.string.chat_github_hint), style = MaterialTheme.typography.bodySmall)
                            note?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                            if (needsAccount) AutomationBridge.openPult?.let { launch ->
                                TextButton(onClick = { launch(context) }) { Text(stringResource(R.string.chat_github_account)) }
                            }
                            if (exact != null && !needsAccount) TextButton(onClick = { open(exact) }) {
                                Text(stringResource(R.string.chat_github_exact, exact.toString()))
                            }
                            if (filtered.isEmpty() && exact == null && note == null) Text(stringResource(R.string.chat_github_empty))
                        }
                        items(filtered, key = { it.repo.toString() }) { entry ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(entry.repo.toString(), style = MaterialTheme.typography.bodyMedium)
                                    val flags = listOfNotNull(
                                        stringResource(R.string.chat_github_private).takeIf { entry.private },
                                        stringResource(R.string.chat_github_archive).takeIf { entry.archived })
                                    if (flags.isNotEmpty()) Text(flags.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                                }
                                TextButton(onClick = { open(entry.repo) }) { Text(stringResource(R.string.chat_github_open)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { refresh() }) { Text(stringResource(R.string.chat_github_refresh)) } },
        dismissButton = { TextButton(onClick = onBack) { Text(stringResource(R.string.chat_github_back)) } },
    )
}

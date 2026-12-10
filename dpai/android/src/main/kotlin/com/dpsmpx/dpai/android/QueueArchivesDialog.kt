package com.dpsmpx.dpai.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Экспорт только по явному выбору пользователя, без передачи агенту или автозагрузки. */
@Composable
internal fun QueueArchivesDialog(session: SessionId, task: TaskId, model: DemoModel, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var revisions by remember(session, task) { mutableStateOf<List<String>?>(null) }
    var selected by remember(session, task) { mutableStateOf<String?>(null) }
    var busy by remember(session, task) { mutableStateOf(true) }
    var message by remember(session, task) { mutableStateOf<Int?>(null) }
    LaunchedEffect(session, task) {
        when (val loaded = withContext(Dispatchers.IO) { model.queueArchives(session, task) }) {
            is Outcome.Success -> revisions = loaded.value
            is Outcome.Failure -> message = R.string.cli_queue_archives_error
        }
        busy = false
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val revision = selected
        selected = null
        if (uri == null || revision == null) {
            busy = false
        } else scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    when (val export = model.exportQueueArchive(session, task, revision)) {
                        is Outcome.Failure -> false
                        is Outcome.Success -> try {
                            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                                out.write(export.value)
                                out.flush()
                                true
                            } ?: false
                        } catch (_: java.io.IOException) { false }
                        catch (_: SecurityException) { false }
                        catch (_: IllegalArgumentException) { false }
                    }
                }
                message = if (saved) R.string.cli_queue_archives_saved else R.string.cli_queue_archives_error
            } finally { busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.cli_queue_archives)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.cli_queue_archives_warning))
                message?.let { Text(stringResource(it)) }
                if (revisions?.isEmpty() == true) Text(stringResource(R.string.cli_queue_archives_empty))
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(revisions.orEmpty(), key = { it }) { revision ->
                        TextButton(enabled = !busy, onClick = {
                            selected = revision
                            busy = true
                            message = null
                            try {
                                picker.launch("dpai-queue-${revision.take(16)}.zip")
                            } catch (_: android.content.ActivityNotFoundException) {
                                selected = null
                                busy = false
                                message = R.string.cli_queue_archives_error
                            }
                        }) {
                            Column {
                                Text(revision)
                                Text(stringResource(R.string.cli_queue_archives_export))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text(stringResource(R.string.cli_queue_close)) } },
    )
}

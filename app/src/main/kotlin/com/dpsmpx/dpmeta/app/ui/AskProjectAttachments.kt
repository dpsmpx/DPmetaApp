package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.TextFile
import com.dpsmpx.dpai.ui.ApiProjectFiles
import com.dpsmpx.dpmeta.app.screens.AskActions
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.github.GitHub
import kotlin.coroutines.resume
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

internal data class ProjectAttachment(val project: String, val path: String) {
    val source: String get() = "$project:$path"
}

/** Окно читает только те файлы, которые выбраны из каталогов проектов пульта. */
@Composable
internal fun AskProjectAttachmentPicker(
    projects: List<String>,
    preferred: String?,
    room: Int,
    loader: Loader,
    onFiles: (List<AskActions.AttachedDocument>, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val accept by rememberUpdatedState(onFiles)
    val close by rememberUpdatedState(onDismiss)
    var project by remember { mutableStateOf(preferred?.takeIf { it in projects } ?: projects.singleOrNull()) }
    val current = project
    var dir by remember(current) { mutableStateOf("") }
    var reload by remember(current, dir) { mutableIntStateOf(0) }
    var listed by remember(current, dir, reload) { mutableStateOf<Outcome<List<GitHub.Entry>>?>(null) }
    var selected by remember { mutableStateOf<Set<ProjectAttachment>>(emptySet()) }
    var reading by remember { mutableStateOf(false) }

    fun cancel() {
        scope.coroutineContext.cancelChildren()
        close()
    }

    LaunchedEffect(current, dir, reload) {
        if (current != null) listed = awaitAttachmentResult { done -> loader.directory(current, dir, done) }
    }

    AlertDialog(
        onDismissRequest = ::cancel,
        title = { Text(stringResource(com.dpsmpx.dpai.chatui.R.string.chat_attachment_project)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (reading) Text("Читаю выбранные файлы…") else {
                    Choice("Проект", current ?: "Выбрать", projects.map { it to it }) { project = it }
                    if (current != null) {
                        Row {
                            if (dir.isNotEmpty()) TextButton(onClick = { dir = FileNames.parent(dir) }) { Text("Вверх") }
                            Text("/$dir", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        when (val result = listed) {
                            null -> Text("Загрузка…")
                            is Outcome.Failure -> {
                                FailureText("Не загрузилось", Screens.failure(result.diagnostics.first()))
                                TextButton(onClick = { reload++ }) { Text("Повторить") }
                            }
                            is Outcome.Success -> {
                                val entries = remember(dir, result) { attachmentEntries(dir, result.value) }
                                if (entries.isEmpty()) Text("Доступных файлов в этой папке нет.")
                                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                                    items(entries, key = GitHub.Entry::path) { entry ->
                                        if (entry.dir) TextButton(onClick = { dir = entry.path }) { Text(entry.name + "/") }
                                        else {
                                            val ref = ProjectAttachment(current, entry.path)
                                            val checked = ref in selected
                                            FilterChip(
                                                selected = checked, enabled = checked || selected.size < room,
                                                onClick = { selected = if (checked) selected - ref else selected + ref },
                                                label = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (selected.isNotEmpty()) {
                        Column(Modifier.heightIn(max = 72.dp).verticalScroll(rememberScrollState())) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (ref in selected) FilterChip(
                                    selected = true, onClick = { selected = selected - ref },
                                    label = { Text(ref.source + " ✕", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !reading && selected.isNotEmpty() && selected.size <= room, onClick = {
                val paths = selected.toList()
                reading = true
                scope.launch {
                    try {
                        val (files, errors) = readProjectAttachments(paths) { ref ->
                            awaitAttachmentResult { done -> loader.document(ref.project, ref.path, done) }
                        }
                        accept(files, errors)
                        close()
                    } finally {
                        reading = false
                    }
                }
            }) { Text("Приложить (${selected.size})") }
        },
        dismissButton = { TextButton(onClick = ::cancel) { Text("Отмена") } },
    )
}

internal fun attachmentEntries(dir: String, entries: List<GitHub.Entry>): List<GitHub.Entry> = entries
    .filter { FileNames.segmentValid(it.name) && it.path == FileNames.join(dir, it.name) &&
        !ApiProjectFiles.hidden(it.path) && (it.dir || !TextFile.isImage(it.name)) }
    .distinctBy(GitHub.Entry::path)
    .sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))

internal suspend fun readProjectAttachments(
    paths: List<ProjectAttachment>,
    read: suspend (ProjectAttachment) -> Outcome<String>,
): Pair<List<AskActions.AttachedDocument>, List<String>> {
    val files = mutableListOf<AskActions.AttachedDocument>()
    val errors = mutableListOf<String>()
    for ((index, ref) in paths.withIndex()) {
        when (val result = read(ref)) {
            is Outcome.Failure -> {
                val error = result.diagnostics.first()
                errors += "${ref.source} — ${error.message}"
                if (error.code == DiagCode.GITHUB_AUTH_EXPIRED) {
                    val remaining = paths.lastIndex - index
                    if (remaining > 0) errors += "Осталось прочитать файлов: $remaining"
                    break
                }
            }
            is Outcome.Success -> {
                val refusal = AskActions.fileRefusal(result.value)
                if (refusal == null) files += AskActions.AttachedDocument(ref.source, ref.path, result.value)
                else errors += "${ref.source} — $refusal"
            }
        }
    }
    return files to errors
}

private suspend fun <T> awaitAttachmentResult(load: ((Outcome<T>) -> Unit) -> Unit): Outcome<T> =
    suspendCancellableCoroutine { continuation ->
        load { if (continuation.isActive) continuation.resume(it) }
    }

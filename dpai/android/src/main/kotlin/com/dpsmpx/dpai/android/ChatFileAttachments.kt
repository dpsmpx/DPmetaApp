package com.dpsmpx.dpai.android

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.FileEntry
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.TextFile
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ChatFileAttachments(private val limit: Int) {
    data class Entry(val name: String, val text: String, val projectRevision: String? = null) {
        val part: Pair<String, String> get() = name to text
    }

    var files by mutableStateOf<List<Entry>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
    var reading by mutableStateOf(false)
    var pick: () -> Unit = {}
    var resolve: (() -> Outcome<ChatProjectFiles>)? = null

    fun message(text: String, resolveProject: (() -> Outcome<ChatProjectFiles>)? = resolve): Outcome<String> {
        val parts = files
        val project = parts.firstNotNullOfOrNull(Entry::projectRevision)
        if (project != null) {
            val current = when (val result = resolveProject?.invoke()) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value.revision
                null -> null
            }
            if (current != project || parts.any { it.projectRevision != null && it.projectRevision != current }) {
                return Outcome.failure(DiagCode.STATE_CONFLICT, "проект, дерево или профиль контекста изменились. Уберите вложения проекта и выберите их заново")
            }
        }
        return ChatAttachments.checkedMessage(text, parts.map(Entry::part), limit)
    }

    fun add(result: Outcome<Entry>) {
        when (result) {
            is Outcome.Failure -> error = result.diagnostics.first().message
            is Outcome.Success -> {
                val next = (files + result.value).distinct()
                error = when (val checked = ChatAttachments.checkedMessage("", next.map(Entry::part), limit)) {
                    is Outcome.Failure -> checked.diagnostics.first().message
                    is Outcome.Success -> null.also { files = next }
                }
            }
        }
    }

    fun remove(entry: Entry) { files = files - entry; error = null }
    fun restore(entries: List<Entry>) { files = entries; error = null }
    fun clear() { files = emptyList(); error = null }
}

@Composable
internal fun rememberChatAttachments(key: String, limit: Int, resolveProject: (() -> Outcome<ChatProjectFiles>)? = null): ChatFileAttachments {
    val state = remember(key, limit) { ChatFileAttachments(limit) }
    state.resolve = resolveProject
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val maxFiles = pluralStringResource(R.plurals.chat_attachment_max_files, ChatAttachments.MAX_FILES, ChatAttachments.MAX_FILES)
    var chooseSource by remember(key) { mutableStateOf(false) }
    var chooseProject by remember(key) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !state.reading) scope.launch {
            state.reading = true
            try {
                val errors = mutableListOf<String>()
                state.error = null
                val room = (ChatAttachments.MAX_FILES - state.files.size).coerceAtLeast(0)
                for (uri in uris.take(room)) {
                    state.add(withContext(Dispatchers.IO) { readAttachment(context, uri) })
                    state.error?.let(errors::add)
                }
                if (uris.size > room) errors += maxFiles
                state.error = errors.distinct().joinToString("\n").ifEmpty { null }
            } finally { state.reading = false }
        }
    }
    val device = { launcher.launch(arrayOf("*/*")) }
    state.pick = { if (resolveProject == null) device() else chooseSource = true }
    if (chooseSource) AlertDialog(
        onDismissRequest = { chooseSource = false },
        title = { Text(stringResource(R.string.chat_attachment_source)) },
        text = { Text(stringResource(R.string.chat_attachment_text_only)) },
        confirmButton = {
            TextButton(onClick = { chooseSource = false; chooseProject = true }) {
                Text(stringResource(R.string.chat_attachment_project))
            }
        },
        dismissButton = {
            TextButton(onClick = { chooseSource = false; device() }) { Text(stringResource(R.string.chat_attachment_device)) }
        },
    )
    if (chooseProject) ChatProjectPicker(state, onClose = { chooseProject = false })
    return state
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ChatAttachmentChips(state: ChatFileAttachments, enabled: Boolean = true, files: List<ChatFileAttachments.Entry> = state.files) {
    if (state.reading) Text(stringResource(R.string.chat_attachment_loading), style = MaterialTheme.typography.labelSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        files.forEach { file ->
            FilterChip(selected = true, enabled = enabled, onClick = { state.remove(file) },
                label = { Text(file.name + if (enabled) " ✕" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
}

@Composable
private fun ChatProjectPicker(state: ChatFileAttachments, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var place by remember { mutableStateOf<ChatProjectFiles?>(null) }
    var dir by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var listed by remember(dir) { mutableStateOf<Outcome<List<FileEntry>>?>(null) }
    val room = (ChatAttachments.MAX_FILES - state.files.size).coerceAtLeast(0)

    fun resolve(expected: ChatProjectFiles?): Outcome<ChatProjectFiles> {
        val result = state.resolve?.invoke() ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "проект разговора недоступен")
        return result.then {
            if (expected == null || expected == it) Outcome.success(it)
            else Outcome.failure(DiagCode.STATE_CONFLICT, "проект или область чтения изменились. Откройте выбор заново")
        }
    }

    LaunchedEffect(dir) {
        val expected = place
        val path = dir
        val result = withContext(Dispatchers.IO) {
            resolve(expected).then { target -> target.read(context) { it.list(path) }.map { target to it } }
        }
        when (result) {
            is Outcome.Failure -> listed = result
            is Outcome.Success -> { place = result.value.first; listed = Outcome.success(result.value.second) }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!state.reading) onClose() },
        title = { Text(stringResource(R.string.chat_attachment_project)) },
        text = {
            Column {
                val folder = place?.let { FileNames.name(it.root.replace('\\', '/').trimEnd('/')) }.orEmpty()
                Row(Modifier.fillMaxWidth()) {
                    if (dir.isNotEmpty()) TextButton(enabled = !state.reading, onClick = { dir = FileNames.parent(dir) }) {
                        Text(stringResource(R.string.chat_attachment_up))
                    }
                    Text(listOf(folder, dir).filter(String::isNotEmpty).joinToString("/").ifEmpty { "/" },
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                }
                when (val result = listed) {
                    null -> CircularProgressIndicator()
                    is Outcome.Failure -> DiagnosticText(result.diagnostics.first().message, color = MaterialTheme.colorScheme.error)
                    is Outcome.Success -> {
                        if (result.value.isEmpty()) Text(stringResource(R.string.chat_attachment_empty))
                        LazyColumn(Modifier.heightIn(max = 340.dp)) {
                            items(result.value.distinctBy(FileEntry::name).sortedWith(compareBy({ !it.dir }, { it.name })), key = FileEntry::name) { entry ->
                                val path = FileNames.join(dir, entry.name)
                                if (entry.dir) TextButton(enabled = !state.reading, onClick = { dir = path }) { Text(entry.name + "/") }
                                else FilterChip(selected = path in selected, enabled = !state.reading && (path in selected || selected.size < room),
                                    onClick = { selected = if (path in selected) selected - path else selected + path },
                                    label = { Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                            }
                        }
                    }
                }
                if (state.reading) Text(stringResource(R.string.chat_attachment_loading), style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !state.reading && place != null && selected.isNotEmpty() && selected.size <= room, onClick = {
                val paths = selected.toList()
                val expected = place
                state.reading = true
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            resolve(expected).then { target -> target.read(context) { tree ->
                                val revision = target.revision
                                Outcome.success(paths.map { path ->
                                    tree.read(path, ChatAttachments.MAX_BYTES).then { TextFile.decode(it, ChatAttachments.MAX_BYTES) }
                                        .map { ChatFileAttachments.Entry(path, it, revision) }
                                })
                            } }
                        }
                        when (result) {
                            is Outcome.Failure -> state.error = result.diagnostics.first().message
                            is Outcome.Success -> {
                                val errors = mutableListOf<String>()
                                for ((path, item) in paths.zip(result.value)) {
                                    state.add(item)
                                    state.error?.let { errors += "$path: $it" }
                                }
                                state.error = errors.distinct().joinToString("\n").ifEmpty { null }
                            }
                        }
                        onClose()
                    } finally { state.reading = false }
                }
            }) { Text(stringResource(R.string.chat_attachment_add_count, selected.size)) }
        },
        dismissButton = { TextButton(enabled = !state.reading, onClick = onClose) { Text(stringResource(R.string.routing_cancel)) } },
    )
}

private fun readAttachment(context: Context, uri: Uri): Outcome<ChatFileAttachments.Entry> {
    val max = ChatAttachments.MAX_BYTES
    val name = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: SecurityException) { null }
    catch (_: IllegalArgumentException) { null }
    val label = name.orEmpty().filterNot(Char::isISOControl).take(255).ifBlank { "файл" }
    val bytes = try {
        context.contentResolver.openInputStream(uri)?.use { SafTree.readLimited(it, max) }
    } catch (e: IOException) {
        return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "не прочитан: ${e.javaClass.simpleName}", label)
    } catch (e: SecurityException) {
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "нет доступа: ${e.javaClass.simpleName}", label)
    } catch (_: IllegalArgumentException) {
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "адрес файла недоступен", label)
    } ?: return Outcome.failure(DiagCode.VALUE_INVALID, "файл недоступен или больше ${max / 1024} КиБ", label)
    return TextFile.decode(bytes, max).map { ChatFileAttachments.Entry(label, it) }
}

package com.dpsmpx.dpai.android

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.ChatAttachmentSource
import com.dpsmpx.dpai.chatui.readChatDocument
import com.dpsmpx.dpai.chatui.ChatDocument
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.FileEntry
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ChatFileAttachments(private val limit: Int) {
    data class Entry(val name: String, val text: String, val projectRevision: String? = null, val reference: Boolean = false) {
        val part: Pair<String, String> get() = (if (reference) "Ссылка на $name" else name) to text
    }

    var files by mutableStateOf<List<Entry>>(emptyList())
        private set
    var image by mutableStateOf<ChatImage?>(null)
        private set
    var pdf by mutableStateOf<ChatPdf?>(null)
        private set
    var error by mutableStateOf<String?>(null)
    var reading by mutableStateOf(false)
    var pick: () -> Unit = {}
    var resolve: (() -> Outcome<ChatProjectFiles>)? = null

    fun message(text: String, resolveProject: (() -> Outcome<ChatProjectFiles>)? = resolve): Outcome<String> =
        buildMessage(text, resolveProject, null)

    data class CliSubmission(val text: String, val binding: com.dpsmpx.dpai.contexts.CliFileBinding?)

    /** Ссылки передаются отдельно от текста: очередь и handoff сохраняют привязку, не абсолютные пути. */
    fun cliSubmission(text: String, verify: (ChatProjectFiles, List<Entry>) -> Outcome<Unit>): Outcome<CliSubmission> {
        val references = files.filter(Entry::reference)
        val checked = buildMessage(text, resolve, verify, includeReferences = false)
        return checked.then { message ->
            if (references.isEmpty()) Outcome.success(CliSubmission(message, null))
            else {
                val revision = references.first().projectRevision
                    ?: return@then Outcome.failure(DiagCode.STATE_CONFLICT, "ссылка без привязки")
                val binding = try {
                    com.dpsmpx.dpai.contexts.CliFileBinding(revision, references.map { it.name }.distinct())
                } catch (_: IllegalArgumentException) {
                    return@then Outcome.failure(DiagCode.VALUE_INVALID, "неверная привязка ссылки")
                }
                Outcome.success(CliSubmission(message.ifBlank { "Прочитай приложенные файлы." }, binding))
            }
        }
    }

    private fun buildMessage(text: String, resolveProject: (() -> Outcome<ChatProjectFiles>)?,
                             verify: ((ChatProjectFiles, List<Entry>) -> Outcome<Unit>)?,
                             includeReferences: Boolean = true): Outcome<String> {
        val parts = files
        val references = parts.filter(Entry::reference)
        if (references.isNotEmpty() && (verify == null || references.any { it.projectRevision == null }))
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "живые ссылки требуют привязки CLI; выберите файлы заново")
        val project = parts.firstNotNullOfOrNull(Entry::projectRevision)
        if (project != null) {
            val place = when (val result = resolveProject?.invoke()) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value
                null -> null
            }
            val current = place?.revision
            if (current != project || parts.any { it.projectRevision != null && it.projectRevision != current }) {
                return Outcome.failure(DiagCode.STATE_CONFLICT, "проект, дерево или профиль контекста изменились. Уберите вложения проекта и выберите их заново")
            }
            if (references.isNotEmpty()) {
                when (val checked = requireNotNull(verify)(requireNotNull(place), references)) {
                    is Outcome.Failure -> return checked
                    is Outcome.Success -> Unit
                }
            }
        }
        return ChatAttachments.checkedMessage(chatQuestion(text, image, pdf),
            parts.filter { includeReferences || !it.reference }.map(Entry::part), limit)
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
    fun addImage(result: Outcome<ChatImage>) {
        when (result) {
            is Outcome.Failure -> error = result.diagnostics.first().message
            is Outcome.Success -> { image = result.value; error = null }
        }
    }
    fun removeImage() { image = null; error = null }
    fun addPdf(result: Outcome<ChatPdf>) {
        when (result) {
            is Outcome.Failure -> error = result.diagnostics.first().message
            is Outcome.Success -> { pdf = result.value; error = null }
        }
    }
    fun removePdf() { pdf = null; error = null }
    fun restore(entries: List<Entry>, attachedImage: ChatImage? = null, attachedPdf: ChatPdf? = null) {
        files = entries
        image = attachedImage
        pdf = attachedPdf
        error = null
    }
    fun clear() = restore(emptyList())
}

internal fun chatQuestion(text: String, image: ChatImage?, pdf: ChatPdf? = null): String = when {
    text.isNotBlank() -> text
    image != null && pdf != null -> "Опиши приложенные документ и изображение."
    pdf != null -> "Опиши приложенный документ."
    image != null -> "Опиши приложенное изображение."
    else -> text
}

@Composable
internal fun rememberChatAttachments(key: String, limit: Int, resolveProject: (() -> Outcome<ChatProjectFiles>)? = null,
                                    imageTypes: Set<String> = emptySet(), allowPdf: Boolean = false,
                                    allowProjectReferences: Boolean = false): ChatFileAttachments {
    val state = remember(key, limit) { ChatFileAttachments(limit) }
    state.resolve = resolveProject
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val maxFiles = pluralStringResource(R.plurals.chat_attachment_max_files, ChatAttachments.MAX_FILES, ChatAttachments.MAX_FILES)
    val oneImage = stringResource(R.string.chat_image_one)
    val imageNotSupported = stringResource(R.string.chat_image_model_required)
    val onePdf = stringResource(R.string.chat_pdf_one)
    val pdfNotSupported = stringResource(R.string.chat_pdf_model_required)
    var chooseSource by remember(key) { mutableStateOf(false) }
    var chooseProject by remember(key) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !state.reading) scope.launch {
            state.reading = true
            try {
                val errors = mutableListOf<String>()
                state.error = null
                var pickedImage = false
                var pickedPdf = false
                val limit = ChatAttachments.MAX_FILES + 2
                for (uri in uris.take(limit)) {
                    val declared = withContext(Dispatchers.IO) {
                        runCatching { context.contentResolver.getType(uri) }.getOrNull()
                    }
                    val readLimit = if (genericAttachmentMime(declared) || declared in ChatImage.mediaTypes ||
                        declared == ChatPdf.MEDIA_TYPE) maxOf(ChatImage.MAX_BYTES, ChatPdf.MAX_BYTES).toLong()
                    else ChatAttachments.MAX_BYTES
                    val file = when (val result = withContext(Dispatchers.IO) { readChatDocument(context, uri, readLimit) }) {
                        is Outcome.Failure -> {
                            errors += result.diagnostics.first().message
                            continue
                        }
                        is Outcome.Success -> result.value
                    }
                    val type = attachmentMediaType(declared, file.bytes)
                    if (type in ChatImage.mediaTypes) {
                        when {
                            type !in imageTypes -> errors += imageNotSupported
                            pickedImage -> errors += oneImage
                            else -> {
                                val result = withContext(Dispatchers.IO) { decodeChatImage(file, imageTypes) }
                                state.addImage(result)
                                pickedImage = result is Outcome.Success
                                state.error?.let(errors::add)
                            }
                        }
                    } else if (type == ChatPdf.MEDIA_TYPE) {
                        when {
                            !allowPdf -> errors += pdfNotSupported
                            pickedPdf -> errors += onePdf
                            else -> {
                                val result = withContext(Dispatchers.IO) { inspectChatPdf(context, file) }
                                state.addPdf(result)
                                pickedPdf = result is Outcome.Success
                                state.error?.let(errors::add)
                            }
                        }
                    } else if (state.files.size >= ChatAttachments.MAX_FILES) {
                        errors += maxFiles
                    } else {
                        state.add(withContext(Dispatchers.Default) {
                            ChatAttachments.decode(file.bytes).map { ChatFileAttachments.Entry(file.name, it) }
                        })
                        state.error?.let(errors::add)
                    }
                }
                if (uris.size > limit) errors += maxFiles
                state.error = errors.distinct().joinToString("\n").ifEmpty { null }
            } finally { state.reading = false }
        }
    }
    val device = { launcher.launch(arrayOf("*/*")) }
    val imagePicker = if (imageTypes.isNotEmpty()) rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !state.reading) scope.launch {
            state.reading = true
            try {
                state.addImage(withContext(Dispatchers.IO) { readChatImage(context, uri, imageTypes) })
            } finally { state.reading = false }
        }
    } else null
    val pdfPicker = if (allowPdf) rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !state.reading) scope.launch {
            state.reading = true
            try {
                state.addPdf(withContext(Dispatchers.IO) { readChatPdf(context, uri) })
            } finally { state.reading = false }
        }
    } else null
    state.pick = { if (resolveProject == null && imagePicker == null && pdfPicker == null) device() else chooseSource = true }
    if (chooseSource) ChatAttachmentSource(
        onProject = resolveProject?.let { { chooseSource = false; chooseProject = true } },
        onDevice = { chooseSource = false; device() },
        onDismiss = { chooseSource = false },
        onImage = imagePicker?.let { { chooseSource = false; it.launch(imageTypes.toTypedArray()) } },
        onPdf = pdfPicker?.let { { chooseSource = false; it.launch(arrayOf(ChatPdf.MEDIA_TYPE)) } },
    )
    if (chooseProject) ChatProjectPicker(state, allowProjectReferences, onClose = { chooseProject = false })
    return state
}

/** Проверка через то же фильтрованное дерево, без загрузки байтов файла. */
internal fun projectFileReference(place: ChatProjectFiles, tree: com.dpsmpx.dpai.files.FileTree, path: String): Outcome<ChatFileAttachments.Entry> {
    if (!FileNames.pathValid(path)) return Outcome.failure(DiagCode.VALUE_INVALID, "неверный путь файла")
    return tree.list(FileNames.parent(path)).then { entries ->
        val entry = entries.firstOrNull { !it.dir && it.name == FileNames.name(path) }
            ?: return@then Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "файл недоступен в рабочем дереве", path)
        val root = com.dpsmpx.dpai.core.serialization.CanonicalJson.write(com.dpsmpx.dpai.core.serialization.JsonString(place.root))
        val name = com.dpsmpx.dpai.core.serialization.CanonicalJson.write(com.dpsmpx.dpai.core.serialization.JsonString(path))
        Outcome.success(ChatFileAttachments.Entry(path,
            "Ссылка на существующий файл, не снимок содержимого. Корень рабочего дерева: $root. Относительный путь: $name. Размер при выборе: ${entry.size} байт. Прочитай нужные части штатными инструментами CLI только в этом дереве; если дерево или файл недоступны, сообщи об этом, не подменяй другим файлом.",
            place.revision, reference = true))
    }
}

internal fun verifyBoundChatReferences(context: Context, place: ChatProjectFiles,
                                      binding: com.dpsmpx.dpai.contexts.CliFileBinding): Outcome<Unit> {
    if (place.revision != binding.revision)
        return Outcome.failure(DiagCode.STATE_CONFLICT, "место или профиль ссылок изменились")
    return place.read(context) { tree ->
        for (path in binding.paths) {
            val checked = projectFileReference(place, tree, path)
            if (checked is Outcome.Failure) return@read checked
        }
        Outcome.success(Unit)
    }
}

internal fun verifyChatReferences(context: Context, place: ChatProjectFiles, entries: List<ChatFileAttachments.Entry>): Outcome<Unit> =
    place.read(context) { tree ->
        for (entry in entries) {
            when (val current = projectFileReference(place, tree, entry.name)) {
                is Outcome.Failure -> return@read current
                is Outcome.Success -> Unit
            }
        }
        Outcome.success(Unit)
    }

private suspend fun readChatPdf(context: Context, uri: Uri): Outcome<ChatPdf> =
    when (val file = readChatDocument(context, uri, ChatPdf.MAX_BYTES.toLong())) {
        is Outcome.Failure -> file
        is Outcome.Success -> inspectChatPdf(context, file.value)
    }

/** Некоторые SAF-провайдеры не знают MIME; имя файла не является доказательством формата. */
internal fun genericAttachmentMime(type: String?): Boolean =
    type.isNullOrBlank() || type == "application/octet-stream" || type == "binary/octet-stream" || type == "*/*"

internal fun attachmentMediaType(declared: String?, bytes: ByteArray): String? {
    if (!genericAttachmentMime(declared)) return declared
    fun prefix(vararg values: Int): Boolean =
        bytes.size >= values.size && values.indices.all { (bytes[it].toInt() and 255) == values[it] }
    return when {
        ChatPdf.hasHeader(bytes) -> ChatPdf.MEDIA_TYPE
        prefix(137, 80, 78, 71, 13, 10, 26, 10) -> "image/png"
        prefix(255, 216, 255) -> "image/jpeg"
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> ChatImage.WEBP
        else -> null
    }
}

private fun readChatImage(context: Context, uri: Uri, allowed: Set<String>): Outcome<ChatImage> =
    readChatDocument(context, uri, ChatImage.MAX_BYTES.toLong()).then { decodeChatImage(it, allowed) }

private fun decodeChatImage(file: ChatDocument, allowed: Set<String>): Outcome<ChatImage> {
    val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(file.bytes, 0, file.bytes.size, dimensions)
    val actual = dimensions.outMimeType
    if (actual != null && actual !in allowed) {
        return Outcome.failure(DiagCode.VALUE_INVALID, "формат изображения не поддерживается выбранной моделью")
    }
    return ChatImage.fromBytes(file.name, actual, dimensions.outWidth, dimensions.outHeight, file.bytes)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ChatAttachmentChips(state: ChatFileAttachments, enabled: Boolean = true,
                                 files: List<ChatFileAttachments.Entry> = state.files, image: ChatImage? = state.image,
                                 pdf: ChatPdf? = state.pdf) {
    if (state.reading) Text(stringResource(R.string.chat_attachment_loading), style = MaterialTheme.typography.labelSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        image?.let {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ChatPicture(it)
                FilterChip(selected = true, enabled = enabled, onClick = state::removeImage,
                    label = { Text(it.name + if (enabled) " ✕" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
        }
        pdf?.let {
            FilterChip(selected = true, enabled = enabled, onClick = state::removePdf,
                label = { Text(it.name + if (enabled) " ✕" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
        files.forEach { file ->
            FilterChip(selected = true, enabled = enabled, onClick = { state.remove(file) },
                label = { Text((if (file.reference) "↗ " else "") + file.name + if (enabled) " ✕" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
}

@Composable
private fun ChatProjectPicker(state: ChatFileAttachments, allowReferences: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var place by remember { mutableStateOf<ChatProjectFiles?>(null) }
    var dir by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var references by remember { mutableStateOf(false) }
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
        title = { Text(stringResource(com.dpsmpx.dpai.chatui.R.string.chat_attachment_project)) },
        text = {
            Column {
                if (allowReferences) {
                    FilterChip(selected = references, enabled = !state.reading, onClick = { references = !references },
                        label = { Text(stringResource(R.string.chat_attachment_live_reference)) })
                    if (references) Text(stringResource(R.string.chat_attachment_live_reference_hint), style = MaterialTheme.typography.bodySmall)
                }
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
                val asReferences = allowReferences && references
                val expected = place
                state.reading = true
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            resolve(expected).then { target -> target.read(context) { tree ->
                                val revision = target.revision
                                Outcome.success(paths.map { path ->
                                    if (asReferences) projectFileReference(target, tree, path)
                                    else tree.read(path, ChatAttachments.MAX_BYTES).then { ChatAttachments.decode(it) }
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

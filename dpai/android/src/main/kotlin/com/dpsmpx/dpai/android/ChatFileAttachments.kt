package com.dpsmpx.dpai.android

import android.content.Context
import android.graphics.BitmapFactory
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
import com.dpsmpx.dpai.chatui.ChatDocument
import com.dpsmpx.dpai.chatui.readChatDocument
import com.dpsmpx.dpai.chatui.withChatDocument
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.media.Heif
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.FileEntry
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.providers.ApiChatOptions
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ChatFileAttachments(private val limit: Int) {
    data class Entry(val name: String, val text: String, val projectRevision: String? = null, val reference: Boolean = false) {
        val part: Pair<String, String> get() = (if (reference) "Ссылка на $name" else name) to text
    }

    var files by mutableStateOf<List<Entry>>(emptyList())
        private set
    var images by mutableStateOf<List<ChatImage>>(emptyList())
        private set
    var pdfs by mutableStateOf<List<ChatPdf>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
    val hasProjectFiles: Boolean get() = files.any { it.projectRevision != null } ||
        images.any { it.projectRevision != null } || pdfs.any { it.projectRevision != null }
    var snapshotOnly = false
    var reading by mutableStateOf(false)
    var pick: () -> Unit = {}
    var resolve: (() -> Outcome<ChatProjectFiles>)? = null

    fun message(text: String, resolveProject: (() -> Outcome<ChatProjectFiles>)? = resolve): Outcome<String> =
        buildMessage(text, resolveProject, null)

    data class CliSubmission(val text: String, val binding: com.dpsmpx.dpai.contexts.CliFileBinding?)

    /** Ссылки передаются отдельно от текста: очередь и handoff сохраняют привязку, не абсолютные пути. */
    fun cliSubmission(text: String, verify: (ChatProjectFiles, List<Entry>) -> Outcome<Unit>): Outcome<CliSubmission> {
        val references = files.filter(Entry::reference)
        if (snapshotOnly && references.isNotEmpty())
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "для другого проекта можно приложить только снимки файлов")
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
        val revisions = parts.mapNotNull(Entry::projectRevision) + images.mapNotNull(ChatImage::projectRevision) +
            pdfs.mapNotNull(ChatPdf::projectRevision)
        if (revisions.isNotEmpty()) {
            val place = when (val result = resolveProject?.invoke()) {
                is Outcome.Failure -> return result
                is Outcome.Success -> result.value
                null -> null
            }
            val current = place?.revision
            if (revisions.any { it != current }) {
                return Outcome.failure(DiagCode.STATE_CONFLICT, "проект, дерево или профиль контекста изменились. Уберите вложения проекта и выберите их заново")
            }
            if (references.isNotEmpty()) {
                when (val checked = requireNotNull(verify)(requireNotNull(place), references)) {
                    is Outcome.Failure -> return checked
                    is Outcome.Success -> Unit
                }
            }
        }
        return ChatAttachments.checkedMessage(chatQuestion(text, images, pdfs),
            parts.filter { includeReferences || !it.reference }.map(Entry::part), limit)
    }

    fun checkAddition(entry: Entry): Outcome<String> =
        ChatAttachments.checkedMessage("", (files + entry).distinct().map(Entry::part), limit)

    fun add(result: Outcome<Entry>) {
        when (result) {
            is Outcome.Failure -> error = result.diagnostics.first().message
            is Outcome.Success -> {
                val next = (files + result.value).distinct()
                error = when (val checked = checkAddition(result.value)) {
                    is Outcome.Failure -> checked.diagnostics.first().message
                    is Outcome.Success -> null.also { files = next }
                }
            }
        }
    }

    fun accept(picked: Outcome<ChatSnapshot>, maxFiles: String): String? {
        when (picked) {
            is Outcome.Failure -> return picked.diagnostics.first().message
            is Outcome.Success -> when (val item = picked.value) {
                is ChatSnapshot.Image -> addImage(Outcome.success(item.value))
                is ChatSnapshot.Pdf -> addPdf(Outcome.success(item.value))
                is ChatSnapshot.Text -> if (files.size >= ChatAttachments.MAX_FILES) return maxFiles
                    else add(Outcome.success(item.value))
            }
        }
        return error
    }

    fun remove(entry: Entry) { files = files - entry; error = null }
    fun addImage(result: Outcome<ChatImage>) {
        when (result) {
            is Outcome.Failure -> error = result.diagnostics.first().message
            is Outcome.Success -> {
                val next = images + result.value
                error = ApiChatOptions.binaryAttachmentFailure(next, pdfs)?.errors?.first()?.message
                if (error == null) images = next
            }
        }
    }
    fun removeImage(image: ChatImage) { images = images - image; error = null }
    fun addPdf(result: Outcome<ChatPdf>) {
        when (result) {
            is Outcome.Failure -> error = result.diagnostics.first().message
            is Outcome.Success -> {
                val next = pdfs + result.value
                error = ApiChatOptions.binaryAttachmentFailure(images, next)?.errors?.first()?.message
                if (error == null) pdfs = next
            }
        }
    }
    fun removePdf(pdf: ChatPdf) { pdfs = pdfs - pdf; error = null }
    fun restore(entries: List<Entry>, attachedImages: List<ChatImage> = emptyList(), attachedPdfs: List<ChatPdf> = emptyList()) {
        val invalid = ApiChatOptions.binaryAttachmentFailure(attachedImages, attachedPdfs)
        if (invalid != null) {
            error = invalid.errors.first().message
            return
        }
        files = entries
        images = attachedImages.toList()
        pdfs = attachedPdfs.toList()
        error = null
    }
    fun clear() = restore(emptyList())
}

internal fun chatQuestion(text: String, image: ChatImage?, pdf: ChatPdf? = null): String =
    chatQuestion(text, listOfNotNull(image), listOfNotNull(pdf))

internal fun chatQuestion(text: String, images: List<ChatImage>, pdfs: List<ChatPdf>): String = when {
    text.isNotBlank() -> text
    images.size + pdfs.size > 2 || images.size > 1 || pdfs.size > 1 -> "Опиши приложенные файлы."
    images.isNotEmpty() && pdfs.isNotEmpty() -> "Опиши приложенные документ и изображение."
    pdfs.isNotEmpty() -> "Опиши приложенный документ."
    images.isNotEmpty() -> "Опиши приложенное изображение."
    else -> text
}

@Composable
internal fun rememberChatAttachments(key: String, limit: Int, resolveProject: (() -> Outcome<ChatProjectFiles>)? = null,
                                    imageTypes: Set<String> = emptySet(), allowPdf: Boolean = false,
                                    allowProjectReferences: Boolean = false, snapshotOnly: Boolean = false,
                                    agentModel: DemoModel? = null,
                                    session: com.dpsmpx.dpai.ui.SessionScreen? = null,
                                    copyDevice: ((ChatProjectFiles, CliImportFile, List<ChatFileAttachments.Entry>, () -> Boolean) -> Outcome<ChatFileAttachments.Entry>)? = null): ChatFileAttachments {
    val state = remember(key, limit) { ChatFileAttachments(limit) }
    state.resolve = resolveProject
    state.snapshotOnly = snapshotOnly
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val maxFiles = pluralStringResource(R.plurals.chat_attachment_max_files, ChatAttachments.MAX_FILES, ChatAttachments.MAX_FILES)
    val pickerTypes = if ("image/png" in imageTypes) imageTypes + convertibleImages else imageTypes
    val imageNotSupported = stringResource(R.string.chat_image_model_required)
    val pdfNotSupported = stringResource(R.string.chat_pdf_model_required)
    val reader = ChatSnapshotReader(pickerTypes, allowPdf, imageNotSupported, pdfNotSupported,
        ::readChatImage, { inspectChatPdf(context, it) })
    var chooseAgent by remember(key) { mutableStateOf(false) }
    var chooseSource by remember(key) { mutableStateOf(false) }
    var chooseProject by remember(key) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !state.reading) scope.launch {
            state.reading = true
            try {
                val errors = mutableListOf<String>()
                state.error = null
                val limit = ChatAttachments.MAX_FILES + ApiChatOptions.MAX_BINARY_ATTACHMENTS
                for (uri in uris.take(limit)) {
                    val picked = withContext(Dispatchers.IO) {
                        val declared = runCatching { context.contentResolver.getType(uri) }.getOrNull()
                        readChatDocument(context, uri, reader.maxBytes).then { reader.decode(it, declared) }
                    }
                    state.accept(picked, maxFiles)?.let(errors::add)
                }
                if (uris.size > limit) errors += maxFiles
                state.error = errors.distinct().joinToString("\n").ifEmpty { null }
            } finally { state.reading = false }
        }
    }
    val device = { launcher.launch(arrayOf("*/*")) }
    var importPlace by remember(key) { mutableStateOf<ChatProjectFiles?>(null) }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expected = importPlace
        importPlace = null
        if (uri != null && expected != null && copyDevice != null && !state.reading) scope.launch {
            state.reading = true
            try {
                val existing = state.files
                state.add(withContext(Dispatchers.IO) {
                    val cancelled = { !isActive }
                    withChatDocument(context, uri) { name, input ->
                        stageCliDeviceFile(context.cacheDir, name, input, cancelled) { file ->
                            copyDevice(expected, file, existing, cancelled)
                        }
                    }
                })
            } finally { state.reading = false }
        }
    }
    fun pickImport() {
        if (state.reading || copyDevice == null) return
        scope.launch {
            state.reading = true
            try {
                when (val result = withContext(Dispatchers.IO) { state.resolve?.invoke() }) {
                    is Outcome.Success -> {
                        importPlace = result.value
                        importPicker.launch(arrayOf("*/*"))
                    }
                    is Outcome.Failure -> state.error = result.diagnostics.first().message
                    null -> state.error = "рабочее дерево недоступно"
                }
            } finally { state.reading = false }
        }
    }
    state.pick = { if (resolveProject == null && imageTypes.isEmpty() && !allowPdf) device() else chooseSource = true }
    if (chooseSource) ChatAttachmentSource(
        onAgent = resolveProject?.takeUnless { snapshotOnly }?.let { { chooseSource = false; chooseAgent = true } },
        onProject = resolveProject?.let { { chooseSource = false; chooseProject = true } },
        onDevice = { chooseSource = false; device() },
        onDismiss = { chooseSource = false },
        onImage = if (imageTypes.isNotEmpty()) ({ chooseSource = false; launcher.launch(pickerTypes.toTypedArray()) }) else null,
        onPdf = if (allowPdf) ({ chooseSource = false; launcher.launch(arrayOf(ChatPdf.MEDIA_TYPE)) }) else null,
        onCopyDevice = copyDevice?.takeUnless { snapshotOnly }?.let { { chooseSource = false; pickImport() } },
    )
    if (chooseAgent) AgentBookDialog(state, agentModel, key, session) { chooseAgent = false }
    if (chooseProject) ChatProjectPicker(state, allowProjectReferences && !snapshotOnly, reader, maxFiles, onClose = { chooseProject = false })
    return state
}

/** Проверка через то же фильтрованное дерево, без загрузки байтов файла. */
internal fun projectFileReference(place: ChatProjectFiles, tree: com.dpsmpx.dpai.files.FileTree, path: String): Outcome<ChatFileAttachments.Entry> {
    if (!FileNames.pathValid(path)) return Outcome.failure(DiagCode.VALUE_INVALID, "неверный путь файла")
    return tree.list(FileNames.parent(path)).then { entries ->
        val entry = entries.firstOrNull { !it.dir && it.name == FileNames.name(path) }
            ?: return@then Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "файл недоступен в рабочем дереве", path)
        Outcome.success(cliFileReference(place, path, entry.size))
    }
}

internal fun cliFileReference(place: ChatProjectFiles, path: String, size: Long): ChatFileAttachments.Entry {
    val root = com.dpsmpx.dpai.core.serialization.CanonicalJson.write(com.dpsmpx.dpai.core.serialization.JsonString(place.root))
    val name = com.dpsmpx.dpai.core.serialization.CanonicalJson.write(com.dpsmpx.dpai.core.serialization.JsonString(path))
    return ChatFileAttachments.Entry(path,
        "Ссылка на существующий файл, не снимок содержимого. Корень рабочего дерева: $root. Относительный путь: $name. Размер при выборе: $size байт. Прочитай нужные части штатными инструментами CLI только в этом дереве; если дерево или файл недоступны, сообщи об этом, не подменяй другим файлом.",
        place.revision, reference = true)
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

private fun readChatImage(file: ChatDocument, detectedType: String): Outcome<ChatImage> {
    if (file.bytes.size > ChatImage.MAX_BYTES)
        return Outcome.failure(DiagCode.VALUE_INVALID, "изображение больше ${ChatImage.MAX_BYTES shr 20} МиБ")
    if (detectedType in convertibleImages) return convertChatImage(file, detectedType)
    val dimensions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(file.bytes, 0, file.bytes.size, dimensions)
    val type = detectedType.takeIf { Heif.matchesMime(it, dimensions.outMimeType) }
    return ChatImage.fromBytes(file.name, type, dimensions.outWidth, dimensions.outHeight, file.bytes)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ChatAttachmentChips(state: ChatFileAttachments, enabled: Boolean = true,
                                 files: List<ChatFileAttachments.Entry> = state.files, images: List<ChatImage> = state.images,
                                 pdfs: List<ChatPdf> = state.pdfs) {
    if (state.reading) Text(stringResource(R.string.chat_attachment_loading), style = MaterialTheme.typography.labelSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        images.forEach {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ChatPicture(it)
                FilterChip(selected = true, enabled = enabled, onClick = { state.removeImage(it) },
                    label = { Text(it.name + if (enabled) " ✕" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) })
            }
        }
        pdfs.forEach {
            FilterChip(selected = true, enabled = enabled, onClick = { state.removePdf(it) },
                label = { Text(it.name + if (enabled) " ✕" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
        files.forEach { file ->
            FilterChip(selected = true, enabled = enabled, onClick = { state.remove(file) },
                label = { Text((if (file.reference) "↗ " else "") + file.name + if (enabled) " ✕" else "", maxLines = 1, overflow = TextOverflow.Ellipsis) })
        }
    }
}

@Composable
private fun ChatProjectPicker(state: ChatFileAttachments, allowReferences: Boolean,
                              reader: ChatSnapshotReader, maxFiles: String, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var place by remember { mutableStateOf<ChatProjectFiles?>(null) }
    var dir by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var references by remember { mutableStateOf(false) }
    var listed by remember(dir) { mutableStateOf<Outcome<List<FileEntry>>?>(null) }
    val binaryRoom = if (references || !reader.supportsMedia) 0 else
        (ApiChatOptions.MAX_BINARY_ATTACHMENTS - state.images.size - state.pdfs.size).coerceAtLeast(0)
    val room = (ChatAttachments.MAX_FILES - state.files.size).coerceAtLeast(0) + binaryRoom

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
                if (reader.supportsMedia) Text(stringResource(R.string.chat_project_media_hint), style = MaterialTheme.typography.bodySmall)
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
                                val errors = mutableListOf<String>()
                                val revision = target.revision
                                for (path in paths) {
                                    if (!isActive) break
                                    val picked = if (asReferences) projectFileReference(target, tree, path).map { ChatSnapshot.Text(it) }
                                        else reader.readProject(tree, path, revision)
                                    withContext(Dispatchers.Main) {
                                        val named = if (state.snapshotOnly) picked.map { item ->
                                            if (item is ChatSnapshot.Text) ChatSnapshot.Text(item.value.copy(
                                                name = "Снимок другого проекта ${FileNames.name(target.root.trimEnd('/'))}/${item.value.name}"))
                                            else item
                                        } else picked
                                        state.accept(named, maxFiles)?.let { errors += "$path: $it" }
                                    }
                                }
                                Outcome.success(errors)
                            } }
                        }
                        state.error = when (result) {
                            is Outcome.Failure -> result.diagnostics.first().message
                            is Outcome.Success -> result.value.distinct().joinToString("\n").ifEmpty { null }
                        }
                        onClose()
                    } finally { state.reading = false }
                }
            }) { Text(stringResource(R.string.chat_attachment_add_count, selected.size)) }
        },
        dismissButton = { TextButton(enabled = !state.reading, onClick = onClose) { Text(stringResource(R.string.routing_cancel)) } },
    )
}

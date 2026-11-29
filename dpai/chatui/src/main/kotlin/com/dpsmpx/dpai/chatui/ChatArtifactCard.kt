package com.dpsmpx.dpai.chatui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.TextFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val artifactIo = Dispatchers.IO.limitedParallelism(2)

/** Источник предоставляется оболочкой после проверки привязки к сообщению (D-226). */
interface ChatArtifactFile {
    val path: String
    val label: String get() = path
    val isImage: Boolean get() = TextFile.isImage(FileNames.name(path))
    val textPreview: String? get() = null

    fun preview(context: Context, maxSide: Int, cancelled: () -> Boolean): Outcome<ImageBitmap> =
        Outcome.failure(DiagCode.UNSUPPORTED, "Предпросмотр файла недоступен", path)

    fun sourceFolder(context: Context): Outcome<Uri?> = Outcome.success(null)
    fun save(context: Context, folder: Uri, cancelled: () -> Boolean): Outcome<Uri>
}

@Composable
fun ChatArtifactCard(
    file: ChatArtifactFile,
    diagnostic: @Composable (String) -> Unit = { Text(it, style = MaterialTheme.typography.labelSmall) },
) {
    key(file) { ArtifactCard(file, diagnostic) }
}

@Composable
private fun ArtifactCard(file: ChatArtifactFile, diagnostic: @Composable (String) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val name = FileNames.name(file.path)
    val image = file.isImage
    val noFolder = stringResource(R.string.chat_artifact_no_folder)
    val savedLabel = stringResource(R.string.chat_artifact_saved)
    var thumbnail by remember { mutableStateOf<ImageBitmap?>(null) }
    var full by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var openAfter by rememberSaveable { mutableStateOf(false) }
    var folder by rememberSaveable { mutableStateOf<Uri?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(file, image) {
        if (image) thumbnail = withContext(artifactIo) { file.preview(app, 192) { !isActive }.valueOrNull() }
    }

    fun browse(directory: Uri) {
        if (!ChatArtifactDestination.openFolder(context, directory)) note = noFolder
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { selected ->
        if (selected == null) return@rememberLauncherForActivityResult
        busy = true
        note = null
        scope.launch {
            try {
                when (val result = withContext(artifactIo) { file.save(app, selected) { !isActive } }) {
                    is Outcome.Failure -> note = result.errors.first().message
                    is Outcome.Success -> {
                        folder = result.value
                        note = savedLabel
                        if (openAfter) browse(result.value)
                    }
                }
            } finally { busy = false }
        }
    }
    fun chooseFolder(open: Boolean) {
        openAfter = open
        if (runCatching { picker.launch(null) }.isFailure) note = noFolder
    }

    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            thumbnail?.let { picture ->
                Image(picture, contentDescription = name, Modifier.fillMaxWidth().height(96.dp).clickable { full = true },
                    contentScale = ContentScale.Fit)
            }
            Text(file.label, Modifier.fillMaxWidth().clickable(enabled = !busy) {
                val saved = folder
                if (saved != null) browse(saved)
                else {
                    busy = true
                    scope.launch {
                        try {
                            when (val result = withContext(artifactIo) { file.sourceFolder(app) }) {
                                is Outcome.Failure -> note = result.errors.first().message
                                is Outcome.Success -> result.value?.let(::browse) ?: chooseFolder(true)
                            }
                        } finally { busy = false }
                    }
                }
            }.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (image && thumbnail == null || file.textPreview != null) TextButton(enabled = !busy, onClick = { full = true }) {
                    Text(stringResource(R.string.chat_artifact_preview))
                }
                TextButton(enabled = !busy, onClick = { chooseFolder(false) }) { Text(stringResource(R.string.chat_artifact_save)) }
                if (busy) Text(stringResource(R.string.chat_artifact_preparing), style = MaterialTheme.typography.labelSmall)
            }
            note?.let { diagnostic(it) }
        }
    }
    if (full) PreviewDialog(name, close = { full = false }) {
        val text = file.textPreview
        if (text == null) ArtifactImage(file, name, diagnostic)
        else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Clipboard.Sensitive {
                SelectionContainer {
                    Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ArtifactImage(file: ChatArtifactFile, name: String, diagnostic: @Composable (String) -> Unit) {
    val app = LocalContext.current.applicationContext
    var loaded by remember(file) { mutableStateOf<Outcome<ImageBitmap>?>(null) }
    LaunchedEffect(file) { loaded = withContext(artifactIo) { file.preview(app, 2048) { !isActive } } }
    when (val result = loaded) {
        null -> CircularProgressIndicator()
        is Outcome.Failure -> diagnostic(result.errors.first().message)
        is Outcome.Success -> Image(result.value, contentDescription = name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

@Composable
private fun PreviewDialog(name: String, close: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                    TextButton(onClick = close) { Text(stringResource(R.string.chat_artifact_close)) }
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    content()
                }
            }
        }
    }
}

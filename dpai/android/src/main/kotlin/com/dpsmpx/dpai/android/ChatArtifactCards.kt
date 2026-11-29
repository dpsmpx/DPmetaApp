package com.dpsmpx.dpai.android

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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.TextFile
import com.dpsmpx.dpai.ui.ChatArtifacts
import com.dpsmpx.dpai.ui.Rendered
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val artifactIo = Dispatchers.IO.limitedParallelism(2)

@Composable
internal fun ChatArtifactCards(files: ChatArtifactFiles, rendered: Rendered) {
    val paths = remember(rendered) { ChatArtifacts.paths(rendered) }
    for (path in paths) androidx.compose.runtime.key(files, path) { ChatArtifactCard(files, path) }
}

@Composable
private fun ChatArtifactCard(files: ChatArtifactFiles, path: String) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val name = FileNames.name(path)
    val image = TextFile.isImage(name)
    val noFolder = stringResource(R.string.chat_artifact_no_folder)
    val savedLabel = stringResource(R.string.chat_artifact_saved)
    var thumbnail by remember { mutableStateOf<ImageBitmap?>(null) }
    var full by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var openAfter by rememberSaveable { mutableStateOf(false) }
    var folder by rememberSaveable { mutableStateOf<Uri?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(files, path, image) {
        if (image) thumbnail = withContext(artifactIo) { files.image(app, path, 192) { !isActive }.valueOrNull() }
    }

    fun browse(directory: Uri) {
        if (!ChatArtifactFiles.openFolder(context, directory)) note = noFolder
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { selected ->
        if (selected == null) return@rememberLauncherForActivityResult
        busy = true
        note = null
        scope.launch {
            try {
                when (val result = withContext(artifactIo) { files.save(app, path, selected) { !isActive } }) {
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
            Text(path, Modifier.fillMaxWidth().clickable(enabled = !busy) {
                val saved = folder
                if (saved != null) browse(saved)
                else {
                    busy = true
                    scope.launch {
                        try {
                            when (val result = withContext(artifactIo) { files.localFolder(app, path) }) {
                                is Outcome.Failure -> note = result.errors.first().message
                                is Outcome.Success -> result.value?.let(::browse) ?: chooseFolder(true)
                            }
                        } finally { busy = false }
                    }
                }
            }.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (image && thumbnail == null) TextButton(enabled = !busy, onClick = { full = true }) {
                    Text(stringResource(R.string.chat_artifact_preview))
                }
                TextButton(enabled = !busy, onClick = { chooseFolder(false) }) { Text(stringResource(R.string.chat_artifact_save)) }
                if (busy) Text(stringResource(R.string.chat_artifact_preparing), style = MaterialTheme.typography.labelSmall)
            }
            note?.let { DiagnosticText(it, style = MaterialTheme.typography.labelSmall) }
        }
    }
    if (full) ChatArtifactImage(files, path) { full = false }
}

@Composable
private fun ChatArtifactImage(files: ChatArtifactFiles, path: String, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    var loaded by remember(files, path) { mutableStateOf<Outcome<ImageBitmap>?>(null) }
    LaunchedEffect(files, path) { loaded = withContext(artifactIo) { files.image(app, path, 2048) { !isActive } } }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(FileNames.name(path), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                    TextButton(onClick = close) { Text(stringResource(R.string.chat_artifact_close)) }
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    when (val result = loaded) {
                        null -> CircularProgressIndicator()
                        is Outcome.Failure -> DiagnosticText(result.errors.first().message)
                        is Outcome.Success -> Image(result.value, contentDescription = FileNames.name(path), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                }
            }
        }
    }
}

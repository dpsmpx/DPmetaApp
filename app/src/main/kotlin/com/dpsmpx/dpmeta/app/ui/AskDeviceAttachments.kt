package com.dpsmpx.dpmeta.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dpsmpx.dpai.chatui.readChatTextDocument
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpmeta.app.screens.AskActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class AskDevicePicker(val reading: Boolean, val pick: () -> Unit)

@Composable
internal fun rememberAskDevicePicker(
    draftKey: String,
    room: Int,
    enabled: Boolean,
    onFiles: (List<AskActions.AttachedDocument>, List<String>) -> Unit,
): AskDevicePicker = key(draftKey) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val currentRoom by rememberUpdatedState(room)
    val canPick by rememberUpdatedState(enabled)
    val picked by rememberUpdatedState(onFiles)
    var reading by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!canPick || reading || uris.isEmpty()) return@rememberLauncherForActivityResult
        reading = true
        val available = currentRoom.coerceAtLeast(0)
        scope.launch {
            try {
                val files = mutableListOf<AskActions.AttachedDocument>()
                val errors = mutableListOf<String>()
                for (uri in uris.take(available)) {
                    when (val result = withContext(Dispatchers.IO) { readChatTextDocument(context, uri) }) {
                        is Outcome.Failure -> result.diagnostics.first().let { error ->
                            errors += listOfNotNull(error.subject, error.message).joinToString(" — ")
                        }
                        is Outcome.Success -> {
                            val name = FileNames.name(result.value.name.replace('\\', '/')).ifBlank { "файл" }
                            files += AskActions.AttachedDocument("Устройство:$name", name, result.value.text)
                        }
                    }
                }
                if (uris.size > available) errors += "Можно приложить до ${ChatAttachments.MAX_FILES} файлов."
                if (canPick) picked(files, errors)
            } finally {
                reading = false
            }
        }
    }
    AskDevicePicker(reading) { if (!reading && canPick && currentRoom > 0) launcher.launch(arrayOf("*/*")) }
}

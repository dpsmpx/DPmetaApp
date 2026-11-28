package com.dpsmpx.dpai.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.dpsmpx.dpai.core.result.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Один явный выбор UTF-8-вложения для API и CLI, с прежними пределами и диагностикой. */
internal class ChatFileAttachments {
    var files by mutableStateOf<List<Pair<String, String>>>(emptyList())
    var error by mutableStateOf<String?>(null)
    var reading by mutableStateOf(false)
    var pick: () -> Unit = {}
    fun message(text: String): String = com.dpsmpx.dpai.files.ChatAttachments.message(text, files)
    fun clear() { files = emptyList(); error = null }
}

@Composable
internal fun rememberChatAttachments(key: String): ChatFileAttachments {
    val state = remember(key) { ChatFileAttachments() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            state.reading = true
            try { when (val result = withContext(Dispatchers.IO) { readAttachment(context, uri) }) {
                is Outcome.Success -> { state.files = state.files + result.value; state.error = null }
                is Outcome.Failure -> state.error = result.errors.joinToString("; ") { it.message }
            } } finally { state.reading = false }
        }
    }
    state.pick = { launcher.launch(arrayOf("text/*", "application/json", "application/xml", "application/x-sh", "*/*")) }
    return state
}

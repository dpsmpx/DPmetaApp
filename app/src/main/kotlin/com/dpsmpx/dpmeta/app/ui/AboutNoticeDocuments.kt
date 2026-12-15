package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpmeta.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Тексты читаются только по запросу, вне UI-потока; ни один адрес из текста не выполняется. */
@Composable
internal fun AboutNoticeDocuments() {
    val assets = LocalContext.current.applicationContext.assets
    var open by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    TextButton(onClick = { open = !open; selected = null }) { Text(stringResource(R.string.dpmeta_about_full_notices)) }
    if (!open) return
    val paths by produceState<List<String>?>(null, assets) {
        value = withContext(Dispatchers.IO) {
            val extra = runCatching { assets.list("about/notices").orEmpty().filter { it.endsWith(".txt") }.sorted() }.getOrDefault(emptyList())
            listOf("about/THIRD_PARTY.md", "about/THIRD_PARTY_RUNTIME.tsv", "about/PROVENANCE.md", "about/PROVENANCE-ai.md",
                "editor/NOTICES.txt", "editor/EPL-2.0.txt", "editor/SORA-LICENSE.txt",
                "licenses/re2j-1.8.txt", "linux/NOTICE.txt", "linux/GPL-2.0.txt",
                "voice/licenses/NOTICE.txt", "voice/licenses/APACHE-2.0.txt") + extra.map { "about/notices/$it" }
        }
    }
    paths?.forEach { path ->
        TextButton(onClick = { selected = path }) { Text(path, style = MaterialTheme.typography.bodySmall) }
    } ?: Text(stringResource(R.string.dpmeta_about_loading))
    selected?.let { path ->
        val text by produceState<String?>(null, path, assets) {
            value = withContext(Dispatchers.IO) {
                runCatching { assets.open(path).bufferedReader().use { it.readText() } }.getOrDefault("")
            }
        }
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(path.substringAfterLast('/')) },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(text?.ifBlank { stringResource(R.string.dpmeta_about_unavailable) }
                            ?: stringResource(R.string.dpmeta_about_loading), style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selected = null }) { Text(stringResource(R.string.dpmeta_about_close)) } })
    }
}

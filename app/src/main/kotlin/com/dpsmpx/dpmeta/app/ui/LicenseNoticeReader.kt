package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpmeta.app.R
import com.dpsmpx.dpmeta.app.data.NoticeCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Полные тексты из APK: чтение по требованию, без сети. */
@Composable
internal fun LicenseNoticeReader() {
    val assets = LocalContext.current.assets
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<NoticeCatalog.Entry?>(null) }
    var entries by remember { mutableStateOf<List<NoticeCatalog.Entry>?>(null) }
    var text by remember { mutableStateOf<String?>(null) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.dpmeta_about_notice_texts)) }
    if (!open) return
    LaunchedEffect(assets) {
        entries = withContext(Dispatchers.IO) {
            val upstream = runCatching { assets.list("licenses/upstream").orEmpty().toList() }.getOrDefault(emptyList())
            val generated = runCatching { assets.open("about/notices/index.tsv").bufferedReader().use { it.readText() } }.getOrNull()
            NoticeCatalog.entries(upstream, generated)
        }
    }
    val entry = selected
    if (entry != null) {
        LaunchedEffect(entry, assets) {
            text = null
            text = withContext(Dispatchers.IO) {
                runCatching {
                    assets.open(entry.path).use { input ->
                        val buffer = ByteArray(8192)
                        val out = java.io.ByteArrayOutputStream()
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(out.size() + count <= 512 * 1024)
                            out.write(buffer, 0, count)
                        }
                        out.toByteArray().decodeToString(throwOnInvalidSequence = true)
                    }
                }.getOrDefault("")
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (entry == null) open = false else { selected = null; text = null } },
        title = { Text(if (entry == null) stringResource(R.string.dpmeta_about_notice_texts) else entry.title, maxLines = 3) },
        text = {
            val loaded = entries
            if (entry == null && loaded != null) {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                    items(loaded, key = { it.path }) { item ->
                        TextButton(onClick = { text = null; selected = item }) { Text(item.title) }
                    }
                }
            } else if (entry != null && text != null) {
                val body = text.orEmpty()
                if (body.isEmpty()) Text(stringResource(R.string.dpmeta_about_notice_unavailable), color = MaterialTheme.colorScheme.error)
                else SelectionContainer {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
                        items(body.lines().chunked(32)) { lines -> Text(lines.joinToString("\n"), style = MaterialTheme.typography.bodySmall) }
                    }
                }
            } else Text(stringResource(R.string.dpmeta_about_loading))
        },
        confirmButton = {
            TextButton(onClick = { if (entry == null) open = false else { selected = null; text = null } }) {
                Text(stringResource(if (entry == null) R.string.dpmeta_about_notice_close else R.string.dpmeta_about_notice_back))
            }
        },
    )
}

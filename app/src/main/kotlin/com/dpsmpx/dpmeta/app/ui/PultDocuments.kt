package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.LinkTaps
import com.dpsmpx.dpmeta.app.screens.IdeOpen
import com.dpsmpx.dpmeta.app.screens.Links
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.github.GitHub

@Composable
internal fun DirScreen(nav: Nav.Dir, loader: Loader, onBack: () -> Unit, open: (Nav) -> Unit) {
    var result by remember(nav) { mutableStateOf<Outcome<List<GitHub.Entry>>?>(null) }
    LaunchedEffect(nav) { loader.directory(nav.project, nav.path) { result = it } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item { TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") } }
        item { Text("${nav.project}: /${nav.path}", style = MaterialTheme.typography.titleMedium) }
        when (val r = result) {
            null -> item { Text("Загрузка…") }
            is Outcome.Failure -> item { FailureText("Не загрузилось", Screens.failure(r.diagnostics.first())) }
            is Outcome.Success -> items(r.value, key = { "entry:${it.name}" }) { e ->
                // Строка — 48 dp, папка — словом для TalkBack, а не названием знака (UX-15).
                Text(
                    (if (e.dir) "📁 " else "") + e.name,
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(onClickLabel = if (e.dir) "открыть папку" else "открыть файл") { open(if (e.dir) Nav.Dir(nav.project, e.path) else Nav.Doc(nav.project, e.path, null)) }
                        .semantics { contentDescription = (if (e.dir) "папка " else "файл ") + e.name }
                        .padding(vertical = 12.dp),
                )
            }
        }
    }
}

/**
 * Документ (F-09, UX-9, UX-21): разбор и стили — не в главном потоке,
 * абзацы — списком (якорь — номер абзаца), поиск по тексту, выделение и
 * копирование; внешняя ссылка — по D-75 ([external]).
 */
/**
 * Справка (D-112): документ Markdown из APK — строгое оформление пульта,
 * оглавление по разделам, поиск по абзацам. Ссылки `app:` — внутрь приложения
 * ([onApp]): разделы и документ настроек с готовым поиском; адреса сайтов — по
 * D-75: первое касание копирует, второе открывает (только `https`).
 */
@Composable
internal fun HelpScreen(onApp: (String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val taps = remember { LinkTaps() }
    val linkColor = MaterialTheme.colorScheme.primary
    var anchor by remember { mutableStateOf<String?>(null) }
    val doc by produceState<Pair<DocText.Doc, DocText.Blocks>?>(null, linkColor) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val md = runCatching { context.assets.open(HELP_ASSET).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault("# Справка\n\nФайл справки не прочитан.")
            val d = DocText.build(md)
            val text = DocText.annotated(d, emptyMap(), "", HELP_ASSET, linkColor) { target ->
                when (target) {
                    is Links.Target.Anchor -> anchor = target.anchor
                    is Links.Target.External -> if (target.url.startsWith(HelpLinks.SCHEME)) onApp(target.url) else external(context, taps, target.url)
                    is Links.Target.File -> Unit
                }
            }
            d to DocText.blocks(text, d.headings, markdown = true)
        }
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    var hit by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(anchor, doc) {
        val a = anchor ?: return@LaunchedEffect
        doc?.second?.anchorIndex(a)?.let { list.animateScrollToItem(it) }
        anchor = null
    }
    LaunchedEffect(hit) { hit?.let { list.animateScrollToItem(it) } }
    val d = doc
    if (d == null) {
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it; hit = d.second.find(it) }, label = { Text("Найти в справке") }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton(enabled = query.isNotBlank(), onClick = { hit = d.second.find(query, hit ?: -1) }) { Text("Далее") }
        }
        if (query.isNotBlank() && hit == null) Text("Не найдено", style = MaterialTheme.typography.bodyMedium)
        // Оглавление — разделы второго уровня: касание — к разделу.
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((_, h) in d.first.headings.drop(1)) {
                androidx.compose.material3.SuggestionChip(onClick = { anchor = Links.slug(h) }, label = { Text(h) })
            }
        }
        androidx.compose.foundation.text.selection.SelectionContainer {
            LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(d.second.items) { _, t -> Text(t, style = MaterialTheme.typography.bodyLarge) }
            }
        }
    }
}

/** Справка в APK пульта (D-112). */
private const val HELP_ASSET = "help.md"

@Composable
internal fun DocScreen(nav: Nav.Doc, names: Map<String, String>, loader: Loader, onBack: () -> Unit, open: (Nav) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var result by remember(nav) { mutableStateOf<Outcome<String>?>(null) }
    var anchor by remember(nav) { mutableStateOf(nav.anchor) }
    LaunchedEffect(nav) { loader.document(nav.project, nav.path) { result = it } }
    // «В IDE» (D-177): рабочий проект — сразу в редактор; клон или его нет — окно согласия.
    var ideVersion by remember(nav.project) { mutableStateOf(0) }
    var access by remember(nav.project) { mutableStateOf<IdeOpen.Access>(IdeOpen.Access.Unavailable) }
    LaunchedEffect(nav.project, ideVersion) { loader.ideAccess(nav.project) { access = it } }
    var asking by remember(nav) { mutableStateOf(false) }
    var ideNote by remember(nav) { mutableStateOf<String?>(null) }
    if (asking) {
        IdeAskDialog(nav.project, nav.path, access, loader, onRead = null) { note ->
            asking = false
            ideNote = note
            ideVersion++
        }
    }
    val taps = remember { LinkTaps() }
    val linkColor = MaterialTheme.colorScheme.primary
    val markdown = nav.path.endsWith(".md", ignoreCase = true)
    val blocks by produceState<DocText.Blocks?>(null, result, names, linkColor) {
        val r = result as? Outcome.Success ?: run {
            value = null
            return@produceState
        }
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            if (markdown) {
                val doc = DocText.build(r.value)
                val text = DocText.annotated(doc, names, nav.project, nav.path, linkColor) { target ->
                    when (target) {
                        is Links.Target.Anchor -> anchor = target.anchor
                        is Links.Target.File -> open(Nav.Doc(target.project, target.path, target.anchor))
                        is Links.Target.External -> external(context, taps, target.url)
                    }
                }
                DocText.blocks(text, doc.headings, markdown = true)
            } else {
                DocText.blocks(androidx.compose.ui.text.AnnotatedString(r.value), emptyList(), markdown = false)
            }
        }
    }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    var searching by rememberSaveable(nav) { mutableStateOf(false) }
    var query by rememberSaveable(nav) { mutableStateOf("") }
    var hit by remember(nav) { mutableStateOf<Int?>(null) }
    LaunchedEffect(anchor, blocks) {
        val a = anchor ?: return@LaunchedEffect
        blocks?.anchorIndex(a)?.let { list.animateScrollToItem(it) }
    }
    LaunchedEffect(hit) { hit?.let { list.animateScrollToItem(it) } }
    Column {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            TextButton(onClick = { searching = !searching }) { Text(if (searching) "Скрыть поиск" else "Найти") }
            TextButton(onClick = { open(Nav.Ask(nav.project, nav.path)) }) { Text("Спросить…") }
            TextButton(onClick = { open(Nav.Edit(nav.project, nav.path)) }) { Text("Править…") }
        }
        IdeOpen.readerButton(access)?.let { label ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                TextButton(onClick = {
                    if (access is IdeOpen.Access.Working) {
                        loader.openInIde(nav.project, nav.path, adopt = false) { r -> if (r is Outcome.Failure) ideNote = "IDE: ${r.errors.first().message}" }
                    } else {
                        asking = true
                    }
                }) { Text(label) }
                ideNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        Text("${nav.project}: ${nav.path}", style = MaterialTheme.typography.titleMedium)
        if (searching) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                OutlinedTextField(
                    query, { query = it; hit = blocks?.find(it) }, label = { Text("Найти в документе") }, singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                TextButton(enabled = query.isNotBlank(), onClick = { hit = blocks?.find(query, hit ?: -1) }) { Text("Далее") }
            }
            if (query.isNotBlank() && hit == null && blocks != null) Text("Не найдено", style = MaterialTheme.typography.bodySmall)
        }
        when (val r = result) {
            null -> androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
            is Outcome.Failure -> FailureText("Не загрузилось", Screens.failure(r.diagnostics.first()))
            is Outcome.Success -> {
                val b = blocks
                if (b == null) {
                    androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                } else {
                    // Выделение и копирование (UX-21): документ — текст, а не картинка.
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            itemsIndexed(b.items) { _, t ->
                                if (markdown) {
                                    Text(t)
                                } else {
                                    Text(t, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Внешняя ссылка (D-75): первое касание копирует и показывает адрес целиком,
 * второе той же — открывает в браузере телефона, только `https`. Адрес — не
 * секрет: копия без «чувствительного» флага.
 */
internal fun external(context: android.content.Context, taps: LinkTaps, url: String) {
    fun say(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    when (val act = taps.tap(url, com.dpsmpx.dpai.core.clock.Clock.SYSTEM.monotonicNanos() / 1_000_000)) {
        is LinkTaps.Act.Copy -> {
            context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("ссылка", url))
            say(act.text)
        }
        is LinkTaps.Act.Open -> try {
            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, act.url.toUri()))
        } catch (_: android.content.ActivityNotFoundException) {
            say("Нет приложения для ссылки — адрес скопирован")
        }
        is LinkTaps.Act.Refuse -> say(act.text)
    }
}

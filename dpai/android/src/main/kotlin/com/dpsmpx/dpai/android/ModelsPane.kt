package com.dpsmpx.dpai.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.Providers
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Единое окно чатов (D-219): API-переписки и сессии терминальных исполнителей.
 * Хранилища и исполнительные механизмы остаются прежними.
 */
@Composable
fun ModelsPane(controller: Controller, model: DemoModel, onChatVisible: (Boolean) -> Unit = {}, onSession: (ExecutorChat) -> Unit) {
    val context = LocalContext.current
    val ready by ModelsStore.ready.collectAsState()
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            ModelsStore.init(context)
            ProfileMarks.init(context)
        }
    }
    if (!ready) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator() }
        return
    }
    val profiles by ModelsStore.profiles.collectAsState()
    val chats by ModelsStore.chats.collectAsState()
    val undo = LocalUndo.current
    val running by ModelsStore.running.collectAsState()
    val problem by ModelsStore.problem.collectAsState()
    var executorChats by remember { mutableStateOf<List<ExecutorChat>>(emptyList()) }
    Poll(periodMs = 5_000) { executorChats = withContext(Dispatchers.IO) { model.executorChats() } }
    var creatingTask by remember { mutableStateOf(false) }
    var showProfiles by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val requestedChat by ApiQuickStartRequests.chat.collectAsState()
    LaunchedEffect(requestedChat) { requestedChat?.let { open = it; ApiQuickStartRequests.chat.value = null } }
    LaunchedEffect(Unit) {
        if (requestedChat == null && open == null && !ApiQuickStartRequests.seen(context)) ApiQuickStartRequests.request()
    }
    var usageOf by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by remember { mutableStateOf<ApiProfile?>(null) }
    var editingCapabilities by remember { mutableStateOf<ApiProfile?>(null) }
    var creating by remember { mutableStateOf(false) }
    val conv = chats.firstOrNull { it.id.value == open }
    androidx.compose.runtime.DisposableEffect(conv?.id) {
        onChatVisible(conv != null)
        onDispose { onChatVisible(false) }
    }
    if (conv != null) {
        // Системный «назад» из разговора — к списку «Моделей» (AI:A-2).
        androidx.activity.compose.BackHandler { open = null }
        ChatPane(conv, profiles.firstOrNull { it.id == conv.profile }, profiles, running[conv.id], controller, model) { open = null }
        return
    }
    profiles.firstOrNull { it.id.value == usageOf }?.let { p ->
        androidx.activity.compose.BackHandler { usageOf = null }
        UsagePane(p) { usageOf = null }
        return
    }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("Все чаты", style = MaterialTheme.typography.titleLarge)
            Text(
                androidx.compose.ui.res.stringResource(R.string.api_work_models_intro),
                style = MaterialTheme.typography.bodySmall,
            )
            problem?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                androidx.compose.material3.Button(onClick = { ApiQuickStartRequests.request() }) { Text("API-чат с проектом") }
                androidx.compose.material3.FilledTonalButton(onClick = { creatingTask = true }) { Text("Чат CLI / задача") }
            }
            val terminal = controller.targets().filter { it.configDir != null }.map { it.executor.title }.distinct()
            Text("Подключены: " + (profiles.map { it.name } + terminal).distinct().ifEmpty { listOf("пока никого") }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall)
        }
        if (chats.isNotEmpty()) item { Text("API-разговоры", style = MaterialTheme.typography.titleMedium) }
        items(chats.reversed().filter { undo?.hidden?.containsKey("chat:${it.id.value}") != true }, key = { "c:${it.id.value}" }) { c ->
            val p = profiles.firstOrNull { it.id == c.profile }
            ChatRow(c, p, running[c.id] != null) { open = c.id.value }
        }
        if (executorChats.isNotEmpty()) item { Text("Сессии CLI · все проекты", style = MaterialTheme.typography.titleMedium) }
        items(executorChats, key = { "cli:${it.session.value}" }) { c ->
            Row(Modifier.fillMaxWidth().clickable { onSession(c) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${c.executor.title} · ${c.target}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Открыть", style = MaterialTheme.typography.labelMedium)
            }
        }
        item {
            TextButton(onClick = { showProfiles = !showProfiles }) { Text(if (showProfiles) "Скрыть исполнителей и настройки ▾" else "Исполнители и настройки ▸") }
        }
        if (showProfiles) item {
            ModelRoutingSection(profiles, model)
            // «Добавить профиль» — заметной кнопкой, а не текстом под пояснением (AI:A-26).
            androidx.compose.material3.FilledTonalButton(onClick = { creating = true }, modifier = Modifier.padding(top = 4.dp)) { Text("Добавить профиль") }
        }
        if (showProfiles && profiles.isEmpty()) item { Text("Профилей нет: добавьте ключ Anthropic, OpenAI-совместимого провайдера или Gemini.", style = MaterialTheme.typography.bodySmall) }
        if (showProfiles) items(profiles, key = { "p:${it.id.value}" }) { p ->
            ProfileCard(p, onChat = { open = ModelsStore.newChat(p).id.value }, onEdit = { editing = p }, onUsage = { usageOf = p.id.value }, onCapabilities = { editingCapabilities = p })
        }
        // Локальная модель на телефоне (D-105) — здесь, рядом с профилем «Телефон: llama.cpp» (`DP_AI_Orcestrator:D-113`).
        if (showProfiles) item(key = "local-model") {
            androidx.compose.material3.Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    LocalModelSection()
                    Text("Нужен Linux в приложении: «Настройки AI» → «Linux в приложении».", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        // Локальный ИИ (D-105): какой профиль на этом устройстве или в частной сети спрашивать о подсказках.
        val local = LocalHints.candidates(profiles)
        if (showProfiles && local.isNotEmpty()) {
            item {
                var chosen by remember(profiles) { mutableStateOf<com.dpsmpx.dpai.core.ids.AccountId?>(null) }
                // Выбор читается из настроек в фоне, не на главном потоке.
                LaunchedEffect(profiles) { chosen = withContext(Dispatchers.IO) { LocalHints.chosen(context, profiles)?.id } }
                Text("Локальный ИИ — подсказки на сводке", style = MaterialTheme.typography.titleMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in local) FilterChip(selected = chosen == p.id, onClick = { LocalHints.choose(context, p); chosen = p.id }, label = { Text(p.name) })
                }
            }
        }
    }
    editingCapabilities?.let { profile -> ModelCapabilitiesDialog(profile) { editingCapabilities = null } }
    if (creatingTask) NewTaskDialog(model) { creatingTask = false }
    if (creating || editing != null) {
        ProfileDialog(editing) {
            creating = false
            editing = null
        }
    }
}

@Composable
private fun ProfileCard(p: ApiProfile, onChat: () -> Unit, onEdit: () -> Unit, onUsage: () -> Unit, onCapabilities: () -> Unit) {
    val hasKey = remember(p) { ModelsStore.hasKey(p.id) }
    val hasAdmin = remember(p) { p.kind == ProviderKind.ANTHROPIC && ModelsStore.hasAdminKey(p.id) }
    val marks by ProfileMarks.colors.collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            // Цвет профиля — кружком у имени (`DPmetaApp:D-83`), не фоном и не текстом.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ProfileDot(com.dpsmpx.dpai.ui.ProfileColors.of(marks[p.id.value]))
                Text(p.name, style = MaterialTheme.typography.titleSmall)
            }
            Text(
                "${providerName(p)} · ${p.model.ifEmpty { "модель не выбрана" }}" + if (!hasKey && Providers.keyRequired(p.kind)) " · нет ключа" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row {
                TextButton(onClick = { ApiQuickStartRequests.request(profile = p.id.value) }) { Text(androidx.compose.ui.res.stringResource(R.string.api_work_start)) }
                TextButton(onClick = onChat) { Text("Чат") }
                // «Удалить» — в окне «Изменить», а не рядом с «Чат» (AI:A-26).
                TextButton(onClick = onEdit) { Text("Изменить") }
                // Расход и лимиты — отчёты по Admin-ключу, только чтение (`DPmetaApp:D-44`).
                if (hasAdmin) TextButton(onClick = onUsage) { Text("Расход") }
            }
            TextButton(enabled = p.model.isNotBlank(), onClick = onCapabilities) { Text(stringResource(R.string.model_caps_title)) }
        }
    }
}

@Composable
private fun ChatRow(c: Conversation, p: ApiProfile?, live: Boolean, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(c.title.ifBlank { "Новый чат" }, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                (p?.name ?: "профиль удалён") + " · реплик: ${c.entries.size}" + if (live) " · отвечает…" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Обратимое — сразу и со снэкбаром «Отменить» (AI:A-4); удаляется, когда снэкбар ушёл. Пустой — сразу:
        // терять нечего, а «Чат» профиля переиспользует пустой разговор и открыл бы ждущий удаления (ревью PR #170).
        val undo = LocalUndo.current
        TextButton(onClick = {
            if (undo != null && c.entries.isNotEmpty()) undo.run("chat:${c.id.value}", "Разговор удалён") { ModelsStore.deleteChat(c.id) } else ModelsStore.deleteChat(c.id)
        }, modifier = Modifier.semantics { contentDescription = "Удалить разговор" }) { Text("✕") }
    }
}

private fun providerName(p: ApiProfile): String = when (p.kind) {
    ProviderKind.ANTHROPIC -> "Anthropic"
    ProviderKind.GEMINI -> "Gemini"
    ProviderKind.OPENAI_COMPATIBLE -> ApiPresets.OPENAI_COMPATIBLE.firstOrNull { it.baseUrl == p.baseUrl }?.name ?: p.host
}

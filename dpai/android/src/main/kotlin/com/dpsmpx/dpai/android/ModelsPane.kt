package com.dpsmpx.dpai.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfiles
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.providers.AdminReports
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.EntryStatus
import com.dpsmpx.dpai.providers.ModelInfo
import com.dpsmpx.dpai.providers.ProviderHosts
import com.dpsmpx.dpai.providers.UsageText
import com.dpsmpx.dpai.providers.Providers
import com.dpsmpx.dpai.ui.Markdown
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

/** Пульт выбирает профиль Anthropic из того же хранилища, что и API-чат. */
@Composable
fun NewAskProfileDialog(onCreated: (profile: String, model: String) -> Unit, onDismiss: () -> Unit) {
    ProfileDialog(null, fixedKind = ProviderKind.ANTHROPIC,
        onCreatedForChat = { onCreated(it.id.value, it.model) }, onDone = onDismiss)
}

/** Окно профиля с ключом защищено от снимков и превью «недавних» (D-86). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ProfileDialog(
    existing: ApiProfile?,
    fixedKind: ProviderKind? = null,
    onCreatedForChat: ((ApiProfile) -> Unit)? = null,
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf(fixedKind ?: existing?.kind ?: ProviderKind.ANTHROPIC) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var baseUrl by remember { mutableStateOf(existing?.baseUrl ?: ApiPresets.OPENAI_COMPATIBLE.first().baseUrl) }
    var custom by remember { mutableStateOf(existing?.customHostAllowed ?: false) }
    var key by remember { mutableStateOf("") }
    var admin by remember { mutableStateOf("") }
    var adminStatus by remember { mutableStateOf<String?>(null) }
    var adminRemove by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(existing?.model ?: "") }
    var max by remember { mutableStateOf(existing?.maxOutputTokens?.toString() ?: "") }
    var models by remember { mutableStateOf<List<ModelInfo>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val id = remember { existing?.id ?: ModelsStore.newProfileId() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val fieldsChanged = androidx.compose.ui.res.stringResource(R.string.chat_profile_fields_changed)
    val pickVerifiedModel = androidx.compose.ui.res.stringResource(R.string.chat_pick_verified_model)
    // Цвет — отметкой, не полем профиля (`DPmetaApp:D-83`): пишется вместе с сохранением.
    var color by remember { mutableStateOf(ProfileMarks.colors.value[id.value]) }
    var asking by remember { mutableStateOf(false) }
    if (asking && existing != null) {
        ConfirmDialog(
            "Удалить профиль «${existing.name}»?",
            "Ключ API сотрётся с телефона, разговоры профиля удалятся. Вернуть их нельзя; ключ у провайдера останется действующим.",
            "Удалить",
            onConfirm = {
                asking = false
                ModelsStore.deleteProfile(existing.id)
                onDone()
            },
            onDismiss = { asking = false },
        )
    }
    val host = runCatching { URI(baseUrl.trim()).host?.lowercase() }.getOrNull()
    val ownHost = kind == ProviderKind.OPENAI_COMPATIBLE && host != null && host !in ProviderHosts.BUILT_IN

    fun baseForm(): Outcome<ApiProfile> {
        val m = max.trim().takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: -1 }
        return ApiProfiles.form(id, name.ifBlank { kindName(kind) }, kind, baseUrl, model, m, custom)
    }
    val effortProfile = baseForm().valueOrNull()?.takeIf { com.dpsmpx.dpai.accounts.CustomEfforts.eligible(it) }
    val effortBinding = effortProfile?.let { com.dpsmpx.dpai.accounts.ModelCapabilities.binding(it) }
    var effortLevels by remember(effortBinding) {
        mutableStateOf(existing?.customEfforts?.takeIf { it.binding == effortBinding }?.levels.orEmpty())
    }

    var imageReserve by remember(effortBinding) {
        mutableStateOf(existing?.customAttachments?.takeIf { it.binding == effortBinding }?.imageTokens?.toString().orEmpty())
    }
    val savedFormats = existing?.customAttachments?.takeIf { it.binding == effortBinding }
    var webp by remember(effortBinding) { mutableStateOf(savedFormats?.webp == true) }
    var gif by remember(effortBinding) { mutableStateOf(savedFormats?.gif == true) }
    var pdfReserve by remember(effortBinding) {
        mutableStateOf(existing?.customAttachments?.takeIf { it.binding == effortBinding }?.pdfPageTokens?.toString().orEmpty())
    }

    fun form(): Outcome<ApiProfile> {
        val result = baseForm()
        if (result is Outcome.Failure) return result
        val base = result.valueOrNull()!!
        val image = imageReserve.toIntOrNull()
        val pdf = pdfReserve.toIntOrNull()
        val limit = com.dpsmpx.dpai.accounts.CustomAttachments.MAX_TOKENS
        if (effortBinding != null && (imageReserve.isNotBlank() && (image == null || image !in 1..limit) ||
                pdfReserve.isNotBlank() && (pdf == null || pdf !in 1..limit))) {
            return Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.VALUE_INVALID, "резерв вложения — 1…$limit токенов")
        }
        return Outcome.success(base.copy(
            customEfforts = effortBinding?.takeIf { effortLevels.isNotEmpty() }?.let { com.dpsmpx.dpai.accounts.CustomEfforts(it, effortLevels) },
            customAttachments = effortBinding?.takeIf { image != null || pdf != null }?.let { com.dpsmpx.dpai.accounts.CustomAttachments(
                it, image, pdf, image != null && webp, image != null && gif) },
        ))
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (existing == null) "Новый профиль" else "Профиль") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (fixedKind != null) Text(kindName(fixedKind), style = MaterialTheme.typography.titleSmall)
                else for (k in ProviderKind.entries) {
                    Row(Modifier.fillMaxWidth().clickable { kind = k; models = emptyList() }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = kind == k, onClick = null)
                        Text(kindName(k), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (kind == ProviderKind.OPENAI_COMPATIBLE) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (pr in ApiPresets.OPENAI_COMPATIBLE) {
                            FilterChip(selected = baseUrl == pr.baseUrl, onClick = { baseUrl = pr.baseUrl; models = emptyList() }, label = { Text(pr.name) })
                        }
                        // Локальные модели (D-105): адрес ПК в частной сети — заменить на свой.
                        for (pr in listOf(ApiPresets.phoneLlama(), ApiPresets.pcOllama(PC_HOST_HINT), ApiPresets.pcLlama(PC_HOST_HINT))) {
                            // Отметку своего сервера ставит человек (D-98): заготовка её не ставит.
                            FilterChip(selected = baseUrl == pr.baseUrl, onClick = { baseUrl = pr.baseUrl; models = emptyList() }, label = { Text(pr.name) })
                        }
                    }
                    OutlinedTextField(baseUrl, { baseUrl = it; models = emptyList() }, label = { Text("Адрес API (…/v1)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    if (ownHost) {
                        Row(Modifier.fillMaxWidth().clickable { custom = !custom }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = custom, onCheckedChange = null)
                            Text(
                                "Разрешить этот адрес ($host): свой сервер. http — только в своей сети, ключ по http — только на этот телефон.",
                                Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Имя профиля") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Цвет — кружок у имени", style = MaterialTheme.typography.labelMedium)
                ProfileColorChips(color) { color = it }
                OutlinedTextField(
                    key, { key = it },
                    label = { Text(if (existing != null && ModelsStore.hasKey(id)) "Ключ API (пусто — прежний)" else if (kind == ProviderKind.OPENAI_COMPATIBLE) "Ключ API (свой сервер — можно без)" else "Ключ API") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(enabled = !busy, onClick = {
                    val f = form()
                    if (f is Outcome.Failure) {
                        status = f.errors.first().message
                        return@TextButton
                    }
                    busy = true
                    status = "проверяю…"
                    val typed = key.trim().takeIf { it.isNotEmpty() }?.let(::Secret)
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { ModelsStore.provider(f.valueOrNull()!!, typed).models() }
                        busy = false
                        when (r) {
                            is Outcome.Success -> {
                                models = r.value
                                status = "ключ принят: моделей — ${r.value.size}"
                                if (model.isBlank() || r.value.none { it.id == model }) ModelsStore.suggest(r.value)?.let { model = it }
                            }
                            is Outcome.Failure -> status = r.errors.joinToString("; ") { "${Words.reason(it.code.name)}: ${it.message}" }
                        }
                    }
                }) { Text("Проверить ключ") }
                status?.let { DiagnosticText(it, style = MaterialTheme.typography.bodySmall) }
                if (models.isNotEmpty()) {
                    Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                        for (m in models) {
                            Row(Modifier.fillMaxWidth().clickable { model = m.id }, verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = model == m.id, onClick = null)
                                Text(m.name?.let { n -> "$n (${m.id})" } ?: m.id, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                OutlinedTextField(model, { model = it }, label = { Text("Модель") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (effortProfile != null) {
                    Text(androidx.compose.ui.res.stringResource(R.string.custom_effort_title), style = MaterialTheme.typography.labelLarge)
                    Text(androidx.compose.ui.res.stringResource(R.string.custom_effort_detail), style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (level in com.dpsmpx.dpai.accounts.CustomEfforts.LEVELS) {
                            FilterChip(selected = level in effortLevels, onClick = {
                                val next = if (level in effortLevels) effortLevels - level else effortLevels + level
                                effortLevels = com.dpsmpx.dpai.accounts.CustomEfforts.LEVELS.filter { it in next }
                            }, label = { Text(level) })
                        }
                    }
                }
                if (effortProfile != null) {
                    Text(androidx.compose.ui.res.stringResource(R.string.custom_attachments_title), style = MaterialTheme.typography.labelLarge)
                    Text(androidx.compose.ui.res.stringResource(R.string.custom_attachments_detail), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(imageReserve, { imageReserve = it.filter(Char::isDigit).take(7) },
                        label = { Text(androidx.compose.ui.res.stringResource(R.string.custom_image_reserve)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    if (imageReserve.isNotBlank()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = webp, onClick = { webp = !webp }, label = { Text("WebP") })
                        FilterChip(selected = gif, onClick = { gif = !gif }, label = { Text("GIF") })
                    }
                    OutlinedTextField(pdfReserve, { pdfReserve = it.filter(Char::isDigit).take(7) },
                        label = { Text(androidx.compose.ui.res.stringResource(R.string.custom_pdf_reserve)) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(
                    max, { max = it.filter(Char::isDigit) },
                    label = { Text("Предел ответа, токенов (пусто — по умолчанию)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                // Admin-ключ организации Console — только для отчётов расхода и лимитов (`DPmetaApp:D-44`): необязателен.
                if (kind == ProviderKind.ANTHROPIC && onCreatedForChat == null) {
                    val stored = existing != null && ModelsStore.hasAdminKey(id)
                    OutlinedTextField(
                        admin, { admin = it; adminRemove = false },
                        label = { Text(if (stored) "Admin-ключ (пусто — прежний)" else "Admin-ключ — для расхода (можно без)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "Только чтение отчётов: расход, стоимость, лимиты. Ключ организации Console; у личного аккаунта Admin API нет.",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Row {
                        TextButton(enabled = !busy && admin.isNotBlank(), onClick = {
                            busy = true
                            adminStatus = "проверяю…"
                            val typed = Secret(admin.trim())
                            scope.launch {
                                val err = withContext(Dispatchers.IO) { ModelsStore.checkAdminKey(typed) }
                                busy = false
                                adminStatus = err ?: "Admin-ключ принят: отчёт за сутки получен"
                            }
                        }) { Text("Проверить Admin-ключ") }
                        if (stored) {
                            TextButton(enabled = !busy, onClick = { adminRemove = !adminRemove; admin = "" }) {
                                Text(if (adminRemove) "Не стирать" else "Стереть Admin-ключ", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    if (adminRemove) Text("Admin-ключ сотрётся с телефона при сохранении.", style = MaterialTheme.typography.bodySmall)
                    adminStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                when (val f = form()) {
                    is Outcome.Failure -> status = f.errors.first().message
                    is Outcome.Success -> {
                        val typedKey = key.trim()
                        val typed = typedKey.takeIf { it.isNotEmpty() }?.let(::Secret)
                        busy = true
                        scope.launch {
                            if (onCreatedForChat != null) {
                                val checked = withContext(Dispatchers.IO) { ModelsStore.provider(f.value, typed).models() }
                                if (form().valueOrNull() != f.value || typedKey != key.trim()) {
                                    busy = false
                                    status = fieldsChanged
                                    return@launch
                                }
                                when (checked) {
                                    is Outcome.Failure -> {
                                        status = checked.diagnostics.first().message
                                        busy = false
                                        return@launch
                                    }
                                    is Outcome.Success -> if (checked.value.none { it.id == f.value.model }) {
                                        models = checked.value
                                        status = pickVerifiedModel
                                        busy = false
                                        return@launch
                                    }
                                }
                            }
                            val typedAdmin = admin.trim().takeIf { it.isNotEmpty() && kind == ProviderKind.ANTHROPIC }?.let(::Secret)
                            val err = withContext(Dispatchers.IO) {
                                // У иного провайдера Admin-ключа нет: сменили вид — прежний стирается.
                                ModelsStore.saveProfile(f.value, typed) ?: ModelsStore.saveAdminKey(f.value.id, typedAdmin, remove = adminRemove || kind != ProviderKind.ANTHROPIC)
                            }
                            busy = false
                            if (err == null) {
                                ProfileMarks.set(context, id.value, color)
                                onCreatedForChat?.invoke(f.value)
                                onDone()
                            } else {
                                status = err
                            }
                        }
                    }
                }
            }) { Text(if (onCreatedForChat == null) "Сохранить" else androidx.compose.ui.res.stringResource(R.string.chat_save_use_profile)) }
        },
        dismissButton = {
            Row {
                // Необратимое — окном (AI:A-4): ключ из Keystore и разговоры профиля не вернуть.
                if (existing != null) TextButton(onClick = { asking = true }) { Text("Удалить…", color = MaterialTheme.colorScheme.error) }
                TextButton(enabled = !busy, onClick = onDone) { Text("Отмена") }
            }
        },
    )
}

/**
 * Расход и лимиты API-профиля Anthropic (`DPmetaApp:D-44`, ТЗ DPmetaApp, F-19): стоимость и
 * токены по дням и моделям за 7 или 30 полных суток по UTC и лимиты скорости. Только
 * чтение отчётов Admin API; неизвестное показывается «неизвестно», не нулём (D-13).
 */
@Composable
private fun UsagePane(p: ApiProfile, onBack: () -> Unit) {
    var days by rememberSaveable { mutableIntStateOf(7) }
    var view by remember(p.id) { mutableStateOf<Outcome<ModelsStore.AdminView>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(p.id, days, reload) {
        view = null
        view = withContext(Dispatchers.IO) { ModelsStore.adminReport(p.id, days) }
    }
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "head") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = onBack) { Text("← Модели") }
                Text("Расход и лимиты — ${p.name}", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (d in listOf(7, 30)) FilterChip(selected = days == d, onClick = { days = d }, label = { Text("$d дней") })
                }
                Text("Полные сутки по UTC, до вчера. Данные Anthropic приходят с задержкой до суток.", style = MaterialTheme.typography.labelSmall)
            }
        }
        when (val v = view) {
            null -> item(key = "wait") { CircularProgressIndicator() }
            is Outcome.Failure -> item(key = "fail") {
                Column {
                    DiagnosticText(v.errors.first().let { "${Words.reason(it.code.name)}: ${it.message}" }, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { reload++ }) { Text("Повторить") }
                }
            }
            is Outcome.Success -> {
                val r = v.value
                item(key = "total") {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Стоимость за период: " + UsageText.usd(AdminReports.total(r.cost).takeIf { r.cost.isNotEmpty() }), style = MaterialTheme.typography.titleSmall)
                            Text(r.refreshedAt?.let { "Данные полны до ${UsageText.stamp(it)}" } ?: "Данных за период ещё нет", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                val totals = AdminReports.totals(r.usage)
                if (totals.isNotEmpty()) item(key = "models-title") { Text("По моделям", style = MaterialTheme.typography.titleSmall) }
                items(totals, key = { "m:${it.model}" }) { m ->
                    Column {
                        Text(m.model ?: "без модели", style = MaterialTheme.typography.bodyMedium)
                        Text(UsageText.tokens(m), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val byDay = AdminReports.days(r.usage, r.cost).reversed()
                if (byDay.isNotEmpty()) item(key = "days-title") { Text("По дням", style = MaterialTheme.typography.titleSmall) }
                items(byDay, key = { "d:${it.day}" }) { d ->
                    Column {
                        Text("${d.day} — ${UsageText.usd(d.usd)}", style = MaterialTheme.typography.bodyMedium)
                        for (m in d.models) {
                            Text("${m.model ?: "без модели"}: ${UsageText.tokens(m)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (r.limits.isNotEmpty()) item(key = "limits-title") { Text("Лимиты скорости", style = MaterialTheme.typography.titleSmall) }
                items(r.limits.size, key = { "l:$it" }) { i ->
                    val l = r.limits[i]
                    Column {
                        Text(l.group.ifEmpty { "группа" }, style = MaterialTheme.typography.bodyMedium)
                        Text(UsageText.limits(l), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

private fun kindName(k: ProviderKind): String = when (k) {
    ProviderKind.ANTHROPIC -> "Anthropic (ключ Console)"
    ProviderKind.OPENAI_COMPATIBLE -> "OpenAI-совместимый"
    ProviderKind.GEMINI -> "Google Gemini"
}

/** Чат с моделью профиля: ответ идёт кусками; «Стоп» прерывает его. */
@Composable
private fun ChatPane(c: Conversation, p: ApiProfile?, profiles: List<ApiProfile>, live: ModelsStore.Running?,
                     controller: Controller, model: DemoModel, onBack: () -> Unit) {
    EnvironmentApprovalUi(EnvironmentApprovalBroker.chat(c.id.value))
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draftKey = Drafts.chat("api:${c.id.value}")
    var input by rememberSaveable(c.id.value) { mutableStateOf(Drafts.get(draftKey).orEmpty()) }
    androidx.compose.runtime.SideEffect { Drafts.set(draftKey, input) }
    val scheduled by ModelsStore.scheduled.collectAsState()
    val pending = scheduled[c.id]
    val queueUnreadable = remember(c.id) { ModelsStore.queueUnreadable(c.id) }
    var note by remember(c.id) { mutableStateOf<String?>(null) }
    var pickingTarget by remember(c.id.value) { mutableStateOf(false) }
    var choosingExecutor by remember(c.id.value) { mutableStateOf(false) }
    var addingProfile by remember(c.id.value) { mutableStateOf(false) }
    var choosingModel by remember(c.id.value) { mutableStateOf(false) }
    var choosingAccess by remember(c.id.value) { mutableStateOf(false) }
    var selectedModel by remember(c.id.value, p) { mutableStateOf<String?>(null) }
    var effort by remember(c.id.value, p) { mutableStateOf<String?>(null) }
    var handoverRevision by remember(c.id.value, p) { mutableStateOf<String?>(null) }
    val currentModel = live?.model ?: selectedModel ?: p?.model
    var transferring by remember(c.id.value) { mutableStateOf(false) }
    var access by remember(c.id.value) { mutableStateOf(ModelsStore.chatAccess(c.id)) }
    val fullAccess = access == ApiChatAccess.FULL
    var showFullAccess by remember(c.id.value) { mutableStateOf(false) }
    var typedFullAccess by remember(c.id.value) { mutableStateOf("") }
    var authenticating by remember(c.id.value) { mutableStateOf(false) }
    val projectForAccess = c.project?.let { id -> Controller.get(context.filesDir).projects().projects.firstOrNull { it.project == id } }
    val fullAccessName = projectForAccess?.root?.trimEnd('/')?.substringAfterLast('/')
    val fullAccessTarget = projectForAccess?.let { project -> Controller.get(context.filesDir).targets().firstOrNull { it.id == project.target }?.label }
    val fullAccessTitle = androidx.compose.ui.res.stringResource(R.string.chat_full_access_title)
    val fullAccessFailed = androidx.compose.ui.res.stringResource(R.string.chat_full_access_failed)
    val fullAccessScope = ModelsStore.chatFullAccessScope(c.id)
    LaunchedEffect(c.project, fullAccessScope) { access = ModelsStore.chatAccess(c.id) }
    if (pickingTarget) ChatTargetPicker(controller, projectForAccess, onPick = { project ->
        note = ModelsStore.connectProject(c.id, project.project)
        if (note == null) {
            access = ModelsStore.chatAccess(c.id)
            pickingTarget = false
            choosingAccess = true
        }
    }, onDismiss = { pickingTarget = false })
    if (addingProfile) ProfileDialog(null, onCreatedForChat = { created ->
        note = ModelsStore.switchProfile(c.id, created.id)
        choosingExecutor = note != null
        access = ModelsStore.chatAccess(c.id)
    }) { addingProfile = false }
    if (choosingModel && p != null) ApiChatModelDialog(p, selectedModel, effort, fullAccess, handoverRevision,
        onApply = { choice, depth, revision ->
            selectedModel = choice
            effort = depth
            handoverRevision = revision
            choosingModel = false
        },
        onDismiss = { choosingModel = false })
    if (choosingExecutor && !addingProfile) AlertDialog(
        onDismissRequest = { if (!transferring) choosingExecutor = false },
        title = { Text("Сменить исполнителя") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("После смены API-профиля история останется в чате, доступ к проекту будет сброшен до текста. При передаче терминальному исполнителю будет создана задача с ограниченным контекстом. Секреты, полномочия и «Полный доступ» не передаются.", style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = live == null && !transferring, onClick = { addingProfile = true }) {
                    Text(stringResource(com.dpsmpx.dpai.chatui.R.string.chat_add_api_profile))
                }
                for (profile in profiles) {
                    TextButton(enabled = live == null && !transferring, onClick = {
                        note = ModelsStore.switchProfile(c.id, profile.id)
                        access = ModelsStore.chatAccess(c.id)
                        if (note == null) choosingExecutor = false
                    }) { Text("API · ${profile.name}" + if (p?.id == profile.id) " ✓" else "") }
                }
                for (executor in com.dpsmpx.dpai.core.ids.Executor.entries) {
                    TextButton(enabled = live == null && !transferring && projectForAccess != null, onClick = {
                        val project = c.project ?: return@TextButton
                        transferring = true
                        scope.launch {
                            val outcome = withContext(Dispatchers.IO) {
                                val chosen = model.selectProject(project)
                                when (chosen) {
                                    is Outcome.Failure -> chosen
                                    is Outcome.Success -> {
                                        val key = com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM,
                                            com.dpsmpx.dpai.core.clock.RandomSource.secure()).next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
                                        val title = c.title.ifBlank { "Продолжение API-чата" }.take(60)
                                        val objective = "Продолжи проектную задачу после явной передачи пользователем.\n" +
                                            com.dpsmpx.dpai.providers.ChatHandoff.prompt(c)
                                        when (val form = com.dpsmpx.dpai.ui.NewTaskForm.command(title, objective, key, executor = executor)) {
                                            is Outcome.Failure -> form
                                            is Outcome.Success -> model.addTask(form.value.copy(earlierChatTokens = c.tokens))
                                        }
                                    }
                                }
                            }
                            transferring = false
                            when (outcome) {
                                is Outcome.Failure -> note = outcome.diagnostics.first().message
                                is Outcome.Success -> {
                                    choosingExecutor = false
                                    note = "Контекст передан ${executor.title}: задача ${outcome.value.value}. Откройте её в списке CLI-сессий после запуска."
                                }
                            }
                        }
                    }) { Text("CLI · ${executor.title}" + if (projectForAccess == null) " · нужен проект" else "") }
                }
            }
        },
        confirmButton = { TextButton(enabled = !transferring, onClick = { choosingExecutor = false }) { Text("Закрыть") } },
    )
    val imageTypes = p?.let { com.dpsmpx.dpai.providers.ApiChatOptions.imageTypes(it, selectedModel ?: it.model) }.orEmpty()
    val allowPdf = p?.let { com.dpsmpx.dpai.providers.ApiChatOptions.supportsPdf(it, selectedModel ?: it.model) } == true
    val attachments = rememberChatAttachments(c.id.value, com.dpsmpx.dpai.providers.ChatBook.MAX_TEXT,
        c.project?.let { id -> { ChatProjectFiles.api(context.applicationContext, id) } }, imageTypes = imageTypes, allowPdf = allowPdf, agentModel = model.takeIf { live == null && pending == null && !queueUnreadable })
    var sending by remember(c.id.value) { mutableStateOf(false) }
    val list = rememberLazyListState()
    val count = c.entries.size + if (live != null) 1 else 0
    val accessFailed = stringResource(R.string.chat_access_failed)
    if (choosingAccess) ApiChatAccessDialog(access, fullAccessName, fullAccessTarget,
        canChange = live == null && !sending,
        canChoosePolicy = fullAccessScope != null,
        canGrant = p != null && selectedModel == null,
        onChooseProject = { choosingAccess = false; pickingTarget = true },
        onChoose = { chosen ->
            if (chosen == ApiChatAccess.FULL) {
                typedFullAccess = ""
                choosingAccess = false
                showFullAccess = true
            } else if (ModelsStore.setChatAccess(c.id, chosen, fullAccessScope)) {
                access = ModelsStore.chatAccess(c.id)
                choosingAccess = false
            } else {
                note = accessFailed
                choosingAccess = false
            }
        },
        onDismiss = { choosingAccess = false },
    )

    if (showFullAccess && fullAccessName != null) AlertDialog(
        onDismissRequest = { if (!authenticating) showFullAccess = false },
        containerColor = MaterialTheme.colorScheme.errorContainer,
        title = { Text(fullAccessTitle) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_warning))
                Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_project, fullAccessName),
                    style = MaterialTheme.typography.titleSmall)
                fullAccessTarget?.let { Text(it) }
                OutlinedTextField(typedFullAccess, { typedFullAccess = it }, singleLine = true,
                    label = { Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_type, fullAccessName)) })
            }
        },
        confirmButton = {
            TextButton(enabled = !authenticating && typedFullAccess == fullAccessName, onClick = {
                val scopeBeforeAuth = ModelsStore.chatFullAccessScope(c.id)
                if (scopeBeforeAuth == null) {
                    note = fullAccessFailed
                    return@TextButton
                }
                authenticating = true
                DeviceConfirm.ask(context, fullAccessTitle, onOk = {
                    val ok = ModelsStore.enableChatFullAccess(c.id, typedFullAccess, scopeBeforeAuth)
                    access = ModelsStore.chatAccess(c.id)
                    authenticating = false
                    if (ok && fullAccess) showFullAccess = false
                    else note = fullAccessFailed
                }, onDenied = { error -> authenticating = false; note = error })
            }) { Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_confirm)) }
        },
        dismissButton = {
            TextButton(enabled = !authenticating, onClick = { showFullAccess = false }) {
                Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_cancel))
            }
        },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
    Column(Modifier.fillMaxSize()) {
        com.dpsmpx.dpai.chatui.ChatHeader(
            title = c.title.ifBlank { "Новый чат" }, subtitle = p?.let { listOfNotNull(it.name, currentModel?.takeIf(String::isNotBlank), effort).joinToString(" · ") } ?: "профиль удалён", onBack = onBack,
            conversation = c.id.value,
            controls = { close ->
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { close(); choosingAccess = true }) {
                        Text(stringResource(R.string.chat_project_access_summary, stringResource(access.label())))
                    }
                    TextButton(enabled = live == null, onClick = { close(); choosingExecutor = true }) { Text("Исполнитель / контекст") }
                    TextButton(enabled = p != null && live == null, onClick = { close(); choosingModel = true }) {
                        Text(androidx.compose.ui.res.stringResource(R.string.chat_model_effort))
                    }
                }
                if (c.project == null) TextButton(onClick = { close(); ApiQuickStartRequests.request(profile = c.profile.value) }) { Text("Быстрая настройка API-проекта") }
                if (c.project != null) FlowRow(Modifier.fillMaxWidth()) {
                    if (live != null && access.files) TextButton(onClick = {
                        close()
                        if (!ModelsStore.setChatAccess(c.id, ApiChatAccess.TEXT, fullAccessScope, live.cancel)) note = accessFailed
                        access = ModelsStore.chatAccess(c.id)
                    }) { Text(stringResource(R.string.agent_revoke)) }
                    if (fullAccess) FilterChip(selected = true, onClick = {
                        ModelsStore.revokeChatFullAccess(c.id)
                        access = ModelsStore.chatAccess(c.id)
                        if (access == ApiChatAccess.FULL) note = accessFailed
                    }, label = { Text(stringResource(R.string.chat_full_access_on)) })
                    TextButton(enabled = live == null, onClick = { close(); scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            val choice = ApiProjectRuntime.choices(context).valueOrNull()?.firstOrNull { it.project == c.project }
                            if (choice == null) Outcome.failure(com.dpsmpx.dpai.core.diagnostics.DiagCode.STATE_CONFLICT, "проект удалён")
                            else ApiProjectRuntime.prepare(context, choice)
                        }
                        when (result) {
                            is Outcome.Failure -> note = result.diagnostics.first().message
                            is Outcome.Success -> context.startActivity(MainActivity.workspace(context))
                        }
                    } }) { Text(androidx.compose.ui.res.stringResource(R.string.api_work_open_project)) }
                }
            },
        )
        // Разрешение видно даже при свёрнутых настройках подключения.
        if (fullAccess) Text(androidx.compose.ui.res.stringResource(R.string.chat_full_access_on),
            Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
        OutputFollow(list, count to live?.text?.length, count - 1)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (c.entries.isEmpty() && live == null) item { Text("Напишите вопрос — ответит ${currentModel ?: "модель"}.", style = MaterialTheme.typography.bodySmall) }
            // Ответы только дописываются в конец: ключ — номер (AI:A-25).
            items(c.entries.size, key = { it }) { i ->
                val entry = c.entries[i]
                val artifacts = c.project?.let { project -> entry.contextScope?.let { ChatArtifactFiles.Api(project, c.id, it) } }
                val poll = entry.poll
                val answer: ((Int?, String) -> Unit)? = if (poll != null && i == c.entries.lastIndex && poll.answer == null &&
                    profiles.firstOrNull { it.id == poll.profile }?.let { ModelsStore.matchesPoll(c, poll, it) } == true) { option, text ->
                    if (!sending) {
                        sending = true
                        scope.launch {
                            try {
                                note = withContext(Dispatchers.IO) { ModelsStore.answerPoll(c.id, poll.id, option, text) }
                                access = ModelsStore.chatAccess(c.id)
                            } finally { sending = false }
                        }
                    }
                } else null
                EntryView(entry, files = artifacts, pollBusy = live != null || sending, onPollAnswer = answer)
            }
            live?.let { r -> item {
                r.handover?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                r.tools?.let { com.dpsmpx.dpai.chatui.ChatToolSummary(it) }
                EntryView(ChatEntry(ChatRole.ASSISTANT, r.text.ifEmpty { "…" }, r.model), streaming = true)
            } }
        }
        pending?.let { item ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(item.problem ?: stringResource(R.string.chat_scheduled),
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall,
                    color = if (item.problem == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    when (val result = ModelsStore.returnToDraft(c.id, item)) {
                        is Outcome.Failure -> note = result.errors.first().message
                        is Outcome.Success -> {
                            val restored = result.value
                            input = restored.question
                            Drafts.set(draftKey, input)
                            attachments.restore(restored.attachments, restored.images, restored.pdfs)
                            if (p == restored.profile) {
                                selectedModel = restored.model
                                effort = restored.effort
                                handoverRevision = restored.handoverRevision
                            }
                            note = null
                        }
                    }
                }) { Text(stringResource(R.string.chat_return_to_draft)) }
            }
        }
        if (queueUnreadable) DiagnosticText(stringResource(R.string.chat_scheduled_unreadable),
            Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        val attachmentProblem = when {
            attachments.images.any { it.mediaType !in imageTypes } -> stringResource(R.string.chat_image_model_required)
            attachments.pdfs.isNotEmpty() && !allowPdf -> stringResource(R.string.chat_pdf_model_required)
            else -> null
        }
        (attachments.error ?: attachmentProblem ?: note)?.let { DiagnosticText(it, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        com.dpsmpx.dpai.chatui.ChatTotalUsage(remember(c) { c.tokens })
        val canCompose = pending == null && !queueUnreadable && !sending
        val last = c.entries.lastOrNull()
        if (canCompose && live == null && input.isEmpty() && attachments.files.isEmpty() &&
            attachments.images.isEmpty() && attachments.pdfs.isEmpty() && last != null) {
            if (last.status == EntryStatus.CANCELLED) {
                val resume = stringResource(R.string.agent_continue_body)
                TextButton(onClick = { input = resume }) { Text(stringResource(R.string.agent_continue)) }
            } else if (last.imported && last.role == ChatRole.USER && c.project != null) {
                val resume = stringResource(R.string.agent_accept_body)
                TextButton(onClick = {
                    input = if (last.contextScope == access.scope(requireNotNull(c.project).value)) resume else last.text
                }) { Text(stringResource(R.string.agent_accept)) }
            }
        }
        com.dpsmpx.dpai.chatui.ChatComposer(
            voiceKey = draftKey,
            value = pending?.submission?.question ?: input, onValueChange = { if (canCompose) input = it }, canEdit = canCompose,
            canSend = canCompose && p != null && !attachments.reading && attachmentProblem == null,
            queued = live != null, hasAttachments = attachments.files.isNotEmpty() || attachments.images.isNotEmpty() || attachments.pdfs.isNotEmpty(),
            onStop = live?.let { { ModelsStore.stop(c.id, it.cancel) } },
            onAttach = if (canCompose && !attachments.reading) attachments.pick else null,
            attachments = {
                ChatAttachmentChips(attachments, enabled = canCompose, files = pending?.submission?.attachments ?: attachments.files,
                    images = pending?.submission?.images ?: attachments.images, pdfs = pending?.submission?.pdfs ?: attachments.pdfs)
            },
            onSend = {
                if (!canCompose || sending || attachments.reading || attachmentProblem != null) return@ChatComposer
                val profile = p ?: return@ChatComposer
                val project = c.project
                val draft = input
                val chosen = Triple(selectedModel, effort, handoverRevision)
                val files = attachments.files
                val images = attachments.images
                val pdfs = attachments.pdfs
                val after = live?.cancel
                val selectedAccess = access
                sending = true
                attachments.error = null
                scope.launch {
                    try {
                        val prepared = withContext(Dispatchers.IO) {
                            val place = if (after != null && project != null && selectedAccess.files)
                                ChatProjectFiles.api(context.applicationContext, project) else Outcome.success(null)
                            when (place) {
                                is Outcome.Failure -> place
                                is Outcome.Success -> {
                                    val workspace = place.value
                                    val message = if (workspace == null) attachments.message(draft)
                                    else attachments.message(draft) { Outcome.success(workspace) }
                                    message.map { it to workspace }
                                }
                            }
                        }
                        note = when (prepared) {
                            is Outcome.Failure -> prepared.diagnostics.first().message
                            is Outcome.Success -> {
                                val (text, place) = prepared.value
                                val message = ModelsStore.Submission(draft, text, files, profile, project, chosen.first, chosen.second, chosen.third,
                                    images.firstOrNull(), pdfs.firstOrNull(), images.drop(1), pdfs.drop(1))
                                withContext(Dispatchers.IO) { ModelsStore.send(c.id, message, after, place, expectedAccess = selectedAccess) }
                            }
                        }
                        access = ModelsStore.chatAccess(c.id)
                        if (note == null) {
                            input = ""
                            Drafts.set(draftKey, "")
                            attachments.clear()
                        }
                    } finally { sending = false }
                }
            },
        )
    }

}

private fun ApiChatAccess.label(): Int = when (this) {
    ApiChatAccess.TEXT -> R.string.chat_access_text
    ApiChatAccess.READ -> R.string.chat_access_read
    ApiChatAccess.EDIT -> R.string.chat_access_edit
    ApiChatAccess.CONFIRM -> R.string.chat_access_confirm
    ApiChatAccess.AUTOMATIC -> R.string.chat_access_automatic
    ApiChatAccess.FULL -> R.string.chat_access_full
}

private fun ApiChatAccess.description(): Int = when (this) {
    ApiChatAccess.TEXT -> R.string.chat_access_text_hint
    ApiChatAccess.READ -> R.string.chat_access_read_hint
    ApiChatAccess.EDIT -> R.string.chat_access_edit_hint
    ApiChatAccess.CONFIRM -> R.string.chat_access_confirm_hint
    ApiChatAccess.AUTOMATIC -> R.string.chat_access_automatic_hint
    ApiChatAccess.FULL -> R.string.chat_access_full_hint
}

@Composable
private fun ApiChatAccessDialog(access: ApiChatAccess, project: String?, target: String?, canChange: Boolean,
                               canChoosePolicy: Boolean, canGrant: Boolean, onChooseProject: () -> Unit,
                               onChoose: (ApiChatAccess) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_project_access)) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text(listOfNotNull(project, target).joinToString(" · ").ifBlank { stringResource(R.string.chat_access_no_project) },
                    style = MaterialTheme.typography.titleSmall)
                TextButton(enabled = canChange, onClick = onChooseProject) { Text(stringResource(R.string.chat_access_choose_project)) }
                if (!canChoosePolicy) {
                    Text(stringResource(R.string.chat_access_text_hint), style = MaterialTheme.typography.bodySmall)
                } else Column(Modifier.selectableGroup()) {
                    for (mode in ApiChatAccess.entries) {
                        val enabled = canChange && (mode != ApiChatAccess.FULL || canGrant)
                        Row(Modifier.fillMaxWidth().selectable(selected = mode == access, enabled = enabled, role = Role.RadioButton,
                            onClick = { if (mode == access) onDismiss() else onChoose(mode) }).padding(vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(selected = mode == access, onClick = null, enabled = enabled)
                            Column {
                                Text(stringResource(mode.label()), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(mode.description()), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_access_close)) } },
    )
}

@Composable
private fun EntryView(e: ChatEntry, streaming: Boolean = false, files: ChatArtifactFiles? = null,
                      pollBusy: Boolean = false, onPollAnswer: ((Int?, String) -> Unit)? = null) {
    com.dpsmpx.dpai.chatui.ChatMessageView(
        line = com.dpsmpx.dpai.ui.ChatLine(e.text, "", mine = e.role == ChatRole.USER, work = e.chatWork), author = e.model,
        streaming = streaming, failed = e.status == EntryStatus.FAILED || e.status == EntryStatus.REFUSED,
        metadata = listOfNotNull(e.note),
        poll = e.poll?.let { poll ->
            { com.dpsmpx.dpai.chatui.ChatPollCard(poll.id.value, poll.question.text, poll.question.options,
                if (poll.question.allowText) com.dpsmpx.dpai.core.chat.PollQuestion.MAX_ANSWER else 0,
                poll.answer, pollBusy, onPollAnswer) }
        },
        attachment = if (e.images.isEmpty()) null else ({ Column { e.images.forEach { picture -> ChatPicture(picture) } } }),
        artifacts = { rendered -> if (files != null && (e.status == EntryStatus.OK || e.status == EntryStatus.LENGTH)) ChatArtifactCards(files, rendered) },
    )
}

/** Адрес ПК в заготовках Ollama и llama.cpp (D-105): образец частной сети — человек ставит адрес своего ПК. */
private const val PC_HOST_HINT = "192.168.1.2"

package com.dpsmpx.dpai.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfiles
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.providers.ModelInfo
import com.dpsmpx.dpai.providers.ProviderHosts
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

private fun kindName(k: ProviderKind): String = when (k) {
    ProviderKind.ANTHROPIC -> "Anthropic (ключ Console)"
    ProviderKind.OPENAI_COMPATIBLE -> "OpenAI-совместимый"
    ProviderKind.GEMINI -> "Google Gemini"
}

/** Адрес ПК в заготовках Ollama и llama.cpp (D-105): образец частной сети — человек ставит адрес своего ПК. */
private const val PC_HOST_HINT = "192.168.1.2"

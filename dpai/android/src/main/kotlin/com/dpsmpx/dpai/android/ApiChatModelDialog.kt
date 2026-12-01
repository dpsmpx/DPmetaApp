package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfiles
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.providers.ApiChatOptions
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.ModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Каталог читает только метаданные. Выбранная модель применяется к открытому разговору. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ApiChatModelDialog(
    profile: ApiProfile,
    selected: String?,
    effort: String?,
    fullAccess: Boolean,
    handoverRevision: String?,
    onApply: (String?, String?, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var model by remember(profile) { mutableStateOf(selected) }
    var depth by remember(profile) { mutableStateOf(effort) }
    var query by remember(profile) { mutableStateOf("") }
    var reload by remember(profile) { mutableIntStateOf(0) }
    var catalog by remember(profile, reload) { mutableStateOf<Outcome<List<ModelInfo>>?>(null) }
    val cancel = remember(profile, reload) { Cancel() }
    DisposableEffect(cancel) { onDispose(cancel::cancel) }
    LaunchedEffect(cancel) { catalog = withContext(Dispatchers.IO) { ModelsStore.chatModelCatalog(profile, cancel) } }

    val policy = AiAdmission.global.snapshot().policy
    val revision = policy?.revision
    var autoHandover by remember(profile, revision) { mutableStateOf(handoverRevision != null && handoverRevision == revision) }
    fun allowed(id: String): Boolean = id.isNotBlank() && ApiProfiles.validModel(id) &&
        ApiChatOptions.replacementModel(profile, id) == null &&
        (policy == null || AiModelRef.api(profile, id) in policy.allowed)
    val current = model ?: profile.model
    val replacement = ApiChatOptions.replacementModel(profile, current)
    val hasAlternative = allowed(current) && policy?.apiHandoverCandidates(AiModelRef.api(profile, current))?.isNotEmpty() == true
    val canHandover = hasAlternative && !fullAccess

    val models = (catalog as? Outcome.Success)?.value.orEmpty()
        .filter { it.id != profile.model && it.id != replacement && it.id.isNotBlank() &&
            ApiProfiles.validModel(it.id) && ApiChatOptions.replacementModel(profile, it.id) == null }
        .distinctBy { it.id }
    val visible = models.filter { query.isBlank() || it.id.contains(query.trim(), ignoreCase = true) || it.name?.contains(query.trim(), ignoreCase = true) == true }
    val efforts = ApiChatOptions.efforts(profile, current)
    val alternative = model != null && model != profile.model
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_model_effort)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    Text(stringResource(R.string.chat_model_scope), style = MaterialTheme.typography.bodySmall)
                    if (policy != null) Text(stringResource(R.string.chat_model_policy, policy.mode.name), style = MaterialTheme.typography.bodySmall)
                    if (profile.model.isNotBlank()) FilterChip(
                        selected = model == null, enabled = allowed(profile.model),
                        onClick = { if (model != null) depth = null; model = null },
                        label = { Text(stringResource(R.string.chat_model_profile_default, profile.model)) },
                    )
                    if (replacement != null) {
                        Text(stringResource(R.string.chat_model_gemini_migration, current), style = MaterialTheme.typography.bodySmall)
                        FilterChip(
                            selected = false, enabled = allowed(replacement),
                            onClick = { depth = null; model = replacement },
                            label = { Text(replacement) },
                        )
                    }
                    when (val result = catalog) {
                        null -> Text(stringResource(R.string.chat_models_loading))
                        is Outcome.Failure -> {
                            DiagnosticText(result.diagnostics.first().message, color = MaterialTheme.colorScheme.error)
                            TextButton(onClick = { reload++ }) { Text(stringResource(R.string.chat_models_retry)) }
                        }
                        is Outcome.Success -> if (models.isEmpty()) Text(stringResource(R.string.chat_models_no_alternatives))
                    }
                    Column(Modifier.fillMaxWidth()) {
                        if (alternative) Text(stringResource(R.string.chat_model_selected, model.orEmpty()), style = MaterialTheme.typography.labelLarge)
                        if (efforts.isNotEmpty()) {
                            Text(stringResource(R.string.chat_effort_label), style = MaterialTheme.typography.labelLarge)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(selected = depth == null, onClick = { depth = null },
                                    label = { Text(stringResource(R.string.chat_effort_default)) })
                                for (level in efforts) FilterChip(selected = depth == level, onClick = { depth = level }, label = { Text(level) })
                            }
                        } else if (allowed(current)) {
                            Text(stringResource(R.string.chat_effort_unavailable), style = MaterialTheme.typography.bodySmall)
                        }
                        if (alternative && fullAccess) Text(stringResource(R.string.chat_model_revoke_access), color = MaterialTheme.colorScheme.error)
                    }
                    Row(Modifier.fillMaxWidth().toggleable(canHandover && autoHandover, enabled = canHandover, role = Role.Checkbox) { autoHandover = it },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = canHandover && autoHandover, enabled = canHandover, onCheckedChange = null)
                        Text(stringResource(R.string.chat_handover_checkbox))
                    }
                    val handoverDetail = when {
                        fullAccess -> R.string.chat_handover_full_access
                        !canHandover -> R.string.chat_handover_needs_policy
                        else -> R.string.chat_handover_detail
                    }
                    Text(stringResource(handoverDetail), style = MaterialTheme.typography.bodySmall)
                    if (models.size > 6) OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.chat_model_search)) },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                items(visible, key = { it.id }) { candidate ->
                    FilterChip(selected = model == candidate.id, enabled = allowed(candidate.id),
                        onClick = { if (model != candidate.id) depth = null; model = candidate.id },
                        label = { Text(candidate.name?.let { "$it (${candidate.id})" } ?: candidate.id) })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = allowed(current), onClick = { onApply(model, depth?.takeIf { it in efforts }, revision.takeIf { canHandover && autoHandover }) }) {
                Text(stringResource(R.string.chat_model_apply))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.routing_cancel)) } },
    )
}

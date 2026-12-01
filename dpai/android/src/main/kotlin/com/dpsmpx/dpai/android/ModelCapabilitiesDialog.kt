package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ModelAvailability
import com.dpsmpx.dpai.accounts.ModelCapabilities
import com.dpsmpx.dpai.accounts.ModelCapabilityDraft
import com.dpsmpx.dpai.accounts.ModelRole
import com.dpsmpx.dpai.core.measure.Measure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Редактирует только возможности конкретной модели, без ключей и ручного создания доказательств. */
@Composable
internal fun ModelCapabilitiesDialog(profile: ApiProfile, onDone: () -> Unit) {
    val caps = remember(profile) { profile.capabilities ?: ModelCapabilities(ModelCapabilities.binding(profile)) }
    val original = remember(caps) { ModelCapabilityDraft.from(caps) }
    var roles by remember(caps) { mutableStateOf(original.roles) }
    var tools by remember(caps) { mutableStateOf(original.tools?.sorted()?.joinToString(", ") ?: "") }
    var knownTools by remember(caps) { mutableStateOf(original.tools != null) }
    var context by remember(caps) { mutableStateOf(original.contextTokens?.toString().orEmpty()) }
    var complexity by remember(caps) { mutableStateOf(original.maximumComplexity?.toString().orEmpty()) }
    var cost by remember(caps) { mutableStateOf(original.relativeCost?.toString().orEmpty()) }
    var remaining by remember(caps) { mutableStateOf(original.remainingCalls?.toString().orEmpty()) }
    var code by remember(caps) { mutableStateOf(original.code) }
    var reasoning by remember(caps) { mutableStateOf(original.reasoning) }
    var availability by remember(caps) { mutableStateOf(original.availability) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val unknown = stringResource(R.string.model_caps_unknown)
    val invalid = stringResource(R.string.model_caps_invalid)
    fun number(value: String, min: Long, max: Long): Long? {
        if (value.isBlank()) return null
        return value.trim().toLongOrNull()?.takeIf { it in min..max } ?: throw IllegalArgumentException()
    }
    fun draft() = ModelCapabilityDraft(roles,
        if (knownTools) tools.split(',').map(String::trim).filter(String::isNotEmpty).toSet() else null,
        number(context, 1, 10_000_000), code, reasoning, number(cost, 1, 1_000_000),
        number(remaining, 0, Long.MAX_VALUE), number(complexity, 1, 5), availability)
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(stringResource(R.string.model_caps_title)) },
        text = {
            Column(Modifier.heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${profile.name} · ${profile.model}", style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.model_caps_intro), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.model_caps_roles))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (role in ModelRole.entries) FilterChip(selected = role in roles, enabled = !busy,
                        onClick = { roles = if (role in roles) roles - role else roles + role }, label = { Text(role.name) })
                }
                FilterChip(selected = knownTools, enabled = !busy, onClick = { knownTools = !knownTools },
                    label = { Text(stringResource(R.string.model_caps_tools_known)) })
                OutlinedTextField(tools, { tools = it }, enabled = knownTools && !busy, singleLine = false,
                    label = { Text(stringResource(R.string.model_caps_tools)) }, modifier = Modifier.fillMaxWidth())
                CapabilityNumber(context, { context = it }, stringResource(R.string.model_caps_context), caps.contextTokens, !busy)
                CapabilityNumber(complexity, { complexity = it }, stringResource(R.string.model_caps_complexity), caps.maximumComplexity, !busy)
                CapabilityNumber(cost, { cost = it }, stringResource(R.string.model_caps_cost), caps.relativeCost, !busy)
                CapabilityNumber(remaining, { remaining = it }, stringResource(R.string.model_caps_remaining), caps.remainingCalls, !busy)
                CapabilityBoolean(stringResource(R.string.model_caps_code), code, { code = it }, !busy)
                CapabilityBoolean(stringResource(R.string.model_caps_reasoning), reasoning, { reasoning = it }, !busy)
                Text(stringResource(R.string.model_caps_availability))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = availability == null, enabled = !busy, onClick = { availability = null }, label = { Text(unknown) })
                    for (value in ModelAvailability.entries) FilterChip(selected = availability == value, enabled = !busy,
                        onClick = { availability = value }, label = { Text(value.name) })
                }
                Text(stringResource(R.string.model_caps_evidence, caps.verified.size), style = MaterialTheme.typography.titleSmall)
                for (entry in caps.verified.asReversed()) {
                    Text(stringResource(R.string.model_caps_result, entry.complexity,
                        if (entry.passed) "PASS" else "FAIL"), style = MaterialTheme.typography.bodySmall)
                    DiagnosticText(entry.evidence, style = MaterialTheme.typography.labelSmall)
                }
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                val next = try { draft().also { it.applyTo(caps) } } catch (_: IllegalArgumentException) {
                    error = invalid
                    return@TextButton
                }
                busy = true
                scope.launch {
                    error = withContext(Dispatchers.IO) { ModelsStore.saveModelCapabilities(profile, next) }
                    busy = false
                    if (error == null) onDone()
                }
            }) { Text(stringResource(R.string.model_caps_save)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDone) { Text(stringResource(R.string.routing_cancel)) } },
    )
}

@Composable
private fun CapabilityNumber(value: String, change: (String) -> Unit, label: String, original: Measure<Long>, enabled: Boolean) {
    OutlinedTextField(value, change, enabled = enabled, singleLine = true,
        label = { Text(label) }, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        supportingText = {
            Text(if (value == original.orNull()?.toString().orEmpty() && original is Measure.Known) original.source.name
                else if (value.isBlank()) stringResource(R.string.model_caps_unknown) else "ESTIMATED")
        })
}

@Composable
private fun CapabilityBoolean(label: String, value: Boolean?, change: (Boolean?) -> Unit, enabled: Boolean) {
    Text(label)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected = value == null, enabled = enabled, onClick = { change(null) }, label = { Text(stringResource(R.string.model_caps_unknown)) })
        FilterChip(selected = value == true, enabled = enabled, onClick = { change(true) }, label = { Text(stringResource(R.string.model_caps_yes)) })
        FilterChip(selected = value == false, enabled = enabled, onClick = { change(false) }, label = { Text(stringResource(R.string.model_caps_no)) })
    }
}

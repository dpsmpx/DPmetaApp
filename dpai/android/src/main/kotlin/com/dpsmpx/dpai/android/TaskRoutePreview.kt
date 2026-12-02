package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.ModelRole
import com.dpsmpx.dpai.tasks.ModelRouteRejection
import com.dpsmpx.dpai.tasks.ModelRouteRequest
import com.dpsmpx.dpai.tasks.ModelTaskRouter
import com.dpsmpx.dpai.tasks.TaskClass
import com.dpsmpx.dpai.tasks.TaskDifficulty
import com.dpsmpx.dpai.tasks.TaskDifficultyClassifier
import com.dpsmpx.dpai.tasks.TaskFactsDraft
import com.dpsmpx.dpai.ui.ProjectTaskEstimate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Предварительные кандидаты API; подтверждение здесь не является разрешением на запуск. */
@Composable
internal fun TaskRoutePreview(estimate: ProjectTaskEstimate, minimum: TaskDifficulty, taskClass: TaskClass, enabled: Boolean,
    savedFacts: TaskFactsDraft, onSaveFacts: (TaskFactsDraft) -> Unit, role: ModelRole = ModelRole.IMPLEMENTER) {
    var expanded by remember(estimate) { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }, enabled = enabled) { Text(stringResource(R.string.task_route_title)) }
    if (!expanded) return
    val context = LocalContext.current.applicationContext
    val profiles by ModelsStore.profiles.collectAsState()
    val ready by ModelsStore.ready.collectAsState()
    val gate = AiAdmission.global
    var state by remember { mutableStateOf(gate.snapshot()) }
    var failure by remember { mutableStateOf(gate.failure()) }
    LaunchedEffect(context) { withContext(Dispatchers.IO) { ModelsStore.init(context) } }
    Poll(periodMs = 2_000) { state = gate.snapshot(); failure = gate.failure() }
    var draft by remember(estimate, savedFacts) { mutableStateOf(savedFacts) }
    var lines by remember(estimate, savedFacts) { mutableStateOf(savedFacts.changedLines?.toString().orEmpty()) }
    var dependencies by remember(estimate, savedFacts) { mutableStateOf(savedFacts.dependencies?.toString().orEmpty()) }
    var files by remember(estimate, savedFacts) { mutableStateOf(savedFacts.files?.toString().orEmpty()) }
    var modules by remember(estimate, savedFacts) { mutableStateOf(savedFacts.modules?.toString().orEmpty()) }
    fun count(text: String): Int? = text.trim().toIntOrNull()?.takeIf { it >= 0 }
    val linesValid = lines.isBlank() || count(lines) != null
    val depsValid = dependencies.isBlank() || count(dependencies) != null
    val filesValid = files.isBlank() || count(files) != null
    val modulesValid = modules.isBlank() || count(modules) != null
    Text(stringResource(R.string.task_route_intro), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(lines, { lines = it }, enabled = enabled, isError = !linesValid, singleLine = true,
        label = { Text(stringResource(R.string.task_route_lines)) }, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    OutlinedTextField(dependencies, { dependencies = it }, enabled = enabled, isError = !depsValid, singleLine = true,
        label = { Text(stringResource(R.string.task_route_dependencies)) }, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    OutlinedTextField(files, { files = it }, enabled = enabled, isError = !filesValid, singleLine = true,
        label = { Text(stringResource(R.string.task_route_files)) }, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    OutlinedTextField(modules, { modules = it }, enabled = enabled, isError = !modulesValid, singleLine = true,
        label = { Text(stringResource(R.string.task_route_modules)) }, modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    FactChoice(stringResource(R.string.task_route_architecture), draft.architectural, enabled) { draft = draft.copy(architectural = it) }
    FactChoice(stringResource(R.string.task_route_security), draft.securitySensitive, enabled) { draft = draft.copy(securitySensitive = it) }
    FactChoice(stringResource(R.string.task_route_irreversible), draft.irreversible, enabled) { draft = draft.copy(irreversible = it) }
    FactChoice(stringResource(R.string.task_route_novel), draft.novelSolution, enabled) { draft = draft.copy(novelSolution = it) }
    FactChoice(stringResource(R.string.task_route_checks), draft.checksAvailable, enabled) { draft = draft.copy(checksAvailable = it) }
    FactChoice(stringResource(R.string.task_route_spec), draft.specificationComplete, enabled) { draft = draft.copy(specificationComplete = it) }
    FactChoice(stringResource(R.string.task_route_regression), draft.regressionRisk, enabled) { draft = draft.copy(regressionRisk = it) }
    if (!linesValid || !depsValid || !filesValid || !modulesValid) {
        Text(stringResource(R.string.task_route_invalid), color = MaterialTheme.colorScheme.error)
        return
    }
    val proposed = draft.copy(changedLines = count(lines), dependencies = count(dependencies), files = count(files), modules = count(modules))
    TextButton(enabled = enabled && proposed != savedFacts, onClick = { onSaveFacts(proposed) }) {
        Text(stringResource(R.string.task_route_save_facts))
    }
    if (!savedFacts.empty) Text(stringResource(R.string.task_route_facts_saved), style = MaterialTheme.typography.bodySmall)
    val facts = proposed.applyTo(estimate.facts)
    val assessment = TaskDifficultyClassifier.assess(facts, minimum, taskClass)
    var confirmed by remember(estimate, facts, minimum, taskClass, state.revision, profiles, failure) { mutableStateOf(false) }
    Text(stringResource(R.string.task_difficulty_result, assessment.difficulty.name), style = MaterialTheme.typography.titleSmall)
    if (assessment.independentAudit) Text(stringResource(R.string.task_route_audit), color = MaterialTheme.colorScheme.error)
    if (assessment.confirmation) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = confirmed, enabled = enabled, onCheckedChange = { confirmed = it })
            Text(stringResource(R.string.task_route_confirm_preview))
        }
    }
    val policy = state.policy
    if (!ready || policy == null || failure != null) {
        Text(stringResource(if (!ready) R.string.task_route_loading else if (failure != null) R.string.task_route_policy_error
            else R.string.task_route_no_policy), style = MaterialTheme.typography.bodySmall)
        return
    }
    val selection = ModelTaskRouter.select(profiles, policy, ModelRouteRequest(
        role, assessment, requiresCode = true, confirmedAssessment = confirmed))
    if (selection.blocked != null) return
    Text(stringResource(R.string.task_route_candidates, selection.candidates.size), style = MaterialTheme.typography.titleSmall)
    val names = profiles.associateBy { it.id }
    for (candidate in selection.candidates) {
        val p = candidate.ref.profile?.let(names::get)
        Text("${p?.name.orEmpty()} · ${candidate.ref.model}", style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.task_route_candidate_detail,
            if (candidate.verifiedAtRequiredDifficulty) stringResource(R.string.task_route_verified) else stringResource(R.string.task_route_unverified),
            candidate.relativeCost?.toString() ?: stringResource(R.string.task_difficulty_unknown),
            candidate.remainingCalls?.toString() ?: stringResource(R.string.task_difficulty_unknown)), style = MaterialTheme.typography.bodySmall)
    }
    for ((ref, reason) in selection.rejected) {
        Text("${ref.profile?.let(names::get)?.name.orEmpty()} · ${ref.model}: ${routeReason(reason)}", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun FactChoice(label: String, value: Boolean?, enabled: Boolean, change: (Boolean?) -> Unit) {
    val unknown = stringResource(R.string.task_difficulty_unknown)
    val yes = stringResource(R.string.model_caps_yes)
    val no = stringResource(R.string.model_caps_no)
    Pick(label, when (value) { true -> yes; false -> no; null -> unknown },
        listOf("unknown" to unknown, "yes" to yes, "no" to no)) {
        if (enabled) change(when (it) { "yes" -> true; "no" -> false; else -> null })
    }
}

@Composable
internal fun routeReason(reason: ModelRouteRejection): String = stringResource(when (reason) {
    ModelRouteRejection.CONFIRMATION_REQUIRED -> R.string.task_route_reason_confirmation
    ModelRouteRejection.INDEPENDENCE_UNPROVEN -> R.string.task_route_reason_independence
    ModelRouteRejection.NOT_ALLOWED -> R.string.task_route_reason_policy
    ModelRouteRejection.PROFILE_MISSING_OR_STALE -> R.string.task_route_reason_profile
    ModelRouteRejection.ROLE_UNSUPPORTED -> R.string.task_route_reason_role
    ModelRouteRejection.DIFFICULTY_UNSUPPORTED -> R.string.task_route_reason_difficulty
    ModelRouteRejection.UNAVAILABLE -> R.string.task_route_reason_availability
    ModelRouteRejection.QUOTA_EXHAUSTED -> R.string.task_route_reason_quota
    ModelRouteRejection.TOOLS_UNSUPPORTED -> R.string.task_route_reason_tools
    ModelRouteRejection.CONTEXT_INSUFFICIENT -> R.string.task_route_reason_context
    ModelRouteRejection.CODE_UNSUPPORTED -> R.string.task_route_reason_code
    ModelRouteRejection.REASONING_UNSUPPORTED -> R.string.task_route_reason_reasoning
    ModelRouteRejection.VERIFICATION_FAILED -> R.string.task_route_reason_verification
})

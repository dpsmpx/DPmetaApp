package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.Intervention
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.Conversation
import com.dpsmpx.dpai.providers.EntryStatus
import com.dpsmpx.dpai.ui.AgentTrial
import com.dpsmpx.dpai.ui.ChatLine
import com.dpsmpx.dpai.ui.CommandEvidence
import com.dpsmpx.dpai.ui.SessionScreen
import com.dpsmpx.dpai.ui.TrialExecutor
import com.dpsmpx.dpai.ui.TrialMedian
import com.dpsmpx.dpai.ui.TrialPoll
import com.dpsmpx.dpai.ui.agentSeries
import com.dpsmpx.dpai.ui.cliTaskTrials

/** Только соседние запрос и ответ. В тексте запроса нет байтов изображения или PDF. */
internal fun apiTrials(chat: Conversation): List<AgentTrial> = buildList {
    for (index in 1 until chat.entries.size) {
        val user = chat.entries[index - 1]
        val reply = chat.entries[index]
        if (user.role != ChatRole.USER || reply.role != ChatRole.ASSISTANT || user.imported || reply.imported ||
            user.text.isBlank() || user.images.isNotEmpty() || user.note != null) continue
        val transfer = chat.entries.getOrNull(index - 2)?.takeIf { it.imported && it.role == ChatRole.USER }
        val prompt = if (transfer == null) user.text else transfer.text + "\n\n" + user.text
        val label = "API · ${reply.model ?: "?"} · ${chat.id.value.takeLast(6)}"
        val model = reply.model?.takeIf { it.isNotBlank() }
        // Без модели нельзя приписать попытку одному из исполнителей.
        val identity = if (model == null) TrialExecutor("unknown:${chat.id.value}:$index", "", "$label #${index + 1}")
            else TrialExecutor(chat.profile.value, model, "API · $model · ${chat.profile.value.takeLast(6)}")
        val poll = when {
            reply.poll == null -> TrialPoll.NONE
            reply.poll?.answer == null -> TrialPoll.OPEN
            else -> TrialPoll.ANSWERED
        }
        add(AgentTrial(prompt, label, reply.text, reply.chatWork, reply.status == EntryStatus.OK && reply.poll == null,
            index + 1, identity, poll, reply.decisions))
    }
}

internal fun comparisonGroups(project: ProjectId, chatKey: String, chats: List<Conversation>,
                              lines: List<ChatLine>): List<List<AgentTrial>> {
    val api = chats.filter { it.project == project }
        .sortedWith(compareByDescending<Conversation> { it.id.value == chatKey }.thenByDescending { it.updatedAt })
        .flatMap { apiTrials(it).asReversed() }
    return (cliTaskTrials(lines).asReversed() + api).groupBy { it.prompt }.values.sortedByDescending { it.size }
}

@Composable
private fun TaskActivity(model: DemoModel, project: ProjectId, session: SessionScreen) {
    val task = session.task ?: return
    var snapshot by remember(model, project, task, session.session) {
        mutableStateOf<Outcome<Map<Intervention, Long>?>?>(null)
    }
    LaunchedEffect(model, project, task, session.session) {
        snapshot = withContext(Dispatchers.IO) { model.interventions(project, task, session.session) }
    }
    val summary = when (val read = snapshot) {
        null -> return
        is Outcome.Failure -> stringResource(R.string.agent_activity_unavailable)
        is Outcome.Success -> read.value?.let { counts ->
            stringResource(R.string.agent_task_activity, counts.getValue(Intervention.FILE_EDIT),
                counts.getValue(Intervention.PAUSE), counts.getValue(Intervention.RESUME),
                counts.getValue(Intervention.TRANSFER), counts.getValue(Intervention.QUEUE),
                counts.getValue(Intervention.WITHDRAW), counts.getValue(Intervention.POLL_REPLY))
        } ?: stringResource(R.string.agent_activity_unknown)
    }
    Text(summary, style = MaterialTheme.typography.bodySmall)
    HorizontalDivider()
}

@Composable
internal fun AgentComparison(project: ProjectId, session: SessionScreen?, chatKey: String, model: DemoModel?) {
    // Фиксируем выборку до выхода из вкладки, чтобы новый ответ не смещал базовый ход.
    val groups = remember(project, chatKey) {
        comparisonGroups(project, chatKey, ModelsStore.chats.value, session?.takeIf { it.project == project }?.chat.orEmpty())
    }
    if (model != null && session != null && session.project == project) TaskActivity(model, project, session)
    Text(stringResource(R.string.agent_compare_hint), style = MaterialTheme.typography.bodySmall)
    if (groups.isEmpty()) {
        Text(stringResource(R.string.agent_no_trials))
        return
    }
    var group by remember(groups) { mutableIntStateOf(0) }
    var chooser by remember { mutableStateOf(false) }
    val trials = groups[group]
    TextButton(onClick = { chooser = !chooser }) { Text(stringResource(R.string.agent_choose_prompt, group + 1, groups.size)) }
    if (chooser) {
        var search by remember { mutableStateOf("") }
        OutlinedTextField(search, { search = it }, label = { Text(stringResource(R.string.agent_search)) })
        var limit by remember(search) { mutableIntStateOf(12) }
        val matches = groups.indices.filter { groups[it].first().prompt.contains(search, ignoreCase = true) }
        for (i in matches.take(limit)) TextButton(onClick = { group = i; chooser = false }) {
            Text("#${i + 1} ×${groups[i].size} · " + groups[i].first().prompt.take(100))
        }
        if (matches.size > limit) TextButton(onClick = { limit += 12 }) { Text(stringResource(R.string.agent_more)) }
        return
    }
    var baseline by remember(groups, group) { mutableIntStateOf(0) }
    var criteria by remember(groups, group) { mutableStateOf("") }
    var requireCommand by remember(groups, group) { mutableStateOf(false) }
    var count by remember(groups, group) { mutableIntStateOf(6) }
    Text(trials.first().prompt.take(500), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(criteria, { if (it.length <= 512 && it.lines().size <= 8) criteria = it },
        label = { Text(stringResource(R.string.agent_fragments)) }, modifier = Modifier.fillMaxWidth())
    FilterChip(requireCommand, onClick = { requireCommand = !requireCommand },
        label = { Text(stringResource(R.string.agent_command)) })
    if (trials.size == 1) Text(stringResource(R.string.agent_repeat))
    val required = criteria.lines().map(String::trim).filter(String::isNotEmpty).distinct()
    if (trials.size > 1) {
        val series = remember(trials, required, requireCommand) { agentSeries(trials, required, requireCommand) }
        var shown by remember(groups, group) { mutableIntStateOf(6) }
        fun metric(m: TrialMedian) = m.value?.let { "$it (n=${m.samples})" } ?: "?"
        for (row in series.take(shown)) {
            HorizontalDivider()
            Text(row.executor.label, style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.agent_series, row.attempts, row.completed, row.completionUnknown,
                row.accepted, row.inconclusive))
            Text(stringResource(R.string.agent_medians, metric(row.durationMs), metric(row.tokens)))
            if (row.accepted in 1 until row.attempts) {
                Text(stringResource(R.string.agent_accepted_medians,
                    metric(row.acceptedDurationMs), metric(row.acceptedTokens)))
            }
            if (requireCommand) {
                fun count(state: CommandEvidence) = row.commands.getOrDefault(state, 0)
                Text(stringResource(R.string.agent_command_summary, count(CommandEvidence.SUCCESS),
                    count(CommandEvidence.FAILED), count(CommandEvidence.ABSENT), count(CommandEvidence.UNKNOWN)))
            }
            if (row.decisionSamples > 0) Text(stringResource(R.string.agent_decisions,
                row.approved, row.declined, row.unanswered, row.decisionSamples))
            if (row.pollSamples > 0) Text(stringResource(R.string.agent_polls, row.polls, row.answered, row.pollSamples))
        }
        if (shown < series.size) TextButton(onClick = { shown += 6 }) { Text(stringResource(R.string.agent_more)) }
    }
    for ((i, trial) in trials.take(count).withIndex()) {
        HorizontalDivider()
        val score = trial.evaluate(required, requireCommand)
        val base = trials[baseline]
        val delta = trial.compareToBaseline(base)
        FilterChip(i == baseline, onClick = { baseline = i },
            label = { Text("${trial.executor} #${trial.position}" + if (i == baseline) stringResource(R.string.agent_baseline) else "") })
        fun mark(value: Boolean?) = when (value) { true -> "✓"; false -> "✗"; null -> "?" }
        fun metric(value: Long?, diff: Long?, partial: Boolean = false): String {
            if (value == null) return "?"
            val change = if (i == baseline || diff == null) "" else " (Δ " + (if (diff > 0) "+" else "") + diff + ")"
            return (if (partial) "≥" else "") + value + change
        }
        val tokens = trial.work?.tokens
        Text(stringResource(R.string.agent_quality, score.passed, score.total, score.unknown))
        Text(stringResource(R.string.agent_metrics, metric(trial.work?.durationMs, delta?.durationMs),
            metric(tokens?.known, delta?.tokens, tokens?.incomplete == true)))
        Text(stringResource(R.string.agent_details, mark(score.completed), mark(score.nonempty), mark(score.toolsClean)),
            style = MaterialTheme.typography.bodySmall)
        if (trial.poll == TrialPoll.OPEN || trial.poll == TrialPoll.ANSWERED)
            Text(stringResource(if (trial.poll == TrialPoll.OPEN) R.string.agent_poll_open else R.string.agent_poll_answered),
                style = MaterialTheme.typography.bodySmall)
        trial.decisions?.let {
            Text(stringResource(R.string.agent_decisions, it.approved, it.declined, it.unanswered, 1),
                style = MaterialTheme.typography.bodySmall)
        }
        score.commandEvidence?.let { evidence ->
            val message = when (evidence) {
                CommandEvidence.SUCCESS -> R.string.agent_command
                CommandEvidence.FAILED -> R.string.agent_command_failed
                CommandEvidence.ABSENT -> R.string.agent_command_absent
                CommandEvidence.UNKNOWN -> R.string.agent_command_unknown
            }
            Text(mark(score.command) + " " + stringResource(message))
        }
        for ((fragment, ok) in score.fragments) Text(mark(ok) + " " + fragment)
        var expanded by remember(trial) { mutableStateOf(false) }
        if (trial.answer.isNotBlank()) TextButton(onClick = { expanded = !expanded }) { Text(stringResource(R.string.agent_show_answer)) }
        if (expanded) Text(trial.answer.take(4000), style = MaterialTheme.typography.bodySmall)
    }
    if (count < trials.size) TextButton(onClick = { count += 6 }) { Text(stringResource(R.string.agent_more)) }
}

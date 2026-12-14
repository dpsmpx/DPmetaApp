package com.dpsmpx.dpai.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.dpsmpx.dpai.chatui.readChatTextDocument
import com.dpsmpx.dpai.contexts.TokenEstimate
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.ui.AgentAcceptance
import com.dpsmpx.dpai.ui.AgentBook
import com.dpsmpx.dpai.ui.AgentChecks
import com.dpsmpx.dpai.ui.SessionScreen
import com.dpsmpx.dpai.ui.AgentCheckpoint
import com.dpsmpx.dpai.ui.AgentHandoff
import com.dpsmpx.dpai.ui.NewTaskForm
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.ui.AgentBookStore
import com.dpsmpx.dpai.ui.AgentSelection
import com.dpsmpx.dpai.ui.AgentSkill
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val secureBook = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

@Composable
internal fun AgentBookDialog(state: ChatFileAttachments, model: DemoModel?, chatKey: String, session: SessionScreen?, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var place by remember { mutableStateOf<ChatProjectFiles?>(null) }
    var saved by remember { mutableStateOf<AgentBookStore.Saved?>(null) }
    var book by remember { mutableStateOf(AgentBook()) }
    var proofDrafts by remember { mutableStateOf(emptyMap<String, String>()) }
    var verified by remember { mutableStateOf(emptyMap<String, AgentAcceptance>()) }
    var selected by remember { mutableStateOf(AgentSelection()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(true) }
    var tab by remember { mutableIntStateOf(0) }
    var edit by remember { mutableStateOf<AgentEdit?>(null) }
    fun resolve() = state.resolve?.invoke() ?: Outcome.failure(DiagCode.STATE_CONFLICT, "Проект недоступен")
    fun store(target: ChatProjectFiles) = AgentBookStore(
        DocumentStore(NioVfs(context.noBackupFilesDir.toPath()), "agent-books"), DraftEncryption, target.revision, target.profile)
    LaunchedEffect(state) {
        val result = withContext(Dispatchers.IO) { resolve().then { target -> store(target).load().map { target to it } } }
        result.valueOrNull()?.let { (target, version) -> place = target; saved = version; book = version.book }
        error = result.errors.firstOrNull()?.message
        busy = false
    }
    val target = place
    val packet = remember(book, selected, target) { target?.let { book.packet(it.profile, selected) } }
    val label = stringResource(R.string.agent_context)
    fun currentPlace(): Outcome<ChatProjectFiles> = resolve().then { current ->
        if (target == null || current.revision != target.revision)
            Outcome.failure(DiagCode.STATE_CONFLICT, "Дерево или профиль изменились")
        else Outcome.success(current)
    }
    fun complete(id: String, proof: String) {
        if (busy) return
        val repeat = id in book.results
        val candidate = book.complete(id, proof)
        fun accept() {
            book = candidate
            proofDrafts = proofDrafts - id
            if (!repeat) selected = selected.copy(step = null)
            error = null
        }
        if (id !in candidate.checks) return accept()
        busy = true
        scope.launch {
            val check = withContext(Dispatchers.IO) {
                currentPlace().then { current ->
                    current.read(context) { tree ->
                        AgentAcceptance.check(candidate, id, current.revision, current.profile, tree::read) {
                            currentPlace().map { }
                        }
                    }
                }
            }
            busy = false
            when (check) {
                is Outcome.Failure -> error = check.errors.first().message
                is Outcome.Success -> {
                    verified = verified + (id to check.value)
                    accept()
                    if (repeat) android.widget.Toast.makeText(context, R.string.agent_rechecked, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    fun save(attach: Boolean, transfer: ((AgentHandoff) -> Outcome<String>)? = null) {
        if (busy || target == null) return
        val snapshot = book
        val step = if (transfer == null) null else snapshot.handoff(target.profile, selected).valueOrNull() ?: return
        val entry = if (attach) ChatFileAttachments.Entry(label, packet?.valueOrNull() ?: return, target.revision) else null
        if (entry != null) {
            val check = state.checkAddition(entry)
            if (check is Outcome.Failure) { error = check.errors.first().message; return }
        }
        busy = true
        val proofs = verified
        val expected = saved?.hash
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                currentPlace().then { current ->
                    val storage = store(current)
                    if (proofs.isEmpty()) storage.save(snapshot, expected)
                    else current.read(context) { tree ->
                        storage.save(snapshot, expected, proofs, tree::read) { currentPlace().map { } }
                    }
                }
            }
            busy = false
            if (result is Outcome.Failure) error = result.errors.first().message
            else {
                if (transfer != null && step != null) {
                    busy = true
                    val delivery = withContext(Dispatchers.IO) {
                        currentPlace().then { transfer(step) }
                    }
                    busy = false
                    when (delivery) {
                        is Outcome.Failure -> state.error = delivery.errors.first().message
                        is Outcome.Success -> android.widget.Toast.makeText(context, delivery.value, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                if (entry != null) state.add(Outcome.success(entry))
                close()
            }
        }
    }

    val skillPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                readChatTextDocument(context, uri).then { AgentSkill.parse(it.text) }
            }
            error = result.errors.firstOrNull()?.message
            result.valueOrNull()?.let { edit = AgentEdit(true, null, it.name, it.description, it.body) }
            busy = false
        }
    }
    edit?.let { draft ->
        AgentCardEditor(draft, book, { edit = null }) { updated -> book = updated; edit = null; error = null }
    }

    AlertDialog(
        properties = secureBook,
        onDismissRequest = { if (!busy) close() },
        title = { Text(stringResource(R.string.agent_title)) },
        text = {
            Column {
                if (busy) CircularProgressIndicator()
                error?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
                if (!busy && target != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(R.string.agent_plan, R.string.agent_memory, R.string.agent_skills, R.string.agent_preview, R.string.agent_compare)
                            .forEachIndexed { index, id ->
                                FilterChip(tab == index, onClick = { tab = index; error = null }, label = { Text(stringResource(id)) })
                            }
                    }
                    key(tab) {
                        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            when (tab) {
                                4 -> AgentComparison(target.project.project, session, chatKey, model)
                                0 -> AgentPlanEditor(book, selected, ::complete, proofDrafts, { id, proof ->
                                    proofDrafts = proofDrafts + (id to proof)
                                }, {
                                    if (it.plan != book.plan || it.goal != book.goal) proofDrafts = emptyMap()
                                    verified = verified.filterKeys { id -> id in it.results }
                                    book = it
                                    error = null
                                }, { selected = it },
                                    { name, result -> edit = AgentEdit(false, name = name.take(80), body = result) })
                                1, 2 -> {
                                    val skills = tab == 2
                                    val names = if (skills) book.skills.keys else book.notes.keys
                                    val chosen = if (skills) selected.skills else selected.notes
                                    fun choose(next: Set<String>) {
                                        selected = if (skills) selected.copy(skills = next) else selected.copy(notes = next)
                                    }
                                    Text(stringResource(if (skills) R.string.agent_skill_hint else R.string.agent_memory_hint))
                                    FlowRow {
                                        TextButton(onClick = { edit = AgentEdit(skills) }) { Text(stringResource(R.string.agent_new)) }
                                        if (skills) TextButton(onClick = { skillPicker.launch(arrayOf("*/*")) }) {
                                            Text(stringResource(R.string.agent_import))
                                        }
                                    }
                                    if (skills) {
                                        for ((name, title, body) in listOf(
                                            Triple("review", R.string.agent_review, R.string.agent_review_body),
                                            Triple("reproduce", R.string.agent_reproduce, R.string.agent_reproduce_body),
                                        )) {
                                            val description = stringResource(title)
                                            val instructions = stringResource(body)
                                            if (name !in names) TextButton(onClick = {
                                                edit = AgentEdit(true, name = name, description = description, body = instructions)
                                            }) { Text(stringResource(R.string.agent_template, description)) }
                                        }
                                    }
                                    for (name in names) {
                                        val skill = if (skills) book.skills.getValue(name) else null
                                        FilterChip(name in chosen, onClick = { choose(if (name in chosen) chosen - name else chosen + name) },
                                            label = { Text(name) })
                                        Text(skill?.description ?: book.notes.getValue(name), style = MaterialTheme.typography.bodySmall)
                                        Row {
                                            TextButton(onClick = { edit = AgentEdit(skills, name, name, skill?.description.orEmpty(),
                                                skill?.body ?: book.notes.getValue(name)) }) { Text(stringResource(R.string.agent_edit)) }
                                            TextButton(onClick = {
                                                choose(chosen - name)
                                                book = if (skills) book.copy(skills = book.skills - name) else book.copy(notes = book.notes - name)
                                            }) { Text(stringResource(R.string.agent_remove)) }
                                        }
                                    }
                                }
                                else -> {
                                    Text(stringResource(R.string.agent_preview_hint))
                                    packet?.valueOrNull()?.let {
                                        Text(stringResource(R.string.agent_size, it.length, TokenEstimate.of(it)))
                                        Text(it)
                                    }
                                    packet?.errors?.firstOrNull()?.let { DiagnosticText(it.message) }
                                    if (selected.step != null && packet is Outcome.Success) {
                                        if (model == null || session?.actions?.contains(com.dpsmpx.dpai.ui.SessionAction.STOP) == true)
                                            Text(stringResource(R.string.agent_stop_first))
                                        else AgentTransfer(model, target) { transfer -> save(false, transfer) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            FlowRow {
                TextButton(enabled = !busy && saved != null, onClick = { save(false) }) { Text(stringResource(R.string.agent_save)) }
                if (tab == 3) TextButton(enabled = !busy && packet is Outcome.Success, onClick = { save(true) }) {
                    Text(stringResource(R.string.agent_attach))
                }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
private fun AgentTransfer(model: DemoModel, place: ChatProjectFiles, send: ((AgentHandoff) -> Outcome<String>) -> Unit) {
    val profiles by ModelsStore.profiles.collectAsState()
    val context = LocalContext.current.applicationContext
    var recipient by remember { mutableStateOf<String?>(null) }
    Text(stringResource(R.string.agent_transfer_hint), style = MaterialTheme.typography.bodySmall)
    FlowRow {
        for (profile in profiles) {
            val id = "api:" + profile.id.value
            FilterChip(recipient == id, onClick = { recipient = id }, label = { Text("API · " + profile.name) })
        }
        for (executor in Executor.entries) {
            FilterChip(recipient == executor.name, onClick = { recipient = executor.name }, label = { Text("CLI · " + executor.title) })
        }
    }
    val profile = profiles.find { "api:" + it.id.value == recipient }
    val executor = Executor.entries.find { it.name == recipient }
    if (profile != null || executor != null) TextButton(onClick = {
        val key = com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.Clock.SYSTEM,
            com.dpsmpx.dpai.core.clock.RandomSource.secure()).next(com.dpsmpx.dpai.core.ids.IdKinds.OPERATION).value
        send { step ->
            if (profile != null) {
                if (ModelsStore.receiveStep(profile, place, step))
                    Outcome.success(context.getString(R.string.agent_received, profile.name, step.title))
                else Outcome.failure(DiagCode.STATE_CONFLICT, context.getString(R.string.agent_failed))
            } else {
                NewTaskForm.command(step.title, step.text, key, scope = step.scope.joinToString(","), executor = requireNotNull(executor))
                    .then { command -> model.selectProject(place.project.project).then { model.addTask(command, place.project) } }
                    .map { context.getString(R.string.agent_created, it.value) }
            }
        }
    }) { Text(stringResource(R.string.agent_transfer, profile?.name ?: executor?.title.orEmpty())) }
}

@Composable
private fun AgentPlanEditor(book: AgentBook, selection: AgentSelection, complete: (String, String) -> Unit,
                            drafts: Map<String, String>, draft: (String, String) -> Unit, change: (AgentBook) -> Unit,
                            select: (AgentSelection) -> Unit, rememberResult: (String, String) -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    val editable = book.results.isEmpty() && book.checkpoints.isEmpty() && book.checks.isEmpty()
    var editing by remember { mutableStateOf<String?>(null) }
    editing?.let { id ->
        CheckpointEditor(book.checkpoints[id], { editing = null }) { point ->
            change(book.copy(checkpoints = book.checkpoints + (id to point)))
            editing = null
        }
    }
    fun replace(next: AgentBook) {
        change(next.copy(results = emptyMap()))
        select(selection.copy(step = null))
        error = null
    }
    Text(stringResource(R.string.agent_goal_hint))
    OutlinedTextField(book.goal, { replace(book.copy(goal = it)) }, enabled = editable,
        label = { Text(stringResource(R.string.agent_goal)) }, modifier = Modifier.fillMaxWidth())
    FilterChip(selection.includeGoal, onClick = { select(selection.copy(includeGoal = !selection.includeGoal)) },
        label = { Text(stringResource(R.string.agent_include_goal)) })
    if (book.checks.isNotEmpty() && book.results.isEmpty() && book.checkpoints.isEmpty()) {
        TextButton(onClick = { change(book.copy(checks = emptyMap())) }) { Text(stringResource(R.string.agent_clear_checks)) }
    }
    if (editable) {
        TextButton(enabled = book.goal.isNotBlank(), onClick = {
            val draft = AgentBook.decompose(book.goal)
            error = draft.errors.firstOrNull()?.message
            draft.valueOrNull()?.let { replace(book.copy(plan = it)) }
        }) { Text(stringResource(R.string.agent_split)) }
        if (book.goal.isNotBlank()) TaskPlanSuggestion(book.goal.take(80), book.goal, "") { replace(book.copy(plan = it)) }
    }
    error?.let { DiagnosticText(it) }
    Text(stringResource(R.string.agent_format), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(book.plan, { if (it.length <= TaskPlan.MAX_DRAFT) replace(book.copy(plan = it)) },
        enabled = editable, label = { Text(stringResource(R.string.agent_plan)) }, modifier = Modifier.fillMaxWidth())
    val steps = remember(book.plan) { book.steps() }
    steps.errors.firstOrNull()?.let { DiagnosticText(it.message) }
    steps.valueOrNull()?.let { ordered ->
        if (ordered.isNotEmpty()) Text(stringResource(R.string.agent_progress, book.results.size, ordered.size))
        for (step in ordered) key(step.slug) {
            val result = book.results[step.slug]
            val active = selection.step == step.slug
            val waiting = step.after - book.results.keys
            FilterChip(active, enabled = book.available(step),
                onClick = { select(selection.copy(step = if (active) null else step.slug)) },
                label = { Text("${step.slug} · ${step.title}") })
            val point = book.checkpoints[step.slug]
            if (point != null) {
                Text(stringResource(R.string.agent_paused, point.progress, point.next))
                if (!active) TextButton(onClick = { select(selection.copy(step = step.slug)) }) {
                    Text(stringResource(R.string.agent_resume))
                }
            }
            if (waiting.isNotEmpty()) Text(stringResource(R.string.agent_wait, waiting.joinToString()))
            if (result != null) {
                Text(result)
                if (step.slug in book.checks) {
                    Text(stringResource(R.string.agent_verified))
                    Text(book.checks.getValue(step.slug), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { complete(step.slug, result) }) { Text(stringResource(R.string.agent_recheck)) }
                }
                TextButton(onClick = { rememberResult(step.title, result) }) { Text(stringResource(R.string.agent_remember)) }
                TextButton(onClick = { change(book.reopen(step.slug)); select(selection.copy(step = null)) }) {
                    Text(stringResource(R.string.agent_reopen))
                }
            } else if (active) {
                TextButton(onClick = { editing = step.slug }) { Text(stringResource(R.string.agent_pause)) }
                if (point != null) TextButton(onClick = { change(book.copy(checkpoints = book.checkpoints - step.slug)) }) {
                    Text(stringResource(R.string.agent_clear))
                }
                val rules = book.checks[step.slug].orEmpty()
                Text(stringResource(R.string.agent_checks_hint), style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(rules, { text ->
                    if (text.length <= AgentChecks.MAX_CHARS) change(book.copy(checks = if (text.isBlank())
                        book.checks - step.slug else book.checks + (step.slug to text)))
                }, label = { Text(stringResource(R.string.agent_checks)) }, modifier = Modifier.fillMaxWidth())
                val proof = drafts[step.slug].orEmpty()
                OutlinedTextField(proof, { if (it.length <= 1000) draft(step.slug, it) }, label = { Text(stringResource(R.string.agent_result)) })
                TextButton(enabled = proof.isNotBlank(), onClick = { complete(step.slug, proof) }) {
                    Text(stringResource(if (rules.isBlank()) R.string.agent_done else R.string.agent_verify_done))
                }
            }
        }
    }
}

@Composable
private fun CheckpointEditor(point: AgentCheckpoint?, close: () -> Unit, apply: (AgentCheckpoint) -> Unit) {
    var progress by remember { mutableStateOf(point?.progress.orEmpty()) }
    var next by remember { mutableStateOf(point?.next.orEmpty()) }
    val draft = AgentCheckpoint(progress.trim(), next.trim())
    AlertDialog(properties = secureBook, onDismissRequest = close,
        title = { Text(stringResource(R.string.agent_pause)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.agent_pause_hint))
                OutlinedTextField(progress, { if (it.length <= 1000) progress = it }, label = { Text(stringResource(R.string.agent_so_far)) })
                OutlinedTextField(next, { if (it.length <= 1000) next = it }, label = { Text(stringResource(R.string.agent_next)) })
            }
        },
        confirmButton = { TextButton(enabled = draft.valid(), onClick = { apply(draft) }) { Text(stringResource(R.string.agent_apply)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(android.R.string.cancel)) } })
}

private data class AgentEdit(val skill: Boolean, val original: String? = null, val name: String = "",
                             val description: String = "", val body: String = "")

@Composable
private fun AgentCardEditor(draft: AgentEdit, book: AgentBook, cancel: () -> Unit, apply: (AgentBook) -> Unit) {
    var name by remember { mutableStateOf(draft.name) }
    var description by remember { mutableStateOf(draft.description) }
    var body by remember { mutableStateOf(draft.body) }
    val id = name.trim()
    val skill = AgentSkill(id, description.trim(), body.trim())
    val duplicate = draft.original == null && (if (draft.skill) id in book.skills else id in book.notes)
    val full = draft.original == null && (if (draft.skill) book.skills.size >= 16 else book.notes.size >= 24)
    val valid = !duplicate && !full && if (draft.skill) skill.valid() else id.length in 1..80 && body.isNotBlank() && body.length <= 4000
    AlertDialog(onDismissRequest = cancel, properties = secureBook,
        title = { Text(stringResource(if (draft.skill) R.string.agent_skills else R.string.agent_memory)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, enabled = draft.original == null, singleLine = true,
                    label = { Text(stringResource(R.string.agent_name)) })
                if (draft.skill) {
                    Text(stringResource(R.string.agent_name_hint))
                    OutlinedTextField(description, { description = it }, singleLine = true,
                        label = { Text(stringResource(R.string.agent_description)) })
                }
                OutlinedTextField(body, { body = it }, minLines = 4, label = {
                    Text(stringResource(if (draft.skill) R.string.agent_instructions else R.string.agent_note))
                })
                if (duplicate) Text(stringResource(R.string.agent_duplicate))
                if (full) Text(stringResource(R.string.agent_full))
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                apply(if (draft.skill) book.copy(skills = book.skills + (id to skill))
                    else book.copy(notes = book.notes + (id to body.trim())))
            }) { Text(stringResource(R.string.agent_apply)) }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(android.R.string.cancel)) } },
    )
}

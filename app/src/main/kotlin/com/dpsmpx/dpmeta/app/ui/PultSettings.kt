package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.chatui.LocalStudioLook
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.app.screens.Stats
import com.dpsmpx.dpmeta.github.GitHub

/** Параметры остаются в композиции: токены и несохранённые формы не попадают в Bundle. */
@Composable
private fun SettingsDetails(title: String, content: @Composable () -> Unit) {
    val simple = LocalStudioLook.current.simple
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var expanded by rememberSaveable(title, simple) { mutableStateOf(!simple) }
    Column(Modifier.fillMaxWidth()) {
        TextButton(onClick = { focus.clearFocus(); expanded = !expanded }) { Text("${if (expanded) "▾" else "▸"} $title") }
        androidx.compose.foundation.layout.Box(if (expanded) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().height(0.dp).clipToBounds().clearAndSetSemantics { }) {
            Column(verticalArrangement = Arrangement.spacedBy(Tokens.gap)) { content() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
// Листается (UX-15): при шрифте 200 % и в альбомной ориентации «Клоны…» не уходят за край.
internal fun Settings(view: PultView, onSync: () -> Unit, onSaveToken: (String) -> Unit, onForget: () -> Unit, onClones: () -> Unit, onZone: (Int) -> Unit = {}, onJournal: () -> Unit = {}, onAsk: () -> Unit = {}, onCommands: () -> Unit = {}, onExport: ((json: Boolean, period: Stats.Period, share: Boolean) -> Unit)? = null, scroll: Boolean = true, onFeed: () -> Unit = {}, onBackground: (Int) -> Unit = {}, onProjects: () -> Unit = {}) = Column(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier, verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
    var token by remember { mutableStateOf("") }
    // Пока токен сохранён — одна строка, поле — по «Заменить» (UX-12): пустое поле при сохранённом токене путало.
    var replacing by rememberSaveable { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }
    Text("GitHub", style = MaterialTheme.typography.titleMedium)
    if (view.hasToken && !replacing) {
        Text("Токен GitHub сохранён под ключом Keystore.")
        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
            TextButton(onClick = { replacing = true }) { Text("Заменить") }
            TextButton(onClick = { forgetting = true }) { Text("Забыть токен…", color = MaterialTheme.colorScheme.error) }
        }
    } else {
        Text("Fine-grained PAT: Contents, Pull requests, Metadata. Для чтения хватит «Read-only»; для действий с PR (комментарий, ревью, «Влить», «Закрыть») — Pull requests и Contents «Read and write». Issues и CI в карточке — по желанию ещё Issues, Checks и Commit statuses «Read-only»; без них карточка пишет «нет прав токена».")
        // Тип «пароль» для клавиатуры: без подсказок и запоминания набранного, а не только точки на экране (UX-12).
        OutlinedTextField(
            value = token, onValueChange = { token = it.trim() }, label = { Text("Токен") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
            Button(onClick = { onSaveToken(token); token = ""; replacing = false }, enabled = token.isNotEmpty()) { Text("Сохранить") }
            if (replacing) TextButton(onClick = { replacing = false; token = "" }) { Text("Отмена") }
        }
    }
    // Необратимое — окном (UX-12, AI:A-4): fine-grained PAT GitHub показывает один раз.
    if (forgetting) {
        AlertDialog(
            onDismissRequest = { forgetting = false },
            title = { Text("Забыть токен GitHub?") },
            text = {
                Text(
                    "Токен удалится с телефона, и пульт перестанет обновляться. На GitHub он останется действующим — " +
                        "отзовите его там. Показать его ещё раз GitHub не сможет: для пульта нужен будет новый.",
                )
            },
            confirmButton = { TextButton(onClick = { forgetting = false; onForget() }) { Text("Забыть", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { forgetting = false }) { Text("Отмена") } },
        )
    }
    Spacer(Modifier.height(Tokens.gap))
    // Полный итог синхронизации — здесь (UX-6): на сводке только снэкбар.
    SettingsDetails("Действия и команды") {
    Text("Действия", style = MaterialTheme.typography.titleMedium)
    Text("Всё, что пульт сделал в репозиториях, и отказы — в журнале.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onJournal) { Text("Журнал действий ▸") }
    Text("Claude", style = MaterialTheme.typography.titleMedium)
    Text("Вопросы о состоянии проектов — моделью по ключу API из «AI». Claude только читает срез; действий из разговора нет.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onAsk) { Text("Спросить Claude ▸") }
    Text("Команды проектов", style = MaterialTheme.typography.titleMedium)
    Text("Проверки и отчёты проектов — в Linux-среде приложения, в клонах. Только команды из списка; своих здесь не набрать.", style = MaterialTheme.typography.bodySmall)
    TextButton(onClick = onCommands) { Text("Команды ▸") }
    }
    SettingsDetails("Уведомления") { NotificationSettings(view.feed, onFeed) }
    Text("Синхронизация", style = MaterialTheme.typography.titleMedium)
    // Постоянная строка последней синхронизации (UX-10); временные итоги — снэкбаром.
    view.state?.let { st -> Text("Последняя: ${Screens.time(st.asOf)} · ${Screens.summary(st).syncHealth}", style = MaterialTheme.typography.bodySmall) }
    Button(onClick = onSync, enabled = view.hasToken && !view.busy) { Text(if (view.busy) "Синхронизация…" else "Обновить") }
    if (view.status.isNotEmpty()) StatusText(view)
    Spacer(Modifier.height(Tokens.gap))
    Text("Клоны репозиториев", style = MaterialTheme.typography.titleMedium)
    Text(
        "Отмеченные репозитории клонируются в приложение: «AI» работает в них (Linux-среда, ~/projects), пульт берёт из них файлы. " +
            view.clones,
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton(onClick = onProjects, enabled = view.hasToken && !view.busy) { Text("Проекты пульта…") }
    TextButton(onClick = onClones, enabled = view.hasToken && !view.busy) { Text("Клоны…") }
    // Выгрузка истории метрик (F-44) — здесь: экрана «Статистика» с графиками больше нет (D-112).
    if (onExport != null) {
      SettingsDetails("История метрик") {
        Text("История метрик", style = MaterialTheme.typography.titleMedium)
        var period by rememberSaveable { mutableStateOf(Stats.Period.MONTH) }
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            Stats.Period.entries.forEachIndexed { i, p ->
                SegmentedButton(selected = period == p, onClick = { period = p }, shape = SegmentedButtonDefaults.itemShape(i, Stats.Period.entries.size)) { Text(p.title, maxLines = 1) }
            }
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
            for ((title, json, share) in listOf(Triple("Сохранить CSV", false, false), Triple("Сохранить JSON", true, false), Triple("Поделиться CSV…", false, true), Triple("Поделиться JSON…", true, true))) {
                TextButton(onClick = { onExport(json, period, share) }) { Text(title) }
            }
        }
    }
      }
    // Пояс показа — один на приложение (ТЗ, §6.3; UX-22): время пульта и «AI» — в нём.
    Text("Время", style = MaterialTheme.typography.titleMedium)
    var zones by remember { mutableStateOf(false) }
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text("Часовой пояс показа", Modifier.weight(1f))
        androidx.compose.foundation.layout.Box {
            TextButton(onClick = { zones = true }) { Text(Screens.zoneName(view.zone) + " ▾") }
            androidx.compose.material3.DropdownMenu(expanded = zones, onDismissRequest = { zones = false }) {
                for (h in -12..14) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text(Screens.zoneName(h * 60)) }, onClick = {
                        zones = false
                        onZone(h * 60)
                    })
                }
            }
        }
    }
    // Фоновое обновление (D-149): интервал и итог последнего запуска; токен — только открытый.
    Text("Фоновое обновление", style = MaterialTheme.typography.titleMedium)
    Text("Пульт обновляется сам, если телефон недавно разблокировали: токен GitHub открыт только после входа.", style = MaterialTheme.typography.bodySmall)
    Row {
        for (m in com.dpsmpx.dpmeta.app.data.BackgroundSync.INTERVALS) {
            androidx.compose.material3.FilterChip(selected = view.backgroundMinutes == m, onClick = { onBackground(m) },
                label = { Text(com.dpsmpx.dpmeta.app.data.BackgroundSync.title(m)) }, modifier = Modifier.padding(end = 4.dp))
        }
    }
    view.backgroundLine?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    SettingsDetails("О программе и лицензии") {
    // «О программе» (UX-23, D-54; F-50): версии, коммит, подпись, лицензии компонентов.
    if (view.about.isNotEmpty()) {
        Text("О программе", style = MaterialTheme.typography.titleMedium)
        Text(view.about, style = MaterialTheme.typography.bodySmall)
        if (view.licenses.isNotEmpty()) {
            var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            TextButton(onClick = { open = !open }) { Text(if (open) "Скрыть лицензии" else "Лицензии компонентов (${view.licenses.size})") }
            if (open) {
                // По разделам документов происхождения — так же, как в docs/PROVENANCE.md (A-12).
                for ((section, rows) in view.licenses.groupBy { it.section }) {
                    Text(section, style = MaterialTheme.typography.labelLarge)
                    for (r in rows) Text("${r.component}${r.version?.let { " $it" }.orEmpty()} — ${r.license.ifEmpty { "лицензия не указана" }}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    }
}

/**
 * Выбор клонов (D-70, UX-11): полноэкранный лист — поиск, «Все» и «Ни
 * одного», строка — флажок (роль для TalkBack, цель 48 dp) с пометкой
 * «склонирован · N МБ»; реестр — сверху. Закрывается только кнопками и
 * жестом «назад», касание мимо — не «Позже». Снятая отметка клон не
 * удаляет: в нём может быть работа ИИ; удалить — отдельно, с вопросом.
 */
@Composable
fun ClonesDialog(prompt: ClonePrompt, onDone: (Set<String>?) -> Unit, onDelete: (String) -> Unit = {}, busy: Boolean = false) {
    var checked by remember(prompt.first, prompt.checked) { mutableStateOf(prompt.checked) }
    var query by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<String?>(null) }
    val shown = prompt.options.filter { query.isBlank() || it.slug.contains(query.trim(), ignoreCase = true) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { onDone(null) },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars).padding(Tokens.gap), verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                Text("Какие репозитории клонировать?", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Клон — полная копия в приложении: «AI» работает в нём, пульт берёт из него файлы без запросов. " +
                        "Первое клонирование — долгое, лучше по Wi-Fi. Неотмеченные пульт читает с GitHub. Выбор меняется в пункте «Ещё».",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(query, { query = it }, label = { Text("Найти репозиторий") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                prompt.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    TextButton(onClick = { checked = checked + shown.filter { !it.gone }.map { it.slug } }) { Text("Все") }
                    TextButton(onClick = { checked = checked - shown.map { it.slug }.toSet() }) { Text("Ни одного") }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(shown, key = { it.slug }) { o ->
                        val on = o.slug in checked
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(value = on, role = Role.Checkbox) { checked = if (on) checked - o.slug else checked + o.slug },
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
                            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                                Text(o.slug, style = MaterialTheme.typography.bodyMedium)
                                val marks = listOfNotNull(
                                    "в пульте".takeIf { o.inProjects },
                                    "закрытый".takeIf { o.private },
                                    o.bytes?.let { "склонирован · " + if (it < 1_048_576) "меньше 1 МБ" else "${it / 1_048_576} МБ" },
                                )
                                Text(
                                    if (o.gone) "нет в списке аккаунта — снимите отметку, если не нужен" else marks.joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            // Удалить — только не отмеченный клон и не при первом входе; с вопросом (D-70: в клоне может быть работа ИИ).
                            // Не во время синхронизации: клон может обновляться прямо сейчас.
                            if (!prompt.first && !on && o.bytes != null) TextButton(enabled = !busy, onClick = { deleting = o.slug }) { Text("Удалить…", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    TextButton(onClick = { onDone(null) }) { Text(if (prompt.first) "Позже" else "Отмена") }
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    Button(onClick = { onDone(checked) }) { Text("Клонировать отмеченные (${checked.size})") }
                }
            }
        }
    }
    deleting?.let { slug ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить клон $slug?") },
            text = { Text("Место на телефоне освободится. Работа ИИ в этом клоне — ветки и незакоммиченное, чего нет на GitHub, — пропадёт. Отметить и склонировать снова можно потом.") },
            confirmButton = { TextButton(onClick = { deleting = null; onDelete(slug) }) { Text("Удалить", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } },
        )
    }
}

/** «Проекты пульта…» над списком GitHub (D-176): есть токен — можно выбрать репозитории. */
@Composable
internal fun ProjectsButton(view: PultView, onProjects: () -> Unit) {
    if (view.hasToken) TextButton(onClick = onProjects, enabled = !view.busy) { Text("Проекты пульта…") }
}

/**
 * «Проекты пульта» (D-176): полноэкранный лист, как выбор клонов (D-70) — поиск, строка —
 * флажок (роль для TalkBack, цель 48 dp); репозиторий не из аккаунта — полем «владелец/имя».
 * Порядок отмеченных — как в списке пульта, новые — в конец.
 */
@Composable
fun ProjectsDialog(prompt: ProjectsPrompt, onDone: (List<String>?) -> Unit) {
    var options by remember(prompt) { mutableStateOf(prompt.options) }
    var checked by remember(prompt) { mutableStateOf(prompt.checked) }
    var query by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var typedError by remember { mutableStateOf<String?>(null) }
    val shown = options.filter { query.isBlank() || it.slug.contains(query.trim(), ignoreCase = true) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = { onDone(null) },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars).padding(Tokens.gap), verticalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                Text("Проекты пульта", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Пульт показывает отмеченные репозитории: PR, ветки, проверки и документы. Рабочие проекты на устройстве видны всегда. " +
                        "Клонировать или нет — отдельный выбор («Клоны…»).",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(query, { query = it }, label = { Text("Найти репозиторий") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    OutlinedTextField(
                        typed, { typed = it; typedError = null }, label = { Text("Другой: владелец/имя") }, singleLine = true,
                        isError = typedError != null, supportingText = typedError?.let { e -> { Text(e) } }, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = {
                        when (val r = com.dpsmpx.dpai.core.git.RepoRef.parse(typed)) {
                            is com.dpsmpx.dpai.core.result.Outcome.Failure -> typedError = "нужно «владелец/имя»"
                            is com.dpsmpx.dpai.core.result.Outcome.Success -> {
                                val slug = r.value.toString()
                                if (options.none { it.slug.equals(slug, ignoreCase = true) }) {
                                    options = options + com.dpsmpx.dpmeta.app.data.PultRepository.CloneOption(slug, inProjects = false, private = false, gone = true)
                                }
                                val known = options.first { it.slug.equals(slug, ignoreCase = true) }.slug
                                if (checked.none { it.equals(known, ignoreCase = true) }) checked = checked + known
                                typed = ""
                            }
                        }
                    }) { Text("Добавить") }
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(shown, key = { it.slug }) { o ->
                        val on = checked.any { it.equals(o.slug, ignoreCase = true) }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(value = on, role = Role.Checkbox) { checked = if (on) checked.filterNot { it.equals(o.slug, ignoreCase = true) } else checked + o.slug },
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
                            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                                Text(o.slug, style = MaterialTheme.typography.bodyMedium)
                                val marks = listOfNotNull("закрытый".takeIf { o.private && !o.gone }, "не из вашего аккаунта".takeIf { o.gone })
                                if (marks.isNotEmpty()) Text(marks.joinToString(" · "), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Tokens.gap)) {
                    TextButton(onClick = { onDone(null) }) { Text(if (prompt.first) "Позже" else "Отмена") }
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                    Button(onClick = { onDone(checked) }) { Text("Сохранить (${checked.size})") }
                }
            }
        }
    }
}

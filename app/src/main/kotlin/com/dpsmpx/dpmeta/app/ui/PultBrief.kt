package com.dpsmpx.dpmeta.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.LinkTaps
import com.dpsmpx.dpmeta.actions.ActionEntry
import com.dpsmpx.dpmeta.app.screens.PullActions
import com.dpsmpx.dpmeta.app.screens.RouteActions

/**
 * Поручение Claude (F-22, F-23; D-07): маршрут, шаблон и его поля → окно «Что
 * уйдёт» с текстом целиком → «Поручить» (уровень 1). Маршруты — из подсистемы «AI»;
 * итог — ссылка на облачную сессию (открыть — касанием, D-75) и строка журнала действий.
 */
@Composable
internal fun BriefScreen(nav: Nav.Brief, loader: Loader, onBack: () -> Unit) {
    var routes by remember(nav) { mutableStateOf<List<RouteActions.Route>?>(null) }
    var briefs by remember(nav) { mutableStateOf<Outcome<List<com.dpsmpx.dpmeta.formats.Brief>>?>(null) }
    var base by remember(nav) { mutableStateOf<Outcome<Pair<com.dpsmpx.dpai.core.git.RepoRef, String>>?>(null) }
    var journal by remember(nav) { mutableStateOf<List<ActionEntry>>(emptyList()) }
    var reloadJournal by remember(nav) { mutableIntStateOf(0) }
    LaunchedEffect(nav) {
        loader.routes { routes = it }
        loader.briefs { briefs = it }
        loader.base(nav.project) { base = it }
    }
    LaunchedEffect(nav, reloadJournal) { loader.journal { r -> journal = r.valueOrNull().orEmpty() } }
    var routeId by rememberSaveable(nav) { mutableStateOf<String?>(null) }
    var briefKey by rememberSaveable(nav) { mutableStateOf(nav.brief) }
    val values = remember(nav) {
        mutableStateMapOf<String, String>().apply {
        }
    }
    var pending by remember { mutableStateOf<Triple<com.dpsmpx.dpmeta.actions.ActionCommand, com.dpsmpx.dpmeta.formats.Brief, String>?>(null) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var link by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val taps = remember { LinkTaps() }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Назад" }) { Text("← Назад") }
        Text("Поручить Claude — ${nav.project}", style = MaterialTheme.typography.titleMedium)
        result?.let { (ok, line) -> Text(line, color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error) }
        link?.let { url -> Button(onClick = { external(context, taps, url) }) { Text("Открыть сессию") } }
        val rs = routes
        val bs = briefs
        val b = base
        when {
            rs == null || bs == null || b == null -> Text("Читаю маршруты и шаблоны…", style = MaterialTheme.typography.bodySmall)
            bs is Outcome.Failure -> Text("Шаблоны не разобраны: " + bs.errors.first().let { "${it.message} (${it.subject})" }, color = MaterialTheme.colorScheme.error)
            b is Outcome.Failure -> Text("Не выйдет: ${b.errors.first().message}", color = MaterialTheme.colorScheme.error)
            rs.none { it.hasToken } -> Text(
                "Маршрутов с токеном нет. Завести маршрут: вкладка «AI» → «Настройки AI» → «Маршруты Claude Code».",
                style = MaterialTheme.typography.bodySmall,
            )
            bs is Outcome.Success && bs.value.isEmpty() -> Text("Шаблонов поручений в сборке нет.", color = MaterialTheme.colorScheme.error)
            bs is Outcome.Success -> {
                val list = bs.value
                val (repo, branch) = (b as Outcome.Success).value
                val route = rs.firstOrNull { it.id == routeId && it.hasToken } ?: RouteActions.pick(rs, nav.project)
                val brief = list.firstOrNull { it.key == briefKey } ?: RouteActions.pickBrief(list, route, nav.brief)
                Text("$repo · основная ветка $branch", style = MaterialTheme.typography.bodySmall)
                Text("Маршрут", fontWeight = FontWeight.SemiBold)
                for (r in rs) {
                    Row(Modifier.fillMaxWidth().toggleable(value = r.id == route?.id, enabled = r.hasToken && !running, role = Role.RadioButton) { routeId = r.id }.padding(vertical = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(if (r.id == route?.id) "● " else "○ ")
                        ProfileName(r.name + listOfNotNull(r.project, if (r.hasToken) null else "нет токена").joinToString(" · ").let { if (it.isEmpty()) "" else " — $it" }, r.color)
                    }
                }
                // F-19: только то, что знает приложение; расход подписки — на claude.ai.
                if (route != null) {
                    val count = RouteActions.firedLastHour(journal, rs, route, com.dpsmpx.dpai.core.clock.Clock.SYSTEM.now())
                    Text(RouteActions.hourLine(count), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { external(context, taps, RouteActions.USAGE_PAGE) }) { Text("Расход подписки — на claude.ai") }
                }
                Text("Поручение", fontWeight = FontWeight.SemiBold)
                for (x in list) {
                    Row(Modifier.fillMaxWidth().toggleable(value = x.key == brief?.key, enabled = !running, role = Role.RadioButton) { briefKey = x.key }.padding(vertical = 4.dp)) {
                        Text((if (x.key == brief?.key) "● " else "○ ") + x.title)
                    }
                }
                if (brief != null) {
                    for (f in brief.fields) {
                        OutlinedTextField(
                            value = values[f.name].orEmpty(), onValueChange = { values[f.name] = it }, label = { Text(f.label) },
                            singleLine = !f.multiline, minLines = if (f.multiline) 3 else 1, enabled = !running, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    val rendered = brief.render(RouteActions.builtIn(nav.project, repo, branch), values.toMap())
                    if (rendered is Outcome.Failure && brief.missing(values.toMap()).isEmpty()) {
                        Text(rendered.errors.first().message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        enabled = rendered is Outcome.Success && route != null && !running,
                        onClick = {
                            val text = (rendered as Outcome.Success).value
                            result = null
                            link = null
                            pending = Triple(RouteActions.command(route!!, nav.project, repo, brief, text), brief, text)
                        },
                    ) { Text("Дальше: что уйдёт") }
                }
            }
        }
        if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    pending?.let { (c, brief, text) ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Что уйдёт") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (line in RouteActions.preview(c, brief)) Text(line, style = MaterialTheme.typography.bodySmall)
                    androidx.compose.foundation.layout.Box(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(text, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    running = true
                    loader.act(PullActions.Request(c, PullActions.Way.SHOWN, text = text)) { r ->
                        running = false
                        when (r) {
                            is Outcome.Success -> {
                                result = true to "Готово: ${r.value.detail}"
                                link = r.value.link
                            }
                            is Outcome.Failure -> {
                                val e = r.errors.first()
                                // F-20: при пределе — подсказка о другом маршруте; сам пульт не переключает.
                                result = false to "Не выполнено: ${e.message}" + RouteActions.limitHint(e.code, routes.orEmpty(), c.params["route_id"])
                            }
                        }
                        reloadJournal++
                    }
                }) { Text("Поручить") }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Отмена") } },
        )
    }
}

package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.ContentHash
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpai.execution.target.TargetPlatform

/** D-229: данные GCC/Clang, без запуска Make и без раскрытия имён за пределами разрешённого дерева. */
internal object CompilerDependencies {
    const val MAX_CHARS = 8 * 1024 * 1024
    private const val MAX_RULES = 20000
    private const val MAX_WORDS = 200000
    data class Rule(val targets: List<String>, val dependencies: List<String>)
    data class Input(val text: String, val hash: ContentHash)

    /** Подмножество depfile компилятора: ': ' / ':' перед концом строки; не произвольный Makefile. */
    fun parse(text: String, cancelled: () -> Boolean = { false }): Outcome<List<Rule>> {
        if (cancelled()) return interrupted()
        if (text.length > MAX_CHARS) return bad("depfile превышает 8 МиБ")
        val rules = ArrayList<Rule>()
        val targets = ArrayList<String>()
        val dependencies = ArrayList<String>()
        val word = StringBuilder()
        var separator = false
        var comment = false
        var beginning = true
        var words = 0
        fun flush(): Outcome.Failure? {
            if (word.isEmpty()) return null
            if (++words > MAX_WORDS) return bad("в depfile больше $MAX_WORDS имён")
            (if (separator) dependencies else targets).add(word.toString())
            word.setLength(0)
            return null
        }
        fun finish(): Outcome.Failure? {
            flush()?.let { return it }
            if (separator || targets.isNotEmpty()) {
                if (!separator || targets.isEmpty()) return bad("ожидается правило компилятора «цель: зависимости»")
                if (rules.size >= MAX_RULES) return bad("в depfile больше $MAX_RULES правил")
                rules.add(Rule(targets.toList(), dependencies.toList()))
            }
            targets.clear(); dependencies.clear()
            separator = false; comment = false; beginning = true
            return null
        }
        var i = if (text.startsWith('\uFEFF')) 1 else 0
        while (i < text.length) {
            if (i % 1024 == 0 && cancelled()) return interrupted()
            val c = text[i]
            val next = text.getOrNull(i + 1)
            if (c == '\\' && (next == '\n' || next == '\r' && text.getOrNull(i + 2) == '\n')) {
                if (!comment) flush()?.let { return it }
                i += if (next == '\r') 3 else 2
                beginning = false
                continue
            }
            if (c == '\n' || c == '\r') {
                finish()?.let { return it }
                i += if (c == '\r' && next == '\n') 2 else 1
                continue
            }
            if (comment) { i += if (c == '\\' && next == '\\') 2 else 1; continue }
            when {
                c == '\t' && beginning -> return bad("рецепты Make в depfile не поддерживаются")
                c == ' ' || c == '\t' -> flush()?.let { return it }
                c == '#' -> { flush()?.let { return it }; comment = true }
                c == '\\' -> {
                    if (next == null) return bad("незавершённое экранирование в depfile")
                    // GCC оставляет обратную косую перед обычной буквой; Windows использует её в путях.
                    if (next in listOf(' ', '\t', '#', ':', '\\', ';', '|', '%')) { word.append(next); i++ }
                    else word.append(c)
                    beginning = false
                }
                c == '$' -> {
                    if (next != '$') return bad("переменные и функции Make в depfile не поддерживаются")
                    word.append('$'); i++; beginning = false
                }
                c == ';' || c == '|' || c == '%' -> return bad("рецепты и специальные зависимости Make не поддерживаются")
                c == ':' && !separator && (next == null || next.isWhitespace() || next == '#') -> {
                    flush()?.let { return it }; separator = true; beginning = false
                }
                c.isISOControl() -> return bad("управляющий символ в depfile")
                else -> { word.append(c); beginning = false }
            }
            if (word.length > 4096) return bad("имя в depfile длиннее 4096 знаков")
            i++
        }
        if (cancelled()) return interrupted()
        finish()?.let { return it }
        if (rules.isEmpty()) return bad("в depfile нет правил компилятора")
        return Outcome.success(rules)
    }

    private data class Graph(val edges: Map<String, Set<String>>, val files: Map<String, Set<String>>,
        val rules: Int, val phony: Int, val excludedTargets: Int, val excludedDependencies: Int)

    private fun graph(text: String, root: String, directory: String, platform: TargetPlatform,
        allowed: (String) -> Boolean, cancelled: () -> Boolean): Outcome<Graph> {
        val parsed = when (val r = parse(text, cancelled)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
        val paths = HashMap<String, String?>()
        fun path(name: String): String? {
            if (paths.containsKey(name)) return paths[name]
            return PlatformReports.relativeSource(root, directory, name, platform, DevelopmentTools::reportPath)?.takeIf(allowed)
                .also { paths[name] = it }
        }
        val edges = linkedMapOf<String, MutableSet<String>>()
        val files = linkedMapOf<String, MutableSet<String>>()
        var operations = 0L
        var phony = 0
        var excludedTargets = 0
        var excludedDependencies = 0
        for (rule in parsed) {
            if (cancelled()) return interrupted()
            if (rule.dependencies.isEmpty()) { phony++; continue }
            val targets = rule.targets.mapNotNull { if (cancelled()) return interrupted(); path(it).also { p -> if (p == null) excludedTargets++ } }.distinct()
            val deps = rule.dependencies.mapNotNull { if (cancelled()) return interrupted(); path(it).also { p -> if (p == null) excludedDependencies++ } }.distinct()
            // Мультицели не должны раздувать одну строку до неограниченного декартова произведения.
            operations += targets.size.toLong() * deps.size
            if (operations > MAX_WORDS) return bad("в depfile больше $MAX_WORDS связей")
            for (target in targets) {
                val set = edges.getOrPut(target) { linkedSetOf() }
                set.addAll(deps)
            }
            for (dep in deps) files.getOrPut(dep) { linkedSetOf() }.addAll(targets)
        }
        return Outcome.success(Graph(edges, files, parsed.size - phony, phony, excludedTargets, excludedDependencies))
    }

    fun report(input: Input, baseline: Input?, root: String, directory: String, platform: TargetPlatform,
        allowed: (String) -> Boolean, cancelled: () -> Boolean): Outcome<JsonObject> {
        if (directory.isBlank() || directory.length > 4096 || directory.any(Char::isISOControl)) return bad("неверный каталог компилятора")
        val current = when (val r = graph(input.text, root, directory, platform, allowed, cancelled)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
        val before = baseline?.let { when (val r = graph(it.text, root, directory, platform, allowed, cancelled)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value } }
        fun changes(from: Graph, to: Graph): Outcome<Pair<Int, JsonArray>> {
            var count = 0
            val items = ArrayList<JsonObject>()
            for ((target, deps) in from.edges) {
                if (cancelled()) return interrupted()
                for (dep in deps) if (dep !in to.edges[target].orEmpty()) {
                    count++
                    if (items.size < 20) items.add(JsonObject.of("target" to json(target), "dependency" to json(dep)))
                }
            }
            return Outcome.success(count to JsonArray(items))
        }
        val added = before?.let { when (val r = changes(current, it)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value } }
        val removed = before?.let { when (val r = changes(it, current)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value } }
        val addedFiles = before?.let { current.files.keys - it.files.keys }
        val removedFiles = before?.let { it.files.keys - current.files.keys }
        val rules = current.edges.entries.take(12).map { (target, deps) ->
            JsonObject.of("target" to json(target), "count" to json(deps.size), "dependencies" to ProjectSurvey.strings(deps.take(8)))
        }
        return Outcome.success(JsonObject.of(
            "basis" to json("COMPILER_DEPFILE"), "inputHash" to json(input.hash.toString()),
            "baselineInputHash" to (baseline?.let { json(it.hash.toString()) } ?: JsonNull),
            "compileRules" to json(current.rules), "phonyRules" to json(current.phony), "targets" to json(current.edges.size),
            "files" to json(current.files.size), "dependencies" to json(current.edges.values.sumOf { it.size }),
            "excludedTargetReferences" to json(current.excludedTargets), "excludedDependencyReferences" to json(current.excludedDependencies),
            "items" to JsonArray(current.files.entries.take(40).map { (path, targets) -> JsonObject.of("path" to json(path), "targets" to json(targets.size)) }),
            "sampleRules" to JsonArray(rules),
            "addedEdges" to (added?.first?.let(::json) ?: JsonNull), "removedEdges" to (removed?.first?.let(::json) ?: JsonNull),
            "added" to (added?.second ?: JsonNull), "removed" to (removed?.second ?: JsonNull),
            "addedFiles" to (addedFiles?.size?.let(::json) ?: JsonNull), "removedFiles" to (removedFiles?.size?.let(::json) ?: JsonNull),
            "addedDependencies" to (addedFiles?.let { ProjectSurvey.strings(it.take(40)) } ?: JsonNull),
            "removedDependencies" to (removedFiles?.let { ProjectSurvey.strings(it.take(40)) } ?: JsonNull),
            "scopeComplete" to json(current.excludedTargets == 0 && current.excludedDependencies == 0 &&
                (before?.excludedTargets ?: 0) == 0 && (before?.excludedDependencies ?: 0) == 0),
            "truncated" to json(current.files.size > 40 || current.edges.size > 12 || current.edges.values.any { it.size > 8 } ||
                (added?.first ?: 0) > 20 || (removed?.first ?: 0) > 20 ||
                (addedFiles?.size ?: 0) > 40 || (removedFiles?.size ?: 0) > 40),
            "freshnessVerified" to json(false), "directIncludeGraph" to json(false),
            "note" to json("Зависимости целей из выбранного depfile, в системе координат указанного каталога компилятора. " +
                "Вне области доступа — только счётчики. Прямой граф include, свежесть, системные заголовки и успешность сборки не подтверждены."),
        ))
    }

    private fun bad(message: String): Outcome.Failure = Outcome.failure(DiagCode.VALUE_INVALID, message)
    private fun interrupted(): Outcome.Failure = Outcome.failure(DiagCode.CANCELLED_BY_USER, "анализ зависимостей отменён")
}

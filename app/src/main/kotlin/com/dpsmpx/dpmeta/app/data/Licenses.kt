package com.dpsmpx.dpmeta.app.data

/**
 * Лицензии компонентов для «О программе» (F-50, A-12): строки таблиц `docs/PROVENANCE.md`
 * и `dpai/docs/PROVENANCE.md`, которые сборка кладёт в APK как есть, — поэтому экран
 * совпадает с документом. Берутся таблицы с колонкой «Лицензия», кроме таблиц идей:
 * первая колонка — компонент, «Версия» — если есть. Без Android: проверяется на JVM.
 */
object Licenses {
    data class Row(val section: String, val component: String, val version: String?, val license: String)

    data class Report(val rows: List<Row>, val warnings: List<String>, val repository: String?)

    /** Список для этой сборки: документы происхождения плюс реальный разрешённый runtime-граф. */
    fun load(read: (String) -> String?): Report {
        val rows = mutableListOf<Row>()
        val warnings = mutableListOf<String>()
        var repository: String? = null
        for ((path, name) in listOf("about/PROVENANCE.md" to "DP_IDE", "about/PROVENANCE-ai.md" to "AI",
            "about/THIRD_PARTY.md" to "Third-party notices")) {
            val document = read(path)
            val parsed = document?.let { parse(name, it) }.orEmpty()
            if (parsed.isEmpty() || parsed.any { it.license.isBlank() }) warnings += path
            if (path == "about/THIRD_PARTY.md") {
                repository = document?.lineSequence()?.singleOrNull { it.startsWith("Repository: ") }
                    ?.removePrefix("Repository: ")?.trim()?.takeIf {
                        it.matches(Regex("https://github\\.com/[A-Za-z0-9_-]+/[A-Za-z0-9_.-]+")) && !it.endsWith("/..") && !it.endsWith("/.")
                    }
                if (repository == null && path !in warnings) warnings += path
            }
            rows += parsed
        }
        val graph = read("about/runtime-components.txt")
        if (graph.isNullOrBlank()) warnings += "about/runtime-components.txt"
        else for (coordinate in graph.lineSequence().filter { it.isNotBlank() }.distinct()) {
            val fields = coordinate.split(':')
            if (fields.size != 3 || fields.any { it.isBlank() }) {
                warnings += coordinate
                continue
            }
            val key = "${fields[0]}:${fields[1]}"
            val license = runtimeLicense(fields[0], fields[1])
            if (license == null) warnings += coordinate
            rows += Row("Gradle runtime graph", key, fields[2], license.orEmpty())
        }
        return Report(rows.distinct(), warnings.distinct(), repository)
    }

    /** Проверенные семейства/компоненты; неизвестная зависимость не получает вымышленную лицензию. */
    internal fun runtimeLicense(group: String, module: String): String? = when {
        group.startsWith("androidx.") || group == "org.jetbrains.kotlin" ||
            group == "org.jetbrains.kotlinx" || group == "com.android.tools.build" && module == "apksig" -> "Apache-2.0"
        group == "org.jetbrains" && module == "annotations" -> "Apache-2.0"
        group == "io.github.rosemoe" && module in setOf("editor", "language-textmate") -> "LGPL-2.1-or-later"
        group == "org.eclipse.jgit" -> "EDL-1.0"
        group == "com.github.mwiede" && module == "jsch" -> "BSD-3-Clause, ISC"
        group == "com.google.re2j" -> "BSD-3-Clause"
        group == "com.googlecode.javaewah" -> "Apache-2.0"
        group == "org.slf4j" && module == "slf4j-api" -> "MIT"
        group == "com.alphacephei" && module == "vosk-android" -> "Apache-2.0"
        group == "net.java.dev.jna" && module == "jna" -> "Apache-2.0 OR LGPL-2.1-or-later"
        group == "org.jruby.joni" || group == "org.jruby.jcodings" -> "MIT"
        group == "com.google.code.gson" || group == "org.snakeyaml" -> "Apache-2.0"
        group == "org.eclipse.jdt" && module == "org.eclipse.jdt.annotation" -> "EPL-2.0"
        group == "com.google.guava" || group == "com.google.errorprone" -> "Apache-2.0"
        group == "org.jspecify" -> "Apache-2.0"
        group == "org.checkerframework" -> "MIT"
        else -> null
    }

    /** Разобрать markdown [text] документа; [source] — подпись документа перед разделом. */
    fun parse(source: String, text: String): List<Row> {
        val out = ArrayList<Row>()
        var section = source
        var header: List<String>? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("#")) { section = "$source · ${line.trimStart('#').trim()}"; header = null; continue }
            if (!line.startsWith("|")) { header = null; continue }
            val cells = cells(line)
            if (header == null) {
                header = cells.takeIf { c -> c.any { it.startsWith("Лицензия") } && c.firstOrNull() != "Идея" } ?: emptyList()
                continue
            }
            if (header.isEmpty() || cells.all { it.matches(Regex("^:?-{3,}:?$")) }) continue
            val license = header.indexOfFirst { it.startsWith("Лицензия") }
            val version = header.indexOf("Версия")
            val component = cells.getOrNull(0)?.let(::plain).orEmpty()
            val l = cells.getOrNull(license)?.let(::plain).orEmpty()
            if (component.isNotEmpty()) out += Row(section, component, cells.getOrNull(version)?.let(::plain)?.takeIf { version >= 0 && it.isNotEmpty() }, l)
        }
        return out
    }

    private fun cells(line: String): List<String> = line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    /** Текст ячейки без разметки: `код`, **жирный**, ссылки [текст](адрес). */
    private fun plain(cell: String): String = cell.replace(Regex("\\[([^]]*)]\\([^)]*\\)"), "$1").replace("`", "").replace("**", "").trim()
}

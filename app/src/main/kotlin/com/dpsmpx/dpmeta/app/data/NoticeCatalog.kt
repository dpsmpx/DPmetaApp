package com.dpsmpx.dpmeta.app.data

/** Только известные локальные assets; переходы по каталогам не принимаются. */
object NoticeCatalog {
    data class Entry(val path: String, val title: String)

    private val bundled = listOf(
        "about/THIRD_PARTY.md", "about/PROVENANCE.md", "about/PROVENANCE-ai.md",
        "editor/NOTICES.txt", "editor/SORA-LICENSE.txt", "editor/EPL-2.0.txt",
        "linux/NOTICE.txt", "linux/GPL-2.0.txt", "voice/licenses/NOTICE.txt",
        "voice/licenses/APACHE-2.0.txt", "licenses/re2j-1.8.txt",
    )

    fun entries(upstream: List<String>, index: String?): List<Entry> {
        val known = bundled.map { Entry(it, it) } + upstream.distinct().sorted()
            .filter { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*\\.txt")) }
            .map { Entry("licenses/upstream/$it", it) }
        val generated = index.orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.split('\t', limit = 2)
            if (parts.size != 2 || !parts[0].matches(Regex("[a-f0-9]{64}\\.txt")) || parts[1].isBlank()) null
            else parts[0] to parts[1]
        }.groupBy({ it.first }, { it.second })
            .map { (file, origins) -> Entry("about/notices/$file", origins.distinct().sorted().joinToString("\n")) }
        return known + generated.sortedBy { it.title }
    }
}

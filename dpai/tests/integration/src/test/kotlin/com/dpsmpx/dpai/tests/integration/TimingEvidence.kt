package com.dpsmpx.dpai.tests.integration

/** Чистая обработка уже собранных измерений, вне измеряемого интервала. */
internal object TimingEvidence {
    data class Tick(
        val totalNs: Long, val journalNs: Long, val writes: Int, val launches: Int,
        val offsetNs: Long, val longestWriteNs: Long, val cpuNs: Long?,
    ) {
        val totalMs: Double get() = totalNs / 1e6
        val journalMs: Double get() = journalNs / 1e6
        val outsideMs: Double get() = (totalNs - journalNs).coerceAtLeast(0L) / 1e6
    }

    /** Время CPU включает работу в appendDurably. Эти столбцы нельзя складывать. */
    fun ticksTsv(ticks: List<Tick>): String = buildString {
        appendLine("tick\toffset_ns\ttotal_ns\tjournal_ns\tlongest_write_ns\tcpu_ns\twrites\tlaunches")
        ticks.forEachIndexed { index, t ->
            appendLine(listOf(index + 1, t.offsetNs, t.totalNs, t.journalNs, t.longestWriteNs,
                t.cpuNs ?: "", t.writes, t.launches).joinToString("\t"))
        }
    }

    private fun rank(values: List<Double>): List<Int> =
        values.indices.sortedWith(compareBy<Int> { values[it] }.thenBy { it })

    internal fun p99Index(values: List<Double>): Int {
        require(values.isNotEmpty())
        return rank(values)[((values.size - 1) * 0.99).toInt()]
    }

    fun p99(values: List<Double>): Double = values[p99Index(values)]

    private fun select(series: List<Pair<String, List<Double>>>, exactP99: Set<String>): Map<Int, List<String>> {
        require(series.isNotEmpty())
        val size = series.first().second.size
        require(series.all { it.second.size == size })
        if (size == 0) return emptyMap()
        val out = linkedMapOf<Int, MutableList<String>>()
        for ((label, values) in series) {
            val order = rank(values)
            for (index in order.takeLast(5).asReversed()) out.getOrPut(index) { mutableListOf() }.add(label)
            if (label in exactP99) {
                val index = order[((size - 1) * 0.99).toInt()]
                out.getOrPut(index) { mutableListOf() }.add("$label-p99")
            }
        }
        return out
    }

    fun selectPairs(total: List<Double>, os: List<Double>, excess: List<Double>, outside: List<Double>): Map<Int, List<String>> =
        select(listOf("write" to total, "os" to os, "delta" to excess, "outside" to outside), setOf("write", "os"))

    fun selectTicks(ticks: List<Tick>): Map<Int, List<String>> =
        select(listOf("total" to ticks.map { it.totalMs }, "journal" to ticks.map { it.journalMs },
            "outside" to ticks.map { it.outsideMs }), emptySet())
}

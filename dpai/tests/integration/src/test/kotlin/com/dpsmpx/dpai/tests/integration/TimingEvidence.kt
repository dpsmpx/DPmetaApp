package com.dpsmpx.dpai.tests.integration

/** Чистая обработка уже собранных измерений, вне измеряемого интервала. */
internal object TimingEvidence {
    data class Tick(val totalMs: Double, val journalMs: Double, val writes: Int, val launches: Int) {
        val outsideMs: Double get() = (totalMs - journalMs).coerceAtLeast(0.0)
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

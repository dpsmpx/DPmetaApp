package com.dpsmpx.dpai.providers

/** Завершённый запрос учитывается один раз, даже если исполнитель затем отменит ход. */
internal class ToolRoundUsage(
    private val onToolRoundUsage: ((Long?, Long?) -> Unit)?,
    private val onRequestUsage: ((ChatUsage) -> Unit)?,
) {
    private var input: Long? = 0
    private var output: Long? = 0
    private var cacheRead: Long? = 0
    private var cacheWrite: Long? = 0

    fun record(round: ChatUsage) {
        val sent = round.input.orNull()
        val received = round.output.orNull()
        input = add(input, sent)
        output = add(output, received)
        // Вход уже включает кеш. Его компоненты нужны отдельно для журнала расхода.
        cacheRead = add(cacheRead, round.cacheRead)
        cacheWrite = add(cacheWrite, round.cacheWrite)
        onToolRoundUsage?.invoke(sent, received)
        onRequestUsage?.invoke(round)
    }

    fun total(): ChatUsage = ChatUsage.of(input, output, cacheRead, cacheWrite)

    /** Пропуск или переполнение исключают точный итог только для этого счётчика. */
    private fun add(sum: Long?, value: Long?): Long? =
        if (sum == null || value == null || value !in 0L..(Long.MAX_VALUE - sum)) null else sum + value
}

package com.dpsmpx.dpai.accounts

/** Порядок перехода исполнителей D-100: следующий по кругу, пока не вернулись к исходному. */
object ExecutorHandover {
    fun <T> after(order: List<T>, current: T): List<T> {
        val index = order.indexOf(current)
        if (index < 0) return emptyList()
        return order.drop(index + 1) + order.take(index)
    }
}

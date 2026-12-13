package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.ids.TaskId
import java.util.concurrent.ConcurrentHashMap

/** Один писатель контура, параллельное чтение с экрана. Публикуем весь снимок одной заменой. */
internal class QueueSnapshots {
    private data class Entry(
        val lastKnown: List<QueuedMessage>?,
        val failure: String? = null,
        val recovery: QueueRecoveryReview? = null,
    )

    private val entries = ConcurrentHashMap<TaskId, Entry>()

    fun publish(task: TaskId, messages: List<QueuedMessage>) {
        entries[task] = Entry(messages)
    }

    /** Сохраняем базу для сверки с диском, но не разрешаем её доставку. Повторный отказ не дублирует диагностику. */
    fun block(task: TaskId, message: String, review: QueueRecoveryReview?): Boolean {
        val prior = entries[task]
        entries[task] = Entry(prior?.lastKnown, message, review)
        return prior?.failure != message
    }

    fun cached(task: TaskId): List<QueuedMessage>? = entries[task]?.lastKnown
    fun visible(task: TaskId): List<QueuedMessage> = entries[task]?.takeIf { it.failure == null }?.lastKnown.orEmpty()
    fun unavailable(task: TaskId): Boolean = entries[task]?.failure != null
    fun recovery(task: TaskId): QueueRecoveryReview? = entries[task]?.recovery
    fun readyTasks(): List<TaskId> = entries.keys.filter { visible(it).isNotEmpty() }.sortedBy { it.value }
}

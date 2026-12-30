package com.dpsmpx.dpai.core.state

import java.util.Collections

/**
 * События проекции добавляют записи или меняют поля без удаления и перестановки.
 * На пачку копируем один список ссылок. Индекс позиций копируется только при
 * добавлении ключа. До успешного конца свёртки обе копии остаются локальными.
 * Если [reduce] возвращает null, событие пропускается.
 */
fun <K : Any, V : Any, E> Map<K, V>.updateRecords(
    events: List<E>, keyOf: (E) -> K, reduce: (V?, E) -> V?,
): Map<K, V> {
    if (events.isEmpty()) return this
    val previous = this as? RecordSnapshot<K, V>
    val rows = previous?.copyRows() ?: ArrayList<V>(size)
    var changed: MutableMap<K, Int>? = null
    if (previous == null) {
        changed = LinkedHashMap()
        for ((key, value) in this) {
            changed[key] = rows.size
            rows.add(value)
        }
    }
    val positions = previous?.positions.orEmpty()
    for (event in events) {
        val key = keyOf(event)
        val index = (changed ?: positions)[key]
        val next = reduce(index?.let(rows::get), event) ?: continue
        if (index == null) {
            if (changed == null) changed = LinkedHashMap(positions)
            changed[key] = rows.size
            rows.add(next)
        } else {
            rows[index] = next
        }
    }
    return RecordSnapshot(changed?.let { Collections.unmodifiableMap(it) } ?: positions, rows)
}

/** Обычный Map для читателей, кодеков снимков и сравнения с восстановленным состоянием. */
private class RecordSnapshot<K : Any, V : Any>(
    val positions: Map<K, Int>,
    private val rows: ArrayList<V>,
) : AbstractMap<K, V>() {
    fun copyRows() = ArrayList(rows)
    override val values: List<V> = Collections.unmodifiableList(rows)
    override val size: Int get() = values.size
    override val keys: Set<K> get() = positions.keys
    override fun containsKey(key: K): Boolean = positions.containsKey(key)
    override fun get(key: K): V? = positions[key]?.let(values::get)

    override val entries: Set<Map.Entry<K, V>> = object : AbstractSet<Map.Entry<K, V>>() {
        override val size: Int get() = positions.size
        override fun iterator(): Iterator<Map.Entry<K, V>> = object : Iterator<Map.Entry<K, V>> {
            private val source = positions.entries.iterator()
            override fun hasNext() = source.hasNext()
            override fun next(): Map.Entry<K, V> {
                val (key, index) = source.next()
                return RecordEntry(key, values[index])
            }
        }
    }
}

/** Равенство и хеш по контракту Map.Entry, в том числе с записями других реализаций. */
private class RecordEntry<K : Any, V : Any>(override val key: K, override val value: V) : Map.Entry<K, V> {
    override fun equals(other: Any?) = other is Map.Entry<*, *> && key == other.key && value == other.value
    override fun hashCode() = key.hashCode() xor value.hashCode()
    override fun toString() = "$key=$value"
}

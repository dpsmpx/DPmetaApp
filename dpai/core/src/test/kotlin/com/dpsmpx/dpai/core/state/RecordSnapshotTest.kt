package com.dpsmpx.dpai.core.state

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RecordSnapshotTest {
    private data class Change(val id: Int, val value: Int?)
    private fun Map<Int, Int>.apply(events: List<Change>) =
        updateRecords(events, Change::id) { old, event -> event.value?.plus(old ?: 0) }

    @Test fun orderedSnapshotsMatchLinkedMapEvenWithMissingAndRepeatedKeys() {
        val random = Random(260)
        val expected = linkedMapOf(5 to 40, 0 to 20)
        var snapshot: Map<Int, Int> = expected.toMap()
        repeat(150) {
            val before = snapshot
            val saved = expected.toMap()
            val changes = List(random.nextInt(16)) {
                Change(random.nextInt(80), random.nextInt(20).takeIf { it > 2 })
            }
            snapshot = before.apply(changes)
            for (event in changes) event.value?.let { expected[event.id] = (expected[event.id] ?: 0) + it }
            assertEquals(saved, before)
            assertEquals(saved.toList(), before.toList())
            assertEquals(expected, snapshot)
            assertEquals(snapshot, expected)
            assertEquals(expected.hashCode(), snapshot.hashCode())
            assertEquals(expected.keys.toList(), snapshot.keys.toList())
            assertEquals(expected.values.toList(), snapshot.values.toList())
            assertEquals(expected.toList(), snapshot.toList())
            assertEquals(expected.entries, snapshot.entries)
            assertFalse(snapshot.containsKey(-1))
        }
    }

    @Test fun updatesShareKeysOnlyUntilInsertionAndFailuresNeverPublish() {
        val first = emptyMap<Int, Int>().apply(listOf(Change(4, 7), Change(1, 8)))
        val second = first.apply(listOf(Change(4, 1), Change(2, null)))
        assertSame(first, first.apply(emptyList()))
        assertSame(first.keys, second.keys)
        assertEquals(7, first[4])
        assertEquals(8, second[4])
        assertFailsWith<IllegalStateException> {
            second.updateRecords(listOf(4, 2, 1), { it }) { _, key -> if (key == 1) error("отказ") else 9 }
        }
        assertEquals(listOf(4 to 8, 1 to 8), second.toList())
        val third = second.apply(listOf(Change(3, 5), Change(3, 1)))
        assertEquals(listOf(4, 1, 3), third.keys.toList())
        assertEquals(6, third[3])
        assertFalse(3 in second)
        assertTrue(runCatching { (first.keys as MutableSet).clear() }.isFailure)
        assertTrue(runCatching { (second.values as MutableCollection).clear() }.isFailure)
        assertTrue(runCatching { (third.entries.first() as MutableMap.MutableEntry).setValue(55) }.isFailure)
        assertEquals(listOf(4 to 8, 1 to 8, 3 to 6), third.toList())
    }
}

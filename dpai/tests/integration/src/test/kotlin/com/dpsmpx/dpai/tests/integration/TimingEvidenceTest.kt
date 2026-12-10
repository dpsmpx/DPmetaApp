package com.dpsmpx.dpai.tests.integration

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TimingEvidenceTest {
    @Test
    fun p99UsesTheSameRankAsPerformanceGate() {
        val values = (0 until 300).reversed().map { it.toDouble() }
        assertEquals(296.0, TimingEvidence.p99(values))
        assertEquals(3, TimingEvidence.p99Index(values))
        assertEquals(7.0, TimingEvidence.p99(listOf(7.0)))
    }

    @Test
    fun pairSelectionKeepsOriginalIndicesAndAllReasons() {
        val total = List(30) { if (it == 2) 100.0 else it.toDouble() }
        val os = List(30) { if (it == 1) 200.0 else 0.0 }
        val delta = total.zip(os) { a, b -> a - b }
        val outside = List(30) { if (it == 0) 300.0 else 0.0 }
        val selected = TimingEvidence.selectPairs(total, os, delta, outside)
        assertTrue("write" in selected.getValue(2))
        assertTrue("delta" in selected.getValue(2))
        assertTrue("os" in selected.getValue(1))
        assertTrue("outside" in selected.getValue(0))
        assertTrue("write-p99" in selected.getValue(TimingEvidence.p99Index(total)))
        assertTrue("os-p99" in selected.getValue(TimingEvidence.p99Index(os)))
        assertTrue(selected.size <= 22)
    }

    @Test
    fun negativePairedDifferencesAreNotClamped() {
        val total = listOf(1.0, 3.0)
        val os = listOf(10.0, 4.0)
        val delta = total.zip(os) { a, b -> a - b }
        assertEquals(-9.0, TimingEvidence.p99(delta))
        assertTrue("delta" in TimingEvidence.selectPairs(total, os, delta, total).getValue(1))
    }

    @Test
    fun smallAndEmptySeriesAreSafeAndMismatchIsRejected() {
        assertEquals(emptyMap(), TimingEvidence.selectPairs(emptyList(), emptyList(), emptyList(), emptyList()))
        val one = listOf(1.0)
        assertEquals(setOf(0), TimingEvidence.selectPairs(one, one, one, one).keys)
        assertFailsWith<IllegalArgumentException> { TimingEvidence.selectPairs(one, emptyList(), one, one) }
        assertFailsWith<IllegalArgumentException> { TimingEvidence.p99(emptyList()) }
    }

    @Test
    fun slowJournalAndSlowOutsideTicksRemainDistinct() {
        val ticks = List(20) { i ->
            when (i) {
                2 -> TimingEvidence.Tick(80.0, 75.0, 20, 1)
                4 -> TimingEvidence.Tick(70.0, 1.0, 1, 3)
                else -> TimingEvidence.Tick(2.0, 1.0, 1, 0)
            }
        }
        val selected = TimingEvidence.selectTicks(ticks)
        assertTrue("journal" in selected.getValue(2))
        assertTrue("outside" in selected.getValue(4))
        assertEquals(69.0, ticks[4].outsideMs)
        assertEquals(0.0, TimingEvidence.Tick(1.0, 2.0, 0, 0).outsideMs)
        assertEquals(emptyMap(), TimingEvidence.selectTicks(emptyList()))
    }
}

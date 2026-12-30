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
    fun reportKeepsEveryTickInOrderAndDistinguishesUnavailableCpuFromZero() {
        val ticks = listOf(
            TimingEvidence.Tick(1001, 200, 3, 5, 0, 130, 0),
            TimingEvidence.Tick(900, 0, 0, 0, 1050, 0, null),
        )
        assertEquals(listOf(
            "tick\toffset_ns\ttotal_ns\tjournal_ns\tlongest_write_ns\tcpu_ns\twrites\tlaunches",
            "1\t0\t1001\t200\t130\t0\t3\t5",
            "2\t1050\t900\t0\t0\t\t0\t0",
        ), TimingEvidence.ticksTsv(ticks).trimEnd().lines())
    }

    @Test
    fun slowJournalAndSlowOutsideTicksRemainDistinct() {
        val ticks = List(20) { i ->
            when (i) {
                2 -> TimingEvidence.Tick(80_000_000, 75_000_000, 20, 1, 0, 75_000_000, null)
                4 -> TimingEvidence.Tick(70_000_000, 1_000_000, 1, 3, 0, 1_000_000, null)
                else -> TimingEvidence.Tick(2_000_000, 1_000_000, 1, 0, 0, 1_000_000, null)
            }
        }
        val selected = TimingEvidence.selectTicks(ticks)
        assertTrue("journal" in selected.getValue(2))
        assertTrue("outside" in selected.getValue(4))
        assertEquals(69.0, ticks[4].outsideMs)
        assertEquals(0.0, TimingEvidence.Tick(1_000_000, 2_000_000, 0, 0, 0, 2_000_000, null).outsideMs)
        assertEquals(emptyMap(), TimingEvidence.selectTicks(emptyList()))
    }
}

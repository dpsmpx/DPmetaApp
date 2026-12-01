package com.dpsmpx.dpai.tasks

import com.dpsmpx.dpai.core.measure.Measure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TaskFactsDraftTest {
    @Test fun unknownRemainsUnknownAndManualValuesAreEstimates() {
        val base = TaskFacts(files = Measure.observed(3), modules = Measure.estimated(1))
        val next = TaskFactsDraft(changedLines = 90, dependencies = 0, securitySensitive = false).applyTo(base)
        assertEquals(base.files, next.files)
        assertEquals(base.modules, next.modules)
        assertEquals(Measure.estimated(90), next.changedLines)
        assertEquals(Measure.estimated(0), next.dependencies)
        assertEquals(Measure.estimated(false), next.securitySensitive)
        assertIs<Measure.Unknown>(next.irreversible)
        assertTrue(TaskDifficultyClassifier.assess(next).confirmation)
    }

    @Test fun newEstimatesCannotReduceKnownRisksOrCounts() {
        val base = TaskFacts(changedLines = Measure.observed(1500), dependencies = Measure.estimated(4),
            securitySensitive = Measure.observed(true), checksAvailable = Measure.observed(false),
            specificationComplete = Measure.estimated(false), regressionRisk = Measure.estimated(true))
        val next = TaskFactsDraft(changedLines = 1, dependencies = 0, securitySensitive = false,
            checksAvailable = true, specificationComplete = true, regressionRisk = false).applyTo(base)
        assertEquals(base, next)
        assertEquals(TaskDifficulty.CRITICAL, TaskDifficultyClassifier.assess(next).difficulty)
    }

    @Test fun manualRiskAndExplicitMinimumArePreserved() {
        val base = TaskFacts(securitySensitive = Measure.observed(false))
        val next = TaskFactsDraft(securitySensitive = true).applyTo(base)
        assertEquals(Measure.estimated(true), next.securitySensitive)
        assertEquals(TaskDifficulty.CRITICAL, TaskDifficultyClassifier.assess(next).difficulty)
        assertEquals(TaskDifficulty.CRITICAL,
            TaskDifficultyClassifier.assess(TaskFactsDraft().applyTo(base), TaskDifficulty.CRITICAL).difficulty)
    }

    @Test fun negativeEstimatesAreRejected() {
        assertFailsWith<IllegalArgumentException> { TaskFactsDraft(changedLines = -1) }
        assertFailsWith<IllegalArgumentException> { TaskFactsDraft(dependencies = -1) }
    }
}

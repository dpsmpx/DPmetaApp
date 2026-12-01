package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.files.LocalTree
import com.dpsmpx.dpai.tasks.TaskDifficulty
import java.nio.file.Path
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class ProjectTaskFactsTest {
    @TempDir lateinit var dir: Path
    private val tree get() = LocalTree(dir)
    private fun file(path: String) {
        val f = dir.resolve(path).toFile()
        f.parentFile.mkdirs()
        f.writeText("synthetic")
    }

    @Test fun declaredPathsAreNotWholeRepositoryAndOnlyMetadataIsRead() {
        file("a/build.gradle.kts")
        file("a/src/A.kt")
        file("b/build.gradle.kts")
        file("b/src/B.kt")
        file("b/src/C.kt")
        val readOnly = object : FileTree by tree {
            override fun read(path: String, maxBytes: Long): Outcome<ByteArray> = error("no source read")
        }
        val e = ProjectTaskFacts.estimate(readOnly, setOf("a/src/A.kt", "b/src/B.kt")).valueOrNull()!!
        assertEquals(Measure.estimated(2), e.facts.files)
        assertEquals(Measure.estimated(2), e.facts.modules)
        assertIs<Measure.Unknown>(e.facts.changedLines)
        assertIs<Measure.Unknown>(e.facts.dependencies)
        assertIs<Measure.Unknown>(e.facts.securitySensitive)
        assertTrue(e.assessment.confirmation)
    }

    @Test fun incompleteOrUnmatchedScopeDoesNotBecomeZero() {
        file("src/A.kt")
        val e = ProjectTaskFacts.estimate(tree, setOf("src/A.kt", "src/New.kt")).valueOrNull()!!
        assertEquals(1, e.visibleMatches)
        assertIs<Measure.Unknown>(e.facts.files)
        assertIs<Measure.Unknown>(e.facts.modules)
        assertTrue(e.incomplete)
        val empty = ProjectTaskFacts.estimate(tree, emptySet(), TaskDifficulty.CRITICAL).valueOrNull()!!
        assertIs<Measure.Unknown>(empty.facts.files)
        assertEquals(TaskDifficulty.CRITICAL, empty.assessment.difficulty)
        assertTrue(empty.assessment.independentAudit)
    }

    @Test fun hiddenAndInvalidPathsAreRejectedBeforeAccess() {
        val forbidden = object : FileTree by tree {
            override fun list(dir: String) = error("must not scan")
        }
        for (path in listOf(".env", "../outside", "/absolute", "build/generated.kt")) {
            assertIs<Outcome.Failure>(ProjectTaskFacts.estimate(forbidden, setOf(path)))
        }
    }

    @Test fun cancellationAndDeadlineStopTheScan() {
        file("src/A.kt")
        val clock = ManualClock()
        val slow = object : FileTree by tree {
            override fun list(dir: String) = tree.list(dir).also { clock.advance(61.seconds) }
        }
        val result = ProjectTaskFacts.estimate(slow, setOf("src/A.kt"), clock = clock)
        assertEquals(DiagCode.CANCELLED_BY_USER, result.errors.single().code)
        assertIs<Outcome.Failure>(ProjectTaskFacts.estimate(tree, setOf("src/A.kt"), cancelled = { true }))
    }
}

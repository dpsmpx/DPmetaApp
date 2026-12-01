package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.tasks.DifficultyAssessment
import com.dpsmpx.dpai.tasks.TaskClass
import com.dpsmpx.dpai.tasks.TaskDifficulty
import com.dpsmpx.dpai.tasks.TaskDifficultyClassifier
import com.dpsmpx.dpai.tasks.TaskFacts

/** Снимок для предварительной оценки, не доказательство объёма будущих правок. */
data class ProjectTaskEstimate(
    val facts: TaskFacts,
    val assessment: DifficultyAssessment,
    val declaredPaths: Int,
    val visibleMatches: Int,
    val metadataHash: String?,
    val incomplete: Boolean,
)

/** Использует только метаданные видимого дерева. Не читает исходники и не исполняет конфигурацию. */
object ProjectTaskFacts {
    fun estimate(
        tree: FileTree,
        scope: Set<String>,
        minimum: TaskDifficulty = TaskDifficulty.TRIVIAL,
        taskClass: TaskClass = TaskClass.NORMAL_ENGINEERING,
        clock: Clock = Clock.SYSTEM,
        cancelled: () -> Boolean = { false },
    ): Outcome<ProjectTaskEstimate> {
        fun result(facts: TaskFacts, matched: Int, hash: String?, incomplete: Boolean) =
            Outcome.success(ProjectTaskEstimate(facts, TaskDifficultyClassifier.assess(facts, minimum, taskClass),
                scope.size, matched, hash, incomplete))
        if (scope.isEmpty()) return result(TaskFacts(), 0, null, true)
        if (scope.size > 5000 || scope.any { !DevelopmentTools.safePath(it) ||
                !com.dpsmpx.dpai.tasks.Tasks.validScopePath(it) }) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "область содержит недопустимые или служебные пути")
        }
        val started = clock.monotonicNanos()
        fun stop() = cancelled() || clock.monotonicNanos() - started >= 60_000_000_000L
        val survey = ProjectSurvey(tree, ::stop)
        val snapshot = when (val read = survey.scan()) {
            is Outcome.Failure -> return read
            is Outcome.Success -> read.value
        }
        if (stop()) return Outcome.failure(DiagCode.CANCELLED_BY_USER, "оценка сложности отменена")
        val matched = scope.intersect(snapshot.files.keys)
        val complete = snapshot.incomplete.isEmpty() && matched.size == scope.size
        val roots = survey.moduleRoots(snapshot)
        val modules = matched.map { path -> roots.filter { it.isEmpty() || path.startsWith("$it/") }
            .maxByOrNull { it.length } }
        val facts = TaskFacts(
            files = if (complete) Measure.estimated(matched.size)
                else Measure.unknown("не все заявленные файлы доступны или обзор неполон"),
            modules = if (complete && modules.all { it != null }) Measure.estimated(modules.toSet().size)
                else Measure.unknown("модули не установлены по видимым build-файлам"),
        )
        return result(facts, matched.size, snapshot.hash, !complete || modules.any { it == null })
    }
}

package com.dpsmpx.dpai.tasks

import com.dpsmpx.dpai.core.measure.Measure

/** Уточнения автора до маршрутизации. Неизвестное не означает "нет", а оценки не становятся наблюдениями. */
data class TaskFactsDraft(
    val changedLines: Int? = null,
    val dependencies: Int? = null,
    val architectural: Boolean? = null,
    val securitySensitive: Boolean? = null,
    val irreversible: Boolean? = null,
    val novelSolution: Boolean? = null,
    val checksAvailable: Boolean? = null,
    val specificationComplete: Boolean? = null,
    val regressionRisk: Boolean? = null,
) {
    init { require(listOfNotNull(changedLines, dependencies).all { it >= 0 }) }

    fun applyTo(base: TaskFacts): TaskFacts = base.copy(
        changedLines = count(base.changedLines, changedLines),
        dependencies = count(base.dependencies, dependencies),
        architectural = risk(base.architectural, architectural),
        securitySensitive = risk(base.securitySensitive, securitySensitive),
        irreversible = risk(base.irreversible, irreversible),
        novelSolution = risk(base.novelSolution, novelSolution),
        checksAvailable = positive(base.checksAvailable, checksAvailable),
        specificationComplete = positive(base.specificationComplete, specificationComplete),
        regressionRisk = risk(base.regressionRisk, regressionRisk),
    )

    private fun count(base: Measure<Int>, value: Int?): Measure<Int> =
        if (value == null || (base.orNull()?.let { it >= value } == true)) base else Measure.estimated(value)

    private fun risk(base: Measure<Boolean>, value: Boolean?): Measure<Boolean> =
        if (value == null || base.orNull() == true || base.orNull() == value) base else Measure.estimated(value)

    private fun positive(base: Measure<Boolean>, value: Boolean?): Measure<Boolean> =
        if (value == null || base.orNull() == false || base.orNull() == value) base else Measure.estimated(value)
}

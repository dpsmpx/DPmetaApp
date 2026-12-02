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
    val files: Int? = null,
    val modules: Int? = null,
) {
    init { require(listOfNotNull(changedLines, dependencies, files, modules).all { it >= 0 }) }

    /** Только оценки автора. Не хранит снимок проекта, разрешение на запуск или подтверждение. */
    val empty: Boolean get() = this == TaskFactsDraft()

    fun json(): com.dpsmpx.dpai.core.serialization.JsonObject {
        val fields = linkedMapOf<String, com.dpsmpx.dpai.core.serialization.JsonValue>()
        fun number(key: String, value: Int?) { value?.let { fields[key] = com.dpsmpx.dpai.core.serialization.JsonNumber.of(it) } }
        fun flag(key: String, value: Boolean?) { value?.let { fields[key] = com.dpsmpx.dpai.core.serialization.JsonBool(it) } }
        number("changedLines", changedLines)
        number("dependencies", dependencies)
        number("files", files)
        number("modules", modules)
        flag("architectural", architectural)
        flag("securitySensitive", securitySensitive)
        flag("irreversible", irreversible)
        flag("novelSolution", novelSolution)
        flag("checksAvailable", checksAvailable)
        flag("specificationComplete", specificationComplete)
        flag("regressionRisk", regressionRisk)
        return com.dpsmpx.dpai.core.serialization.JsonObject(fields)
    }

    companion object {
        fun read(f: com.dpsmpx.dpai.core.serialization.JsonFields): TaskFactsDraft {
            fun number(key: String): Int? = f.optLong(key)?.let {
                if (it in 0..Int.MAX_VALUE.toLong()) it.toInt() else {
                    f.diagnostics.error(com.dpsmpx.dpai.core.diagnostics.DiagCode.VALUE_INVALID, "оценка вне диапазона Int", "${f.path}.$key")
                    null
                }
            }
            val result = TaskFactsDraft(number("changedLines"), number("dependencies"),
                f.optBoolean("architectural"), f.optBoolean("securitySensitive"), f.optBoolean("irreversible"),
                f.optBoolean("novelSolution"), f.optBoolean("checksAvailable"), f.optBoolean("specificationComplete"), f.optBoolean("regressionRisk"),
                files = number("files"), modules = number("modules"))
            f.finish()
            return result
        }
    }

    fun applyTo(base: TaskFacts): TaskFacts = base.copy(
        files = count(base.files, files),
        modules = count(base.modules, modules),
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

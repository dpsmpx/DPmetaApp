package com.dpsmpx.dpai.tasks

import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString

enum class EconomyMode { ECONOMY, BALANCED, QUALITY, CUSTOM }

/** Накопительные пределы оркестрации. Пользовательские пределы не являются остатком квоты провайдера. */
data class TaskEconomy(
    val mode: EconomyMode = EconomyMode.BALANCED,
    val taskCalls: Long? = null,
    val sessionCalls: Long? = null,
    val projectCalls: Long? = null,
    val accountCalls: Long? = null,
    val providerCalls: Long? = null,
    val taskTokens: Long? = null,
    val projectTokens: Long? = null,
    val auditReserve: Long = 0,
) {
    val limited = listOf(taskCalls, sessionCalls, projectCalls, accountCalls, providerCalls, taskTokens, projectTokens).any { it != null }

    init {
        require(listOfNotNull(taskCalls, sessionCalls, projectCalls, accountCalls, providerCalls, taskTokens, projectTokens).all { it > 0 })
        require(auditReserve >= 0)
        require(listOfNotNull(taskCalls, projectCalls).all { it > auditReserve })
        require(auditReserve == 0L || taskCalls != null || projectCalls != null)
    }

    fun json(): JsonObject = JsonObject(buildMap {
        put("mode", JsonString(mode.name))
        fun number(key: String, value: Long?) { if (value != null) put(key, JsonNumber.of(value)) }
        number("taskCalls", taskCalls)
        number("sessionCalls", sessionCalls)
        number("projectCalls", projectCalls)
        number("accountCalls", accountCalls)
        number("providerCalls", providerCalls)
        number("taskTokens", taskTokens)
        number("projectTokens", projectTokens)
        number("auditReserve", auditReserve.takeIf { it > 0 })
    })

    companion object {
        val DEFAULT = TaskEconomy()

        fun read(json: JsonObject): TaskEconomy {
            require(json.fields.keys.all { it in FIELDS })
            fun number(key: String): Long? = json[key]?.let { (it as JsonNumber).toLongExact() ?: error("ожидалось целое число") }
            return TaskEconomy(EconomyMode.valueOf((json["mode"] as JsonString).value), number("taskCalls"), number("sessionCalls"),
                number("projectCalls"), number("accountCalls"), number("providerCalls"), number("taskTokens"),
                number("projectTokens"), number("auditReserve") ?: 0L)
        }

        private val FIELDS = setOf("mode", "taskCalls", "sessionCalls", "projectCalls", "accountCalls", "providerCalls",
            "taskTokens", "projectTokens", "auditReserve")
    }
}

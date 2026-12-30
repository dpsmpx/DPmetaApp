package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.automation.AutomationSource
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.ui.EnvironmentPlan
import com.dpsmpx.dpai.ui.ContextTools
import com.dpsmpx.dpai.ui.DependencyAutomations

/** Режим выбирает человек. Схема инструментов и фактический вызов используют одну политику. */
internal enum class ApiChatAccess(val key: String, val commands: Boolean = false) {
    TEXT("text"), READ("read"), EDIT("edit"), CONFIRM("confirm", true), AUTOMATIC("automatic", true), FULL("full", true);

    val files: Boolean get() = this != TEXT

    /** Пока идёт ход, разрешён только отзыв с остановкой именно этого хода. */
    fun canApply(active: Cancel?, stop: Cancel?) =
        this != FULL && active === stop && (active == null || this == TEXT)

    fun afterProjectChange() = if (commands) CONFIRM else this

    fun scope(base: String): String = Hashing.sha256("api-chat-access:$key:$base").hex

    fun tool(name: String): Boolean = files && when (name) {
        "list_files", "read_file", "find_text", "list_automations", "describe_automation", "run_automation" -> true
        in edits -> this != READ
        in ChatProjectTools.names -> commands
        "run_command", "run_profile", "list_workflows", "run_workflow" -> commands
        else -> ContextTools.aliases[name]?.let { automation("context.$it") } ?: false
    }

    fun automation(id: String, source: AutomationSource? = null): Boolean = files && when {
        this == FULL -> true
        id in reads -> true
        else -> commands && (id in managedCommands || source == AutomationSource.PULT)
    }

    companion object {
        val edits = setOf("write_file", "replace_text", "delete_file")
        private val reads = setOf("context.task", "context.constraints", "context.evidence", "context.expand",
            "environment.inspect", DependencyAutomations.REPORT, "development.structure", "development.find_files",
            "development.history", "development.diagnostics", "development.tests", "development.quality",
            "development.measurements", "development.artifact", "development.compile_database",
            "development.android_manifest", "development.cpp_dependencies", "development.duplicates")
        private val managedCommands = setOf("context.history", "manual.build", "manual.check", "manual.dependencies",
            "verification.fast", "verification.normal", "verification.full", DependencyAutomations.RUN,
            "environment.probe", "environment.command", "environment.android_sdk", "manual.run") +
            EnvironmentPlan.packageActions.map { "environment.apk.${it.name.lowercase()}" }

        fun stored(value: String?, scope: String): ApiChatAccess =
            if (value == null) CONFIRM else entries.firstOrNull { it != FULL && value == "${it.key}:$scope" } ?: TEXT
    }
}

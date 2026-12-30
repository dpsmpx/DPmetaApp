package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.operations.ActionLevel
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpai.providers.ToolSpec
import com.dpsmpx.dpai.ui.AutomationPlan
import com.dpsmpx.dpai.ui.ManualProfile
import com.dpsmpx.dpai.ui.ManualProfileKind
import com.dpsmpx.dpai.ui.ManualStep
import com.dpsmpx.dpai.ui.ProjectEntry

/** Источники привязаны к чату. Модель не задаёт путь, URL, токен, ветку или подтверждение. */
internal object ChatProjectTools {
    const val PROJECTS = "list_projects"
    const val STATUS = "get_github_status"
    const val FETCH = "fetch_github"
    private val descriptions = mapOf(
        PROJECTS to "Показать модели названия и ветки проектов и клонов студии без чтения их файлов. Переключает проект только человек.",
        STATUS to "Сверить HEAD с живой веткой GitHub и получить открытые PR. Без изменения клона. Нужен доступ к GitHub для ИИ.",
        FETCH to "Загрузить коммиты ветки проекта с GitHub и обновить только origin этой ветки. Без слияния, изменения файлов и push.",
    )
    val names = descriptions.keys

    fun tools(commands: Boolean, restricted: Boolean, github: Boolean): List<ToolSpec> {
        if (!commands || restricted) return emptyList()
        return descriptions.filterKeys { github || it == PROJECTS }.map { (id, description) ->
            val parameters = if (id == PROJECTS) JsonObject.of("offset" to JsonObject.of("type" to json("integer"), "minimum" to json(0))) else JsonObject.of()
            ToolSpec(id, description, JsonObject.of("type" to json("object"), "properties" to parameters,
                "additionalProperties" to json(false), "required" to JsonArray(emptyList())))
        }
    }

    fun plan(id: String, project: ProjectEntry, offset: Int): AutomationPlan {
        val detail = if (id == PROJECTS) "Каталог студии, смещение $offset" else "GitHub · origin/${project.integrationBranch}"
        return AutomationPlan(id, descriptions.getValue(id), ActionLevel.REVERSIBLE,
            ManualProfile(ManualProfileKind.CHECK, listOf(ManualStep(detail.take(60), listOf(id, detail), 120))),
            snapshot = false, scope = AutomationPlan.Scope.PROJECT)
    }

    fun projects(rows: List<ApiProjectRuntime.Choice>, selected: ProjectEntry, offset: Int): JsonObject {
        val ordered = rows.sortedByDescending { it.project == selected.project }
        fun clean(value: String) = json(Redactor.STANDARD.redact(value).take(120))
        val page = ordered.drop(offset).take(60)
        val next = offset.coerceAtMost(rows.size) + page.size
        return JsonObject.of("count" to json(rows.size), "truncated" to json(next < rows.size),
            "nextOffset" to (if (next < rows.size) json(next) else JsonNull),
            "projects" to JsonArray(page.map { row ->
                JsonObject.of("name" to clean(if (row.root.startsWith("/root/projects/")) row.title else row.root.trimEnd('/').substringAfterLast('/').substringAfterLast('\\')),
                    "branch" to clean(row.branch), "selected" to json(row.project == selected.project),
                    "registered" to json(row.project != null))
            }), "switch" to json("Действия чата → Сменить проект. Файлы и команды относятся только к выбранному проекту."))
    }
}

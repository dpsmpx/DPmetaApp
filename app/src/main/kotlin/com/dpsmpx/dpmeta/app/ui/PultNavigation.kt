package com.dpsmpx.dpmeta.app.ui

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.dpsmpx.dpmeta.app.screens.Screens.Section

/** Куда перешли внутри вкладки: карточка → каталог → документ; «назад» снимает верх. */
internal sealed interface Nav {
    data class Card(val project: String) : Nav

    data class WorkspaceCard(val id: String) : Nav

    data class Dir(val project: String, val path: String) : Nav

    data class Doc(val project: String, val path: String, val anchor: String?) : Nav

    /** Вся лента событий (F-05) — со сводки (D-73). */
    data object Feed : Nav

    /** PR проекта с действиями (F-12) — из карточки. */
    data class Pull(val project: String, val number: Int) : Nav

    /** Журнал действий (F-44) — из «Ещё». */
    data object Journal : Nav

    data class SyncReport(val project: String? = null) : Nav

    /** Ветка проекта с действиями (F-14) — из карточки. */
    data class Branch(val project: String, val name: String) : Nav

    /** Правка файла проекта (F-69) — из документа. */
    data class Edit(val project: String, val path: String) : Nav

    /** Поручение Claude маршрутом (F-22, F-23) — из карточки проекта. */
    data class Brief(val project: String, val brief: String?) : Nav

    /** «Спросить Claude» (F-21) — из «Ещё»; из документа — с приложенным файлом [project]:[path]. */
    data class Ask(val project: String?, val path: String?) : Nav

    /** Команды проектов (F-40; D-82) — из «Ещё». */
    data object Commands : Nav

    companion object {
        private const val SEP = "\u0001"

        /** Строкой — для сохранения места при смерти процесса (UX-3); поля разделены непечатным знаком. */
        fun encode(n: Nav): String = when (n) {
            is Card -> listOf("card", n.project)
            is WorkspaceCard -> listOf("workspace-card", n.id)
            is Dir -> listOf("dir", n.project, n.path)
            is Doc -> listOf("doc", n.project, n.path, n.anchor.orEmpty())
            Feed -> listOf("feed")
            is Pull -> listOf("pull", n.project, n.number.toString())
            Journal -> listOf("journal")
            is SyncReport -> listOf("sync-report", n.project.orEmpty())
            is Branch -> listOf("branch", n.project, n.name)
            is Edit -> listOf("edit", n.project, n.path)
            is Brief -> listOf("brief", n.project, n.brief.orEmpty())
            is Ask -> listOf("ask", n.project.orEmpty(), n.path.orEmpty())
            Commands -> listOf("commands")
        }.joinToString(SEP)

        fun decode(s: String): Nav? {
            val p = s.split(SEP)
            return when (p.firstOrNull()) {
                "card" -> p.getOrNull(1)?.let(::Card)
                "workspace-card" -> p.getOrNull(1)?.let(::WorkspaceCard)
                "dir" -> if (p.size >= 3) Dir(p[1], p[2]) else null
                "doc" -> if (p.size >= 4) Doc(p[1], p[2], p[3].ifEmpty { null }) else null
                "feed" -> Feed
                "pull" -> p.getOrNull(2)?.toIntOrNull()?.let { Pull(p[1], it) }
                "journal" -> Journal
                "sync-report" -> SyncReport(p.getOrNull(1)?.ifEmpty { null })
                "branch" -> if (p.size >= 3) Branch(p[1], p[2]) else null
                "edit" -> if (p.size >= 3) Edit(p[1], p[2]) else null
                "brief" -> if (p.size >= 3) Brief(p[1], p[2].ifEmpty { null }) else null
                "ask" -> if (p.size >= 3) Ask(p[1].ifEmpty { null }, p[2].ifEmpty { null }) else null
                "commands" -> Commands
                else -> null
            }
        }
    }
}

/**
 * Стеки вкладок (UX-2, UX-3): у каждой вкладки — свой, и они переживают
 * поворот и смерть процесса. Сохраняются строками «вкладка, переход».
 */
internal val StacksSaver = listSaver<SnapshotStateMap<Section, List<Nav>>, String>(
    save = { m -> m.flatMap { (t, l) -> l.map { "${t.name}\u0002${Nav.encode(it)}" } } },
    restore = { list -> mutableStateMapOf<Section, List<Nav>>().apply { putAll(restoreStacks(list)) } },
)

/** Группируем переходы до публикации в Compose, сохраняя порядок внутри вкладок. */
internal fun restoreStacks(rows: List<String>): Map<Section, List<Nav>> {
    val stacks = mutableMapOf<Section, MutableList<Nav>>()
    for (row in rows) {
        val split = row.indexOf('\u0002')
        if (split < 0) continue
        val name = row.substring(0, split)
        val tab = Section.entries.firstOrNull { it.name == name } ?: continue
        val nav = Nav.decode(row.substring(split + 1)) ?: continue
        stacks.getOrPut(tab) { mutableListOf() }.add(nav)
    }
    return stacks
}

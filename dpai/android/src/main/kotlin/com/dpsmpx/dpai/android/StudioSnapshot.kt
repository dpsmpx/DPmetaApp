package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.notifications.Notification
import com.dpsmpx.dpai.ui.DashboardScreen
import com.dpsmpx.dpai.ui.RequestCard
import com.dpsmpx.dpai.ui.SessionScreen
import com.dpsmpx.dpai.ui.TaskBoard

/** Снимок для отрисовки: всё, что показывает приложение в один кадр. */
data class Snapshot(
    val mode: String,
    val live: Boolean,
    val dashboard: DashboardScreen,
    val board: TaskBoard,
    val session: SessionScreen?,
    /** Новые уведомления контроллера; у демо — только проверочные запросы: телефон не шумит демо-событиями. */
    val notifications: List<Notification> = emptyList(),
    /** Ждущие запросы человеку (D-44). */
    val requests: List<RequestCard> = emptyList(),
    /** Сколько задач в архиве (D-42) — для переключателя на доске. */
    val archived: Int = 0,
    /** Быстрые действия сводки (ТЗ, §73). */
    val quick: com.dpsmpx.dpai.ui.QuickActions = com.dpsmpx.dpai.ui.QuickActions.NONE,
)

/** Одна запись в общем окне чатов: текущая CLI-сессия задачи с исходным проектом. */
data class ExecutorChat(
    val session: com.dpsmpx.dpai.core.ids.SessionId,
    val task: com.dpsmpx.dpai.core.ids.TaskId,
    val project: com.dpsmpx.dpai.core.ids.ProjectId?,
    val title: String,
    val executor: com.dpsmpx.dpai.core.ids.Executor,
    val target: String,
    val updatedAt: Long,
)

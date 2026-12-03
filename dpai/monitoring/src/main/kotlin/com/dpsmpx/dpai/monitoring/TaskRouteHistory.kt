package com.dpsmpx.dpai.monitoring

import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ModelRole
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.sessions.SessionsState
import com.dpsmpx.dpai.tasks.AcceptanceVerdict
import com.dpsmpx.dpai.tasks.RouteHistory
import com.dpsmpx.dpai.tasks.TaskClass
import com.dpsmpx.dpai.tasks.TasksState
import com.dpsmpx.dpai.tasks.acceptance

/** Расход ревью и исправлений относится к задаче целиком, независимо от их исполнителей. */
object TaskRouteHistory {
    fun build(tasks: TasksState, sessions: SessionsState): Map<Pair<TaskClass, ModelRole>, Map<AiModelRef, RouteHistory>> {
        val byTask = sessions.sessions.values.groupBy { it.task }
        val history = linkedMapOf<Pair<TaskClass, ModelRole>, MutableMap<AiModelRef, RouteHistory>>()
        for (task in tasks.tasks.values) {
            val passed = task.acceptance().verdict == AcceptanceVerdict.PASS
            if (!task.policy.routeApi || (!passed && task.state != TaskState.FAILED)) continue
            val work = byTask[task.id].orEmpty()
            val model = work.filter { it.review == null }.map { it.apiModel }.distinct().singleOrNull() ?: continue
            if (work.any { it.usage.chatTokens.empty || it.turn > it.usage.turns + it.usage.unknownTurns }) continue
            val usage = work.fold(ChatTokens()) { total, session -> total + session.usage.chatTokens }
            val tokens = usage.known?.takeUnless { usage.incomplete } ?: continue
            val group = history.getOrPut(task.policy.taskClass to task.policy.apiRole) { linkedMapOf() }
            val prev = group[model] ?: RouteHistory(0, 0, 0)
            group[model] = RouteHistory(prev.tasks + 1, prev.passes + if (passed) 1 else 0,
                prev.tokens + tokens.coerceAtMost(Long.MAX_VALUE - prev.tokens))
        }
        return history
    }
}

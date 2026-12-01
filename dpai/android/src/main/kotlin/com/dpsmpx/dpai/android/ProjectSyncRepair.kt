package com.dpsmpx.dpai.android

import android.content.Context
import android.content.Intent
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.orchestrator.commands.Command
import com.dpsmpx.dpai.providers.Conversation

/** Общий список API и CLI выбирается по проекту и времени последней работы. */
object ProjectSyncRepair {
    private val ids = IdGenerator(Clock.SYSTEM, RandomSource.secure())

    fun send(context: Context, projectId: String, prompt: String): Outcome<Intent> {
        val project = IdKinds.PROJECT.parse(projectId).valueOrNull()
            ?: return Outcome.failure(DiagCode.VALUE_INVALID, "неверный проект рабочего чата")
        val model = DemoModel.get(context)
        ModelsStore.init(context)
        // A deleted API profile is not a usable destination. Persisted chat order is
        // not an activity order, so compare timestamps before routing a repair.
        val available = ModelsStore.profiles.value.map { it.id.value }.toSet()
        val api = preferredApiChat(ModelsStore.chats.value, project, available)
        val cli = when (val result = model.repairChats(project)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.firstOrNull()
        }
        return when {
            api != null && (cli == null || api.entries.isNotEmpty() && api.updatedAt >= cli.updatedAt) ->
                ModelsStore.sendSyncRepair(api, prompt).map { MainActivity.apiChat(context, api.id) }
            cli != null -> {
                val command = Command.SendToSession(cli.session, prompt, null, null, fresh = false,
                    key = ids.next(IdKinds.OPERATION).value)
                model.submitSyncRepair(cli, command).map { MainActivity.cliChat(context, cli) }
            }
            else -> Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "У этого проекта ещё нет рабочего чата. Откройте проект и начните чат.")
        }
    }

    internal fun preferredApiChat(chats: List<Conversation>, project: ProjectId, availableProfiles: Set<String>): Conversation? =
        chats.asSequence().filter { it.project == project && it.profile.value in availableProfiles }
            .maxWithOrNull(compareBy<Conversation> { it.entries.isNotEmpty() }.thenBy { it.updatedAt })
}

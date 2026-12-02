package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.state.TaskState
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.tasks.Tasks
import java.util.concurrent.locks.ReentrantLock

/** Не универсальный грант на проект: только конкретное дерево и его владелец. */
data class ApiTaskBinding(
    val project: ProjectEntry,
    val target: TargetEntry,
    val location: WorkspaceLocation,
    val session: SessionId,
    val profile: ContextProfile,
    val scope: Set<String>,
) {
    val hash: String get() = com.dpsmpx.dpai.orchestrator.ApiTaskRunIdentity.binding(
        location.contextRevision(project, target, profile.revision), scope)

    fun check(view: ProjectWorkspaceView, currentProfile: ContextProfile, currentScope: Set<String>?): Outcome<Unit> {
        val task = location.task ?: return denied()
        if (location.tree == null || location.path == project.root || location.branch == project.integrationBranch ||
            location.path.isBlank() || location.branch.isBlank() || location.target != target.id ||
            location.repository != project.repository || location.project != project.project) return denied()
        val row = view.tasks.singleOrNull { it.id == task } ?: return denied()
        if (!view.ready || view.paused || view.pendingEdit || view.project != project || view.target != target ||
            row.location != location || row.owner != session || row.session != session || row.state != TaskState.RUNNING.name ||
            currentProfile != profile || currentScope != scope || scope.isEmpty() ||
            scope.any { !Tasks.validScopePath(it) || ApiProjectFiles.hidden(it) || !profile.allowed(it) }) return denied()
        return Outcome.success(Unit)
    }

    private fun denied(): Outcome<Unit> = Outcome.failure(DiagCode.WORKTREE_OWNED,
        "нет актуального допуска владельца дерева API-задачи")
}

/**
 * Файловые инструменты API-задачи. Контур передаёт доверенный opener,
 * привязанный к зарегистрированному месту, и прежний журналируемый writer.
 * Не принимает путь корня или имя ветки от модели. Каждый вызов под тем
 * же замком, что смена владельца; сессия чата не получает такой допуск.
 */
class ApiTaskFileRuntime(
    private val lock: ReentrantLock,
    private val binding: ApiTaskBinding,
    private val current: () -> ProjectWorkspaceView?,
    private val profile: () -> Outcome<ContextProfile>,
    private val scope: () -> Set<String>?,
    private val open: (WorkspaceLocation) -> Outcome<FileTree>,
    private val changes: WorkspaceChanges,
    private val cancelled: () -> Boolean = { false },
) {
    /** Сверка перед каждым сетевым раундом, без открытия дерева. */
    fun authorize(): Outcome<Unit> = guarded { Outcome.success(Unit) }

    fun matches(expected: ApiTaskBinding): Boolean = binding == expected

    private fun <T> guarded(action: () -> Outcome<T>): Outcome<T> {
        lock.lock()
        return try {
            if (cancelled()) return Outcome.failure(DiagCode.CANCELLED_BY_USER, "ход API-задачи отменён")
            val view = current() ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "контур недоступен")
            val p = when (val fresh = profile()) { is Outcome.Failure -> return fresh; is Outcome.Success -> fresh.value }
            when (val allowed = binding.check(view, p, scope())) { is Outcome.Failure -> return allowed; is Outcome.Success -> action() }
        } finally { lock.unlock() }
    }

    fun run(name: String, input: JsonObject): Outcome<String> {
        if (name !in TOOLS) return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "инструмент не разрешён для дерева API-задачи")
        return guarded {
            val raw = when (val opened = open(binding.location)) { is Outcome.Failure -> return@guarded opened; is Outcome.Success -> opened.value }
            try {
                val tree = ContextTree(raw, binding.profile)
                fun permitted(path: String): Boolean = !cancelled() && path in binding.scope && binding.profile.allowed(path)
                fun denied(): Outcome<Unit> = Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "путь вне заявленной области записи или ход отменён")
                ApiProjectFiles(tree,
                    { path, sha, text -> if (permitted(path)) changes.write(binding.project.project.value, binding.location.key, tree, path, sha, text) else denied() },
                    { path, sha -> if (permitted(path)) changes.delete(binding.project.project.value, binding.location.key, tree, path, sha) else denied() })
                    .run(name, input)
            } finally { (raw as? AutoCloseable)?.close() }
        }
    }

    companion object {
        private val TOOLS = setOf("list_files", "read_file", "write_file", "replace_text", "delete_file")
        fun tools() = ApiProjectFiles.tools().filter { it.first in TOOLS }
    }
}

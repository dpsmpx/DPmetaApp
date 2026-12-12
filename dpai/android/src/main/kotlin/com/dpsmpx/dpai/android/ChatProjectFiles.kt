package com.dpsmpx.dpai.android

import android.content.Context
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.ContextBinding
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.files.SubTree
import com.dpsmpx.dpai.files.TreeArtifacts
import com.dpsmpx.dpai.ui.ChatArtifacts
import com.dpsmpx.dpai.ui.ContextTree
import com.dpsmpx.dpai.ui.AutomationContext
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.WorkspaceLocation
import com.dpsmpx.dpai.ui.WorkspacePaths

/** Снимок выбранного места для явного вложения. Дерево открывается только на время чтения. */
internal data class ChatProjectFiles(val project: ProjectEntry, val target: TargetEntry, val location: WorkspaceLocation, val profile: ContextProfile) {
    val root: String get() = location.path
    val revision: String get() = location.contextRevision(project, target, profile.revision)
    fun binding(owner: String): ContextBinding = ContextBinding(project.project, AutomationContext.revision(project, target), owner, profile.revision)

    inline fun <T> read(context: Context, use: (FileTree) -> Outcome<T>): Outcome<T> = open(context) { use(ContextTree(it, profile)) }

    fun <T> artifact(context: Context, path: String, use: (FileTree, TreeArtifacts.Artifact) -> Outcome<T>): Outcome<T> {
        if (!ChatArtifacts.allowedPath(path) || !profile.canRead(path)) {
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "Файл вне профиля контекста", path)
        }
        return open(context) { tree ->
            ContextTree(tree, profile).list(FileNames.parent(path)).then { listed ->
                val file = listed.firstOrNull { !it.dir && it.name == FileNames.name(path) }
                    ?: return@then Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "Файл не найден в дереве проекта", path)
                use(tree, TreeArtifacts.Artifact(path, file.size, file.modified))
            }
        }
    }

    /** Явный перенос только под блокировкой записи исходной сессии. */
    fun importDevice(context: Context, model: DemoModel, session: SessionId, task: TaskId,
                     file: CliImportFile, existing: List<ChatFileAttachments.Entry>,
                     cancelled: () -> Boolean): Outcome<ChatFileAttachments.Entry> =
        model.workspaceAccess(project, location, true) {
            when (val current = Companion.session(context, model, session, task)) {
                is Outcome.Failure -> current
                is Outcome.Success -> if (current.value.revision != revision) {
                    Outcome.failure(DiagCode.STATE_CONFLICT, "проект, target или профиль изменились; выберите файл заново")
                } else open(context, writable = true) { tree ->
                    copyCliDeviceFile(this, tree, file, cliDeviceImportFolder(), existing, cancelled)
                }
            }
        }

    private inline fun <T> open(context: Context, writable: Boolean = false, use: (FileTree) -> Outcome<T>): Outcome<T> {
        val tree: FileTree = if (target.inApp) {
            val relative = WorkspacePaths.homeRelative(target, root)
                ?: return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "папка вне домашнего дерева Linux")
            SubTree(GuestPaths.homeTree(context), relative)
        } else when (val result = Controller.get(context.filesDir).pcFiles(target, root, writable = writable)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value
        }
        return try { use(tree) } finally { (tree as? AutoCloseable)?.close() }
    }

    companion object {
        fun api(context: Context, id: ProjectId): Outcome<ChatProjectFiles> {
            val controller = Controller.get(context.filesDir)
            val project = controller.projects().projects.firstOrNull { it.project == id }
                ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "проект разговора удалён")
            val target = controller.targets().firstOrNull { it.id == project.target }
                ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "место проекта удалено")
            val location = WorkspaceLocation(project.project, project.repository, project.target, null, null, project.root, project.integrationBranch)
            return place(context, project, target, location)
        }

        fun session(context: Context, model: DemoModel, session: SessionId, task: TaskId): Outcome<ChatProjectFiles> {
            val view = model.workspace()
            val target = view?.target
            val row = view?.tasks?.firstOrNull { it.id == task && it.session == session }
            val location = row?.location
            if (view?.ready != true || target == null || location == null) {
                return Outcome.failure(DiagCode.STATE_CONFLICT, "рабочее дерево этой сессии пока недоступно")
            }
            return place(context, view.project, target, location)
        }

        fun place(context: Context, project: ProjectEntry, target: TargetEntry, location: WorkspaceLocation): Outcome<ChatProjectFiles> =
            when (val result = ProjectContexts.store(context, project, target).load()) {
                is Outcome.Failure -> result
                is Outcome.Success -> Outcome.success(ChatProjectFiles(project, target, location, result.value.profile))
            }
    }
}

internal fun ContextBinding.evidenceRevision(incomplete: Boolean): String =
    if (incomplete) Hashing.sha256("$revision:untracked-evidence").hex else revision

internal fun ContextBinding.chatEvidenceRevision(access: ApiChatAccess?, incomplete: Boolean): String =
    evidenceRevision(incomplete).let { base -> access?.scope(base) ?: base }

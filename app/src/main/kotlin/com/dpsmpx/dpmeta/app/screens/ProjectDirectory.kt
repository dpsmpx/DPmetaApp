package com.dpsmpx.dpmeta.app.screens

import com.dpsmpx.dpai.core.git.RepoRef

/** A repository can have several independently selectable working copies. */
internal object ProjectDirectory {
    data class Entry(
        val name: String,
        val repo: RepoRef?,
        val remoteName: String?,
        val summary: Screens.ProjectRow?,
        val workspaces: List<Screens.LocalProject>,
    ) {
        val key: String get() = remoteName?.let { "github:$it" } ?: "workspace:${workspaces.single().id}"
    }

    fun workingCopy(repo: RepoRef, workspaces: List<Screens.LocalProject>): Screens.LocalProject? {
        val matches = workspaces.filter { it.repo?.toString()?.equals(repo.toString(), ignoreCase = true) == true }
        return matches.singleOrNull { it.selected } ?: matches.singleOrNull()
            ?: matches.singleOrNull { it.root.trimEnd('/') == IdeOpen.guestRoot(repo) }
    }

    fun assemble(
        repositories: Map<String, RepoRef>,
        snapshot: List<Screens.ProjectRow>,
        workspaces: List<Screens.LocalProject>,
    ): List<Entry> {
        val byName = snapshot.associateBy { it.name }
        val byRepo = workspaces.mapNotNull { workspace ->
            workspace.repo?.let { it.toString().lowercase() to workspace }
        }.groupBy({ it.first }, { it.second })
        val joined = mutableSetOf<String>()
        val remote = (repositories.keys + byName.keys).map { name ->
            val repo = repositories[name]
            val local = repo?.let { byRepo[it.toString().lowercase()] }.orEmpty()
            joined.addAll(local.map { it.id })
            Entry(name, repo, name, byName[name], local)
        }
        val local = workspaces.filterNot { it.id in joined }.map { Entry(it.name, it.repo, null, null, listOf(it)) }
        return remote + local
    }
}

package com.dpsmpx.dpmeta.app

import com.dpsmpx.dpai.core.git.RepoRef
import com.dpsmpx.dpmeta.app.screens.ProjectDirectory
import com.dpsmpx.dpmeta.app.screens.Screens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProjectDirectoryTest {
    @Test fun mergesKnownOriginsAndKeepsAllWorkingCopies() {
        val ownerA = repo("owner-a/Studio")
        val ownerB = repo("owner-b/Studio")
        val managed = project("managed", "/root/projects/owner-a/Studio", ownerA)
        val published = project("published", "/root/projects/local/Studio", repo("Owner-A/studio"), selected = true)
        val unknown = project("ssh", "/root/projects/owner-a/Studio", null)
        val other = project("other", "/root/projects/owner-b/Studio", ownerB)
        val summary = Screens.ProjectRow("owner-a/Studio", "свободен", "1", 0)

        val entries = ProjectDirectory.assemble(
            linkedMapOf("owner-a/Studio" to ownerA, "owner-b/Studio" to ownerB),
            listOf(summary),
            listOf(managed, published, unknown, other),
        )

        assertEquals(listOf("github:owner-a/Studio", "github:owner-b/Studio", "workspace:ssh"), entries.map { it.key })
        assertEquals(listOf("managed", "published"), entries[0].workspaces.map { it.id })
        assertEquals(summary, entries[0].summary)
        assertEquals(listOf(other), entries[1].workspaces)
        assertEquals(listOf(unknown), entries[2].workspaces)
        assertEquals(published, ProjectDirectory.workingCopy(ownerA, listOf(managed, published, unknown, other)))
    }

    @Test fun doesNotGuessAnUnverifiedOrAmbiguousWorkingCopy() {
        val remote = repo("owner/Studio")
        val first = project("first", "/root/projects/local/one", remote)
        val second = project("second", "/root/projects/local/two", remote)
        val lookalike = project("elsewhere", "/root/projects/owner/Studio", null, selected = true)

        assertNull(ProjectDirectory.workingCopy(remote, listOf(first, second, lookalike)))
        assertNull(ProjectDirectory.workingCopy(remote, listOf(lookalike)))
        assertEquals(first, ProjectDirectory.workingCopy(remote, listOf(first, lookalike)))

        val rows = ProjectDirectory.assemble(emptyMap(), emptyList(), listOf(first, lookalike))
        assertEquals(listOf("workspace:first", "workspace:elsewhere"), rows.map { it.key })
    }

    @Test fun acceptsCanonicalGitHubOriginsOnly() {
        val expected = repo("Owner/Studio")
        assertEquals(expected, RepoRef.fromGitHubOrigin("https://github.com/Owner/Studio.git"))
        assertEquals(expected, RepoRef.fromGitHubOrigin("git@github.com:Owner/Studio.git"))
        assertEquals(expected, RepoRef.fromGitHubOrigin("ssh://git@github.com/Owner/Studio"))
        for (invalid in listOf(
            "https://github.com.example/Owner/Studio.git",
            "https://git@github.com/Owner/Studio.git",
            "https://github.com/Owner/Studio.git?token=redacted",
            "/root/projects/Owner/Studio",
            "https://github.com/Owner/../Studio",
        )) assertNull(RepoRef.fromGitHubOrigin(invalid))
    }

    private fun repo(slug: String): RepoRef = checkNotNull(RepoRef.parse(slug).valueOrNull())

    private fun project(id: String, root: String, repo: RepoRef?, selected: Boolean = false) =
        Screens.LocalProject(id, "Studio", "телефон", root, selected, inApp = repo != null, repo = repo)
}

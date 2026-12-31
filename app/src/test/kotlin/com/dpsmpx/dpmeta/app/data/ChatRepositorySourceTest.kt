package com.dpsmpx.dpmeta.app.data

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.git.RepoRef
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.git.Clones
import com.dpsmpx.dpmeta.github.GitHub
import com.dpsmpx.dpmeta.net.HttpResponse
import com.dpsmpx.dpmeta.net.Net
import com.dpsmpx.dpmeta.net.Transport
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChatRepositorySourceTest {
    private val dir = Files.createTempDirectory("repo-picker").toFile()
    private val root = dir.resolve("projects")
    private val staging = dir.resolve("stage").apply { mkdirs() }
    private val slug = "example/Alpha"
    private val repo = RepoRef.parse(slug).valueOrNull()!!
    private val destination = root.resolve(slug)
    private var account: Secret? = Secret("test-account-only")
    private val calls = mutableListOf<String>()
    private var active = true
    private var afterDownload: () -> Unit = {}
    private var origin = slug
    private val source = ChatRepositorySource(root, staging, { Outcome.success(account) }, { token ->
        GitHub(Net(Transport { request ->
            assertEquals("GET", request.method)
            calls += request.url.rawPath
            val data = when (request.url.rawPath) {
                "/user/repos" -> """[{"full_name":"$slug","private":true,"archived":true}]"""
                "/repos/$slug" -> """{"size":200}"""
                else -> error("unexpected request")
            }
            Outcome.success(HttpResponse(200, emptyMap(), data.toByteArray()))
        }), token)
    }) { clones, key, _ ->
        calls += "clone $key"
        val git = clones.dir(key).resolve(".git")
        git.resolve("objects").mkdirs()
        git.resolve("refs/heads").mkdirs()
        git.resolve("refs/heads/topic").writeText("a".repeat(40) + "\n")
        git.resolve("HEAD").writeText("ref: refs/heads/topic\n")
        git.resolve("config").writeText("[remote \"origin\"]\n  url = https://github.com/$origin.git\n")
        afterDownload()
        Outcome.success(Clones.Report(key, Clones.Action.CLONED, "topic", listOf("topic"), emptyList()))
    }

    private fun open() = source.open(repo) { active }
    @AfterTest fun clean() = Clones.deleteTree(dir)

    @Test fun listRequiresAccountAndKeepsPrivateArchivedRepositories() {
        account = null
        assertEquals(DiagCode.GITHUB_AUTH_EXPIRED, assertIs<Outcome.Failure>(source.list()).errors.first().code)
        assertIs<Outcome.Failure>(open())
        assertTrue(calls.isEmpty())
        account = Secret("test-account-only")
        val item = source.list().valueOrNull()!!.single()
        assertTrue(item.private && item.archived)
        assertEquals(repo, item.repo)
    }

    @Test fun verifiedCloneKeepsWorkingBranchAndDirtyFilesAcrossCaseChange() {
        assertEquals("topic", open().valueOrNull()?.branch)
        assertEquals(listOf("/repos/$slug", "clone $slug"), calls)
        assertTrue(staging.list()!!.isEmpty())
        val draft = destination.resolve("draft.txt").apply { writeText("unsaved") }
        val again = source.open(RepoRef.parse("EXAMPLE/alpha").valueOrNull()!!) { true }
        assertEquals(slug, again.valueOrNull()?.relative)
        assertEquals("unsaved", draft.readText())
        assertEquals(2, calls.size)
        destination.resolve(".git/config").writeText("[remote \"origin\"]\n url = https://github.com/other/Alpha.git\n")
        assertIs<Outcome.Failure>(open())
        assertEquals("unsaved", draft.readText())
    }

    @Test fun noPartialCheckoutOnCancelRevocationOrWrongOrigin() {
        afterDownload = { active = false }
        assertIs<Outcome.Failure>(open())
        active = true
        afterDownload = { AiGitHub.close() }
        assertIs<Outcome.Failure>(open())
        afterDownload = {}
        origin = "other/Alpha"
        assertIs<Outcome.Failure>(open())
        assertFalse(destination.exists())
        assertTrue(staging.list()!!.isEmpty())
    }

    @Test fun syncAndOccupiedOrRedirectedPathsBlockTheDownload() {
        assertIs<Outcome.Failure>(PultRepository.withCloneReservation { open() })
        root.mkdirs()
        val link = Files.createSymbolicLink(root.resolve("example").toPath(), staging.toPath())
        assertIs<Outcome.Failure>(open())
        Files.delete(link)
        destination.mkdirs()
        assertIs<Outcome.Failure>(open())
        assertTrue(calls.isEmpty())
    }
}

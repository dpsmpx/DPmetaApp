package com.dpsmpx.dpmeta.app.data

import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpmeta.git.Clones
import com.dpsmpx.dpmeta.net.HttpResponse
import com.dpsmpx.dpmeta.net.Net
import com.dpsmpx.dpmeta.net.Transport
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChatGitHubTest {
    private val sha = "a".repeat(40)
    private val root = Files.createTempDirectory("chat-github").toFile()
    private val clones = Clones(root, Clones.allowList())
    private val slug = "example/Alpha"
    private val calls = mutableListOf<String>()
    private var allowed = true
    private var revoke = false
    private var denyPulls = false

    init {
        val dir = clones.dir(slug).resolve(".git")
        dir.resolve("objects").mkdirs()
        dir.resolve("refs/heads").mkdirs()
        dir.resolve("refs/heads/main").writeText("$sha\n")
        dir.resolve("HEAD").writeText("ref: refs/heads/main\n")
        dir.resolve("config").writeText("[remote \"origin\"]\n  url = https://github.com/$slug.git\n")
    }

    private fun inspect(branch: String = "main") = ChatGitHub.inspect(clones, slug, branch, Secret("test-account-only"),
        Net(Transport { request ->
            assertEquals("GET", request.method)
            calls += request.url.rawPath
            if (revoke) allowed = false
            val (status, data) = when (request.url.rawPath) {
                "/repos/$slug/branches/main" -> 200 to """{"name":"main","commit":{"sha":"$sha"}}"""
                "/repos/$slug/pulls" -> if (denyPulls) 404 to "{}" else 200 to
                    """[{"number":7,"title":"Test","head":{"ref":"work"},"updated_at":"2026-11-01T10:00:00Z"}]"""
                else -> error("unexpected request")
            }
            Outcome.success(HttpResponse(status, emptyMap(), data.toByteArray()))
        }), false) { allowed }

    @Test fun liveBranchAndPullsAreIndependentOfCachedOrigin() {
        val report = assertIs<Outcome.Success<*>>(inspect()).value as com.dpsmpx.dpai.core.serialization.JsonObject
        assertEquals(json(0), report["localAhead"])
        assertEquals(json(0), report["localBehind"])
        assertEquals(JsonNull, report["cachedOriginOfLocalBranch"])
        assertEquals(json(1), report["openPullCount"])
        assertFalse("test-account-only" in CanonicalJson.write(report))
        denyPulls = true
        val partial = inspect().valueOrNull()!!
        assertEquals(JsonNull, partial["openPullCount"])
        assertEquals(json(sha), partial["remoteHead"])
        assertTrue(partial["pullsError"] != JsonNull)
    }

    @Test fun revocationAndForeignOriginStopFurtherRequests() {
        assertIs<Outcome.Failure>(inspect("../another"))
        assertTrue(calls.isEmpty())
        revoke = true
        assertIs<Outcome.Failure>(inspect())
        assertEquals(1, calls.size)
        allowed = true
        clones.dir(slug).resolve(".git/config").writeText("[remote \"origin\"]\n  url = https://github.com/example/Other.git\n")
        assertIs<Outcome.Failure>(inspect())
        assertEquals(1, calls.size)
    }
}

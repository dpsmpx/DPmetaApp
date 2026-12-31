package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextBinding
import com.dpsmpx.dpai.contexts.ContextPacket
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.ContextReference
import com.dpsmpx.dpai.contexts.ContextSelection
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.ApiContextEvidence.State
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ApiContextEvidenceTest {
    private val project = IdKinds.PROJECT.parse("prj_01J9ZQ3K8M7N6P5R4S3T2V1W0X").valueOrNull()!!
    private val binding = ContextBinding(project, "target:root", "chat:human", ContextProfile().revision)
    private val first = "a".repeat(40)
    private val next = "b".repeat(64)
    private val busy = Outcome.failure(DiagCode.WORKTREE_OWNED, "занят")
    private var head: Outcome<String?> = Outcome.success(first)
    private val files = mutableMapOf<String, String?>("AGENTS.md" to null, "a.kt" to "a".repeat(64))
    private val evidence = ApiContextEvidence(binding, { head }) { paths -> Outcome.success(paths.associateWith { files[it] }) }

    private fun packet(initial: Boolean = true, during: () -> Unit = {}) = evidence.packet(initial) { commit ->
        val refs = files.map { (path, hash) -> ContextReference(path, hash, "file:$path") }
        during()
        Outcome.success(ContextPacket(binding, ContextSelection(emptyList(), emptyList()), refs, emptyList(), commit))
    }

    @Test fun busyControllerCannotEraseKnownHeadOrAuthorizeAnUncheckedCommand() {
        assertTrue(packet().isSuccess)
        head = busy
        assertEquals(State.UNVERIFIED, evidence.check().valueOrNull())
        assertEquals(first, evidence.commit)
        assertIs<Outcome.Failure>(evidence.authorizeAction())
        head = Outcome.success(first)
        assertEquals(State.CURRENT, evidence.check().valueOrNull())
        assertTrue(evidence.authorizeAction().isSuccess)
        assertTrue(evidence.incomplete)
        head = Outcome.success(next)
        assertEquals(State.CHANGED, evidence.check().valueOrNull())
    }

    @Test fun unavailableGitDoesNotHideFileChangesOrMasqueradeAsAnUnbornBranch() {
        head = busy
        assertTrue(packet().isSuccess)
        assertFalse(evidence.known)
        files["AGENTS.md"] = next
        assertEquals(State.CHANGED, evidence.check().valueOrNull())
        assertTrue(packet().isSuccess)
        head = Outcome.success(null)
        assertEquals(State.CHANGED, evidence.check().valueOrNull())
        assertTrue(packet().isSuccess)
        assertTrue(evidence.known)
        assertTrue(evidence.authorizeAction().isSuccess)
        head = Outcome.success(first)
        assertEquals(State.CHANGED, evidence.check().valueOrNull())
    }

    @Test fun retryIsLocalAndBoundedAndAnExtensionCannotHideDrift() {
        var builds = 0
        assertTrue(packet { builds++; head = Outcome.success(next) }.isSuccess)
        assertEquals(2, builds)
        assertEquals(next, evidence.commit)
        head = Outcome.success(first)
        assertTrue(packet(initial = false).isSuccess)
        assertEquals(next, evidence.commit)
        assertIs<Outcome.Failure>(evidence.authorizeAction())
        assertTrue(packet().isSuccess)
        assertEquals(State.CURRENT, evidence.check().valueOrNull())
        builds = 0
        assertIs<Outcome.Failure>(packet { files["a.kt"] = if (++builds == 1) next else null })
        assertEquals(2, builds)
    }

    @Test fun rereadCannotSilentlyRevalidateStaleInputAndOwnEditsStayUsable() {
        assertTrue(packet().isSuccess)
        files["a.kt"] = next
        evidence.observe(mapOf("a.kt" to next))
        assertIs<Outcome.Failure>(evidence.authorizeAction())
        assertTrue(packet().isSuccess)
        files["a.kt"] = null
        evidence.observe(mapOf("a.kt" to null), ownChange = true)
        assertTrue(evidence.authorizeAction().isSuccess)
        files["a.kt"] = next
        assertEquals(State.CHANGED, evidence.check().valueOrNull())
    }

    @Test fun mixedPacketsRespectTheChatLogLimitAndNeverMaskRevocation() {
        assertTrue(packet().isSuccess)
        evidence.observe((1..150).associate { "src/f$it" to null })
        assertEquals(128, evidence.sources.size)
        assertTrue(evidence.incomplete)
        head = Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "доступ отозван")
        assertEquals(head.errors, evidence.check().errors)
        assertEquals(head.errors, packet().errors)
    }
}

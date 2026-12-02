package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiBackend
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import java.nio.file.Path
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ApiTaskRunStoreTest {
    @TempDir lateinit var dir: Path
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(228))
    private val identity = ApiTaskRunIdentity(ids.next(IdKinds.PROJECT), ids.next(IdKinds.TASK),
        ids.next(IdKinds.SESSION), ids.next(IdKinds.WORKTREE), ids.next(IdKinds.TARGET),
        AiModelRef(AiBackend.OPENAI_API, "model", ids.next(IdKinds.ACCOUNT), "https://api.example.org/v1"), "a".repeat(64))

    private fun store() = ApiTaskRunStore(DocumentStore(NioVfs(dir), "runs"))

    @Test fun interruptedRunSurvivesReopeningAndCannotBeStartedTwice() {
        assertIs<Outcome.Success<*>>(store().begin(identity))
        assertEquals(ApiTaskRunRecord(identity, ApiTaskRunPhase.STARTED), store().read(identity.session).valueOrNull())
        assertIs<Outcome.Failure>(store().begin(identity))
        assertIs<Outcome.Failure>(store().settle(identity.copy(bindingHash = "b".repeat(64)), null))
        assertIs<Outcome.Success<*>>(store().settle(identity, DiagCode.CANCELLED_BY_USER))
        assertEquals(ApiTaskRunRecord(identity, ApiTaskRunPhase.RECONCILE, DiagCode.CANCELLED_BY_USER), store().read(identity.session).valueOrNull())
        assertIs<Outcome.Failure>(store().settle(identity, null))
        assertIs<Outcome.Failure>(store().begin(identity))
    }

    @Test fun recoveredOlderVersionNeverAuthorizesReplayOrCompletion() {
        assertIs<Outcome.Success<*>>(store().begin(identity))
        assertIs<Outcome.Success<*>>(store().settle(identity, null))
        assertEquals(ApiTaskRunPhase.REPORTED, store().read(identity.session).valueOrNull()!!.phase)
        dir.resolve("runs/api-run-" + identity.session.value.lowercase()).toFile().writeText("broken")
        assertIs<Outcome.Failure>(store().read(identity.session))
        assertIs<Outcome.Failure>(store().begin(identity))
        assertIs<Outcome.Failure>(store().settle(identity, null))
    }
}

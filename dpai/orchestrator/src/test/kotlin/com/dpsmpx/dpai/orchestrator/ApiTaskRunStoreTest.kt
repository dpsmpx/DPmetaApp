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
import com.dpsmpx.dpai.verification.VerificationReport
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.verification.Verdict
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonNumber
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

    @Test fun anotherSessionCannotBypassTaskFenceAfterRestart() {
        assertIs<Outcome.Success<*>>(store().begin(identity))
        val next = identity.copy(session = ids.next(IdKinds.SESSION))
        assertIs<Outcome.Failure>(store().begin(next))
        assertEquals(ApiTaskRunRecord(identity, ApiTaskRunPhase.STARTED), store().readTask(identity.task).valueOrNull())
        assertIs<Outcome.Success<*>>(store().settle(identity, null))
        assertEquals(ApiTaskRunPhase.REPORTED, store().readTask(identity.task).valueOrNull()!!.phase)
        assertIs<Outcome.Failure>(store().begin(next))
        assertIs<Outcome.Success<*>>(store().begin(next.copy(task = ids.next(IdKinds.TASK))))
    }

    @Test fun failureBetweenTaskMarkerAndSessionWriteBlocksNewSession() {
        val raw = NioVfs(dir)
        val failing = object : com.dpsmpx.dpai.storage.vfs.Vfs by raw {
            override fun write(path: String, bytes: ByteArray) {
                if (path.contains("api-run-")) throw java.io.IOException("simulated failure")
                raw.write(path, bytes)
            }
        }
        val broken = ApiTaskRunStore(DocumentStore(failing, "runs"))
        assertIs<Outcome.Failure>(broken.begin(identity))
        assertEquals(null, store().read(identity.session).valueOrNull())
        assertIs<Outcome.Failure>(store().readTask(identity.task))
        assertIs<Outcome.Failure>(store().begin(identity.copy(session = ids.next(IdKinds.SESSION))))
    }

    @Test fun verificationReceiptSurvivesRestartAndRetainsExactVerdict() {
        val run = identity.copy(baseHead = "c".repeat(40))
        val fingerprint = "e".repeat(64)
        assertIs<Outcome.Success<*>>(store().begin(run))
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint))
        assertIs<Outcome.Success<*>>(store().settle(run, null))
        assertEquals(null, assertIs<Outcome.Success<ApiTaskVerificationReceipt?>>(store().readVerification(run, fingerprint)).value)
        val report = VerificationReport(run.project, VerifyLevel.FULL, run.baseHead, emptyList(), Verdict.INCOMPLETE, emptyList())
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint))
        assertEquals(ApiTaskVerificationReceipt(run, report.level, report.verdict, report.hash.hex, fingerprint), store().readVerification(run, fingerprint).valueOrNull())
        assertIs<Outcome.Failure>(store().readVerification(run.copy(bindingHash = "b".repeat(64)), fingerprint))
        assertIs<Outcome.Failure>(store().recordVerification(run, report.copy(commit = "d".repeat(40)), fingerprint))
        assertIs<Outcome.Failure>(store().readVerification(run, "f".repeat(64)))
        assertIs<Outcome.Failure>(store().readVerification(run, "invalid"))
        assertEquals(Verdict.INCOMPLETE, store().readVerification(run, fingerprint).valueOrNull()?.verdict)
        assertIs<Outcome.Failure>(store().begin(run.copy(session = ids.next(IdKinds.SESSION))))
    }

    @Test fun restoredVerificationReceiptDoesNotAuthorizeResult() {
        val run = identity.copy(baseHead = "c".repeat(40))
        val fingerprint = "e".repeat(64)
        assertIs<Outcome.Success<*>>(store().begin(run))
        assertIs<Outcome.Success<*>>(store().settle(run, null))
        val report = VerificationReport(run.project, VerifyLevel.FULL, run.baseHead, emptyList(), Verdict.INCOMPLETE, emptyList())
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint))
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report.copy(level = VerifyLevel.NORMAL), fingerprint))
        dir.resolve("runs/api-verify-" + run.session.value.lowercase()).toFile().writeText("broken")
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint))
        assertIs<Outcome.Failure>(store().begin(run.copy(session = ids.next(IdKinds.SESSION))))
    }

    @Test fun oldReceiptWithoutFingerprintRequiresNewVerification() {
        val run = identity.copy(baseHead = "c".repeat(40))
        val fingerprint = "e".repeat(64)
        assertIs<Outcome.Success<*>>(store().begin(run))
        assertIs<Outcome.Success<*>>(store().settle(run, null))
        val report = VerificationReport(run.project, VerifyLevel.FULL, run.baseHead, emptyList(), Verdict.INCOMPLETE, emptyList())
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint))
        val docs = DocumentStore(NioVfs(dir), "runs")
        val key = "api-verify-" + run.session.value.lowercase()
        val latest = docs.read(key).valueOrNull()!!.content
        val old = JsonObject((latest.fields - "fingerprint") + ("version" to JsonNumber.of(1)))
        assertIs<Outcome.Success<*>>(docs.write(key, old))
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint))
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint))
        assertEquals(fingerprint, store().readVerification(run, fingerprint).valueOrNull()?.fingerprint)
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

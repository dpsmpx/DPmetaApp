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
        val profileHash = "9".repeat(64)
        assertIs<Outcome.Success<*>>(store().begin(run))
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint, profileHash))
        assertIs<Outcome.Success<*>>(store().settle(run, null))
        assertEquals(null, assertIs<Outcome.Success<ApiTaskVerificationReceipt?>>(store().readVerification(run, fingerprint, profileHash)).value)
        val report = VerificationReport(run.project, VerifyLevel.FULL, run.baseHead, emptyList(), Verdict.INCOMPLETE, emptyList())
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint, profileHash))
        assertEquals(ApiTaskVerificationReceipt(run, report.level, report.verdict, report.hash.hex, fingerprint, profileHash), store().readVerification(run, fingerprint, profileHash).valueOrNull())
        assertIs<Outcome.Failure>(store().readVerification(run.copy(bindingHash = "b".repeat(64)), fingerprint, profileHash))
        assertIs<Outcome.Failure>(store().recordVerification(run, report.copy(commit = "d".repeat(40)), fingerprint, profileHash))
        assertIs<Outcome.Failure>(store().readVerification(run, "f".repeat(64), profileHash))
        assertIs<Outcome.Failure>(store().readVerification(run, "invalid", profileHash))
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint, "8".repeat(64)))
        assertEquals(Verdict.INCOMPLETE, store().readVerification(run, fingerprint, profileHash).valueOrNull()?.verdict)
        assertIs<Outcome.Failure>(store().begin(run.copy(session = ids.next(IdKinds.SESSION))))
    }

    @Test fun acceptancePinsOnePassedReceiptAndCommitAcrossRestart() {
        val run = identity.copy(baseHead = "c".repeat(40))
        val fingerprint = "e".repeat(64)
        val profileHash = "9".repeat(64)
        val report = VerificationReport(run.project, VerifyLevel.FULL, run.baseHead, emptyList(), Verdict.PASSED, emptyList())
        val receipt = ApiTaskVerificationReceipt(run, report.level, report.verdict, report.hash.hex, fingerprint, profileHash)
        val intent = ApiTaskAcceptanceIntent(receipt, "task/api", "d".repeat(40), "f".repeat(40))
        assertIs<Outcome.Success<*>>(store().begin(run))
        assertIs<Outcome.Failure>(store().beginAcceptance(intent))
        assertIs<Outcome.Success<*>>(store().settle(run, null))
        assertIs<Outcome.Failure>(store().beginAcceptance(intent))
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint, profileHash))
        assertIs<Outcome.Failure>(store().beginAcceptance(intent.copy(receipt = receipt.copy(reportHash = "0".repeat(64)))))
        val raw = NioVfs(dir)
        val failing = object : com.dpsmpx.dpai.storage.vfs.Vfs by raw {
            override fun write(path: String, bytes: ByteArray) {
                if (path.contains("api-accept-")) throw java.io.IOException("simulated failure")
                raw.write(path, bytes)
            }
        }
        assertIs<Outcome.Failure>(ApiTaskRunStore(DocumentStore(failing, "runs")).beginAcceptance(intent))
        assertEquals(null, store().readAcceptance(run).valueOrNull())
        assertIs<Outcome.Success<*>>(store().beginAcceptance(intent))
        assertEquals(intent, store().readAcceptance(run).valueOrNull())
        assertIs<Outcome.Success<*>>(store().beginAcceptance(intent))
        assertIs<Outcome.Failure>(store().beginAcceptance(intent.copy(commitHash = "b".repeat(40))))
        assertIs<Outcome.Failure>(store().invalidateVerification(run))
        assertIs<Outcome.Failure>(store().recordVerification(run, report, fingerprint, profileHash))
        assertIs<Outcome.Failure>(store().begin(run.copy(session = ids.next(IdKinds.SESSION))))
        assertIs<Outcome.Failure>(store().clearCancelledTaskFence(run))
        dir.resolve("runs/api-accept-" + run.session.value.lowercase()).toFile().writeText("broken")
        assertIs<Outcome.Failure>(store().readAcceptance(run))
        assertIs<Outcome.Failure>(store().beginAcceptance(intent))
        assertIs<Outcome.Failure>(store().invalidateVerification(run))
    }

    @Test fun interruptedReverificationNeverResurrectsPreviousPassedReceipt() {
        val run = identity.copy(baseHead = "c".repeat(40))
        val fingerprint = "e".repeat(64)
        val profileHash = "9".repeat(64)
        assertIs<Outcome.Success<*>>(store().begin(run))
        assertIs<Outcome.Failure>(store().invalidateVerification(run))
        assertIs<Outcome.Success<*>>(store().settle(run, null))
        val report = VerificationReport(run.project, VerifyLevel.FULL, run.baseHead, emptyList(), Verdict.PASSED, emptyList())
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint, profileHash))
        assertEquals(Verdict.PASSED, store().readVerification(run, fingerprint, profileHash).valueOrNull()?.verdict)
        assertIs<Outcome.Failure>(store().invalidateVerification(run.copy(bindingHash = "b".repeat(64))))
        assertIs<Outcome.Success<*>>(store().invalidateVerification(run))
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint, profileHash))
        // Потеря новой записи не должна разрешить принятие её PASSED-предшественника.
        dir.resolve("runs/api-verify-" + run.session.value.lowercase()).toFile().writeText("broken")
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint, profileHash))
        assertIs<Outcome.Success<*>>(store().invalidateVerification(run))
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint, profileHash))
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report.copy(verdict = Verdict.INCOMPLETE), fingerprint, profileHash))
        assertEquals(Verdict.INCOMPLETE, store().readVerification(run, fingerprint, profileHash).valueOrNull()?.verdict)
    }

    @Test fun restoredVerificationReceiptDoesNotAuthorizeResult() {
        val run = identity.copy(baseHead = "c".repeat(40))
        val fingerprint = "e".repeat(64)
        val profileHash = "9".repeat(64)
        assertIs<Outcome.Success<*>>(store().begin(run))
        assertIs<Outcome.Success<*>>(store().settle(run, null))
        val report = VerificationReport(run.project, VerifyLevel.FULL, run.baseHead, emptyList(), Verdict.INCOMPLETE, emptyList())
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint, profileHash))
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report.copy(level = VerifyLevel.NORMAL), fingerprint, profileHash))
        dir.resolve("runs/api-verify-" + run.session.value.lowercase()).toFile().writeText("broken")
        assertIs<Outcome.Failure>(store().readVerification(run, fingerprint, profileHash))
        assertIs<Outcome.Failure>(store().begin(run.copy(session = ids.next(IdKinds.SESSION))))
    }

    @Test fun oldReceiptWithoutFingerprintRequiresNewVerification() {
        val run = identity.copy(baseHead = "c".repeat(40))
        val fingerprint = "e".repeat(64)
        val profileHash = "9".repeat(64)
        assertIs<Outcome.Success<*>>(store().begin(run))
        assertIs<Outcome.Success<*>>(store().settle(run, null))
        val report = VerificationReport(run.project, VerifyLevel.FULL, run.baseHead, emptyList(), Verdict.INCOMPLETE, emptyList())
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint, profileHash))
        val docs = DocumentStore(NioVfs(dir), "runs")
        val key = "api-verify-" + run.session.value.lowercase()
        val latest = docs.read(key).valueOrNull()!!.content
        for (version in listOf(1, 2)) {
            val fields = if (version == 1) latest.fields - "fingerprint" - "profileHash" else latest.fields - "profileHash"
            val old = JsonObject(fields + ("version" to JsonNumber.of(version)))
            assertIs<Outcome.Success<*>>(docs.write(key, old))
            assertIs<Outcome.Failure>(store().readVerification(run, fingerprint, profileHash))
        }
        assertIs<Outcome.Success<*>>(store().recordVerification(run, report, fingerprint, profileHash))
        assertEquals(fingerprint, store().readVerification(run, fingerprint, profileHash).valueOrNull()?.fingerprint)
    }

    @Test fun profileHashBindsExactOrderedStepsAndLevel() {
        val first = com.dpsmpx.dpai.verification.VerifyStep("first", listOf("check", "--strict"))
        val second = com.dpsmpx.dpai.verification.VerifyStep("second", listOf("test"))
        val steps = listOf(first, second)
        fun hash(items: List<com.dpsmpx.dpai.verification.VerifyStep>, level: VerifyLevel = VerifyLevel.FULL) =
            apiVerificationProfileHash(identity.project, level, items)
        val original = hash(steps)
        assertEquals(original, hash(steps.toList()))
        for (other in listOf(steps.reversed(), listOf(first.copy(command = listOf("check")), second),
            listOf(first.copy(required = false), second), listOf(first.copy(timeout = kotlin.time.Duration.ZERO), second),
            listOf(first.copy(name = "other"), second))) {
            kotlin.test.assertNotEquals(original, hash(other))
        }
        kotlin.test.assertNotEquals(original, hash(steps, VerifyLevel.NORMAL))
    }

    @Test fun unsentCancellationFencesLateBeginWithoutOverwritingExistingIntent() {
        val run = identity.copy(baseHead = "c".repeat(40))
        assertIs<Outcome.Failure>(store().recordUnsentCancellation(identity))
        assertIs<Outcome.Success<*>>(store().recordUnsentCancellation(run))
        val expected = ApiTaskRunRecord(run, ApiTaskRunPhase.RECONCILE, DiagCode.CANCELLED_BY_USER)
        assertEquals(expected, store().readTask(run.task).valueOrNull())
        assertIs<Outcome.Failure>(store().begin(run))
        assertIs<Outcome.Failure>(store().recordUnsentCancellation(run))
        assertIs<Outcome.Success<*>>(store().clearCancelledTaskFence(run))
        assertIs<Outcome.Failure>(store().begin(run))
        val next = run.copy(session = ids.next(IdKinds.SESSION))
        assertIs<Outcome.Success<*>>(store().begin(next))
        assertIs<Outcome.Failure>(store().recordUnsentCancellation(next))
        assertEquals(ApiTaskRunPhase.STARTED, store().readTask(next.task).valueOrNull()!!.phase)
    }

    @Test fun onlyConfirmedCancellationCanClearTaskFenceAndSessionIsNeverReplayed() {
        assertIs<Outcome.Success<*>>(store().begin(identity))
        assertIs<Outcome.Failure>(store().clearCancelledTaskFence(identity))
        assertIs<Outcome.Success<*>>(store().settle(identity, DiagCode.CANCELLED_BY_USER))
        assertIs<Outcome.Failure>(store().clearCancelledTaskFence(identity.copy(bindingHash = "b".repeat(64))))
        assertIs<Outcome.Success<*>>(store().clearCancelledTaskFence(identity))
        assertEquals(null, store().readTask(identity.task).valueOrNull())
        assertEquals(ApiTaskRunRecord(identity, ApiTaskRunPhase.RECONCILE, DiagCode.CANCELLED_BY_USER),
            store().read(identity.session).valueOrNull())
        assertIs<Outcome.Success<*>>(store().clearCancelledTaskFence(identity))
        assertIs<Outcome.Failure>(store().begin(identity))
        val next = identity.copy(session = ids.next(IdKinds.SESSION))
        assertIs<Outcome.Success<*>>(store().begin(next))
        assertIs<Outcome.Success<*>>(store().settle(next, null))
        assertIs<Outcome.Failure>(store().clearCancelledTaskFence(next))
        assertIs<Outcome.Failure>(store().clearCancelledTaskFence(identity))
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

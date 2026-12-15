package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiBackend
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.git.Worktree
import com.dpsmpx.dpai.verification.Verdict
import com.dpsmpx.dpai.verification.VerifyLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ApiRecoveryFenceTest {
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(420))
    private val identity = ApiTaskRunIdentity(ids.next(IdKinds.PROJECT), ids.next(IdKinds.TASK),
        ids.next(IdKinds.SESSION), ids.next(IdKinds.WORKTREE), ids.next(IdKinds.TARGET),
        AiModelRef(AiBackend.OPENAI_API, "model", ids.next(IdKinds.ACCOUNT), "https://api.example.org/v1"),
        "a".repeat(64), baseHead = "b".repeat(40))
    private val tree = Worktree(identity.tree, ids.next(IdKinds.REPOSITORY), "/work", "task/api", identity.session)

    @Test fun noMarkerDoesNotReadTreeOrAcceptance() {
        assertNull(ApiRecoveryFence.reason(Outcome.success(null), { error("no tree lookup") },
            identity.target, { error("no acceptance lookup") }))
    }

    @Test fun damagedMarkerFailsClosedWithoutReadingOtherState() {
        assertEquals("API-задача требует сверки: damaged",
            ApiRecoveryFence.reason(Outcome.failure(DiagCode.STORAGE_CORRUPTED, "damaged"),
                { error("no tree lookup") }, identity.target, { error("no acceptance lookup") }))
    }

    @Test fun mismatchedBindingAlwaysPrecedesAcceptanceLookup() {
        val record = ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED)
        for (invalid in listOf(null, tree.copy(id = ids.next(IdKinds.WORKTREE)), tree.copy(owner = null),
            tree.copy(owner = ids.next(IdKinds.SESSION)), tree.copy(removed = true))) {
            assertEquals("API-задача требует сверки привязки рабочего дерева",
                ApiRecoveryFence.reason(Outcome.success(record), { invalid }, identity.target, { error("no acceptance lookup") }))
        }
        for (target in listOf(null, ids.next(IdKinds.TARGET))) {
            assertEquals("API-задача требует сверки привязки рабочего дерева",
                ApiRecoveryFence.reason(Outcome.success(record), { tree }, target, { error("no acceptance lookup") }))
        }
    }

    @Test fun unresolvedPhasesRemainBlockedAndDoNotReadAcceptance() {
        val cases = listOf(
            ApiTaskRunRecord(identity, ApiTaskRunPhase.PREPARED) to "дерево подготовлено, запрос не отправлен",
            ApiTaskRunRecord(identity, ApiTaskRunPhase.STARTED) to "исход API-хода не подтверждён; требуется сверка",
            ApiTaskRunRecord(identity, ApiTaskRunPhase.RECONCILE, DiagCode.CANCELLED_BY_USER) to "API-ход прерван; требуется сверка рабочего дерева",
        )
        for ((record, expected) in cases) assertEquals(expected,
            ApiRecoveryFence.reason(Outcome.success(record), { tree }, identity.target, { error("no acceptance lookup") }))
    }

    @Test fun reportedRunReadsExactIdentityOnceAndStillRequiresVerification() {
        val record = ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED)
        var calls = 0
        assertEquals("API-модель ответила; требуется штатная проверка",
            ApiRecoveryFence.reason(Outcome.success(record), { tree }, identity.target) {
                calls++
                assertEquals(identity, it)
                Outcome.success(null)
            })
        assertEquals(1, calls)
    }

    @Test fun corruptAcceptanceAndPreparedCommitDoNotReleaseFence() {
        val record = ApiTaskRunRecord(identity, ApiTaskRunPhase.REPORTED)
        assertEquals("API-задача требует сверки намерения принятия: damaged",
            ApiRecoveryFence.reason(Outcome.success(record), { tree }, identity.target) {
                Outcome.failure(DiagCode.STORAGE_CORRUPTED, "damaged")
            })
        val receipt = ApiTaskVerificationReceipt(identity, VerifyLevel.FULL, Verdict.PASSED,
            "c".repeat(64), "d".repeat(64), "e".repeat(64))
        val intent = ApiTaskAcceptanceIntent(receipt, tree.branch, "c".repeat(40), "d".repeat(40))
        for (gates in listOf(false, true)) assertEquals("API-коммит подготовлен; требуется сверка принятия",
            ApiRecoveryFence.reason(Outcome.success(record), { tree }, identity.target) {
                assertEquals(identity, it)
                Outcome.success(intent.copy(gatesPassed = gates))
            })
    }
}

package com.dpsmpx.dpai.monitoring

import com.dpsmpx.dpai.accounts.AiBackend
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.tasks.TaskEconomy
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import com.dpsmpx.dpai.core.ids.ProviderSessionId
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.sessions.SessionRecord
import com.dpsmpx.dpai.sessions.UsageTotals
import kotlin.test.assertTrue

class TaskQuotaTest {
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(91))
    private val task = ids.next(IdKinds.TASK)
    private val otherTask = ids.next(IdKinds.TASK)
    private val backend = AiBackend.ANTHROPIC_API
    private val local = QuotaUsage(task, "session", "a", backend, 4, 800)
    private val remote = QuotaUsage(otherTask, "another", "a", backend, 2, 200)

    @Test
    fun keepsExpertReserveAndHonorsIndependentScopes() {
        fun allowed(policy: TaskEconomy, expert: Boolean = false, input: Long = 0, account: String = "a") =
            TaskQuota.allow(policy, task, "session", account, backend, expert, listOf(local), { listOf(remote) }, input).isSuccess

        assertFalse(allowed(TaskEconomy(taskCalls = 5, auditReserve = 1)))
        assertTrue(allowed(TaskEconomy(taskCalls = 5, auditReserve = 1), expert = true))
        assertFalse(allowed(TaskEconomy(sessionCalls = 4)))
        assertFalse(allowed(TaskEconomy(projectCalls = 4)))
        assertTrue(allowed(TaskEconomy(projectCalls = 5)))
        assertFalse(allowed(TaskEconomy(accountCalls = 6)))
        assertTrue(allowed(TaskEconomy(accountCalls = 6), account = "b"))
        assertFalse(allowed(TaskEconomy(providerCalls = 6), account = "b"))
        assertTrue(allowed(TaskEconomy(taskTokens = 900), input = 100))
        assertFalse(allowed(TaskEconomy(taskTokens = 900), input = 101))
    }

    private fun allowed(
        policy: TaskEconomy,
        own: List<QuotaUsage> = listOf(local),
        nearby: List<QuotaUsage> = emptyList(),
        session: String? = "session",
        account: String? = "a",
        provider: AiBackend? = backend,
        input: Long = 0,
    ) = TaskQuota.allow(policy, task, session, account, provider, false, own, { nearby }, input).isSuccess

    @Test
    fun negativeInputCannotIncreaseRemainingBudget() {
        assertFalse(allowed(TaskEconomy(taskTokens = 900), input = -1))
        assertFalse(allowed(TaskEconomy.DEFAULT, input = Long.MIN_VALUE))
    }

    @Test
    fun corruptCallCounterCannotFreeBudget() {
        val records = listOf(local.copy(calls = -4), local.copy(calls = 4))
        assertFalse(allowed(TaskEconomy(taskCalls = 4), own = records))
    }

    @Test
    fun corruptTokenCounterCannotFreeBudget() {
        val records = listOf(local.copy(tokens = -800), local)
        assertFalse(allowed(TaskEconomy(projectTokens = 800), own = records))
    }

    @Test
    fun unknownCurrentAccountCannotBypassAccountLimit() {
        for (account in listOf(null, "", " ")) {
            assertFalse(allowed(TaskEconomy(accountCalls = 100), account = account))
        }
        assertTrue(allowed(TaskEconomy(projectCalls = 100), account = null))
    }

    @Test
    fun unknownCurrentProviderCannotBypassProviderLimit() {
        assertFalse(allowed(TaskEconomy(providerCalls = 100), provider = null))
        assertTrue(allowed(TaskEconomy(projectCalls = 100), provider = null))
    }

    @Test
    fun historicalUnknownAccountIsCountedConservatively() {
        for (account in listOf(null, "", " ")) {
            assertFalse(allowed(TaskEconomy(accountCalls = 6), nearby = listOf(remote.copy(account = account))))
        }
        assertTrue(allowed(TaskEconomy(accountCalls = 6), nearby = listOf(remote.copy(account = "b"))))
    }

    @Test
    fun historicalUnknownProviderIsCountedConservatively() {
        assertFalse(allowed(TaskEconomy(providerCalls = 6), nearby = listOf(remote.copy(backend = null))))
    }

    @Test
    fun exhaustedLocalBudgetDoesNotReadNeighbours() {
        var queried = false
        val result = TaskQuota.allow(TaskEconomy(taskCalls = 4, accountCalls = 100), task, "session", "a", backend,
            false, listOf(local), { queried = true; listOf(remote) })
        assertFalse(result.isSuccess)
        assertFalse(queried)
    }

    @Test
    fun resumedSessionAggregatesAcrossRecordsWithoutCountingAnotherTask() {
        val records = listOf(local.copy(calls = 2), local.copy(calls = 2), remote.copy(session = "session", calls = 100))
        assertFalse(allowed(TaskEconomy(sessionCalls = 4), own = records))
        assertTrue(allowed(TaskEconomy(sessionCalls = 5), own = records))
        assertTrue(allowed(TaskEconomy(sessionCalls = 1), own = records, session = null))
    }

    private fun record(turn: Int, usage: UsageTotals): SessionRecord {
        val now = ManualClock().now()
        return SessionRecord(ids.next(IdKinds.SESSION), "quota", task, ids.next(IdKinds.ACCOUNT), ids.next(IdKinds.SUBSCRIPTION),
            ids.next(IdKinds.TARGET), "/config", ProviderSessionId.newUuid(RandomSource.seeded(92)), null,
            createdAt = now, updatedAt = now, turn = turn, usage = usage)
    }

    @Test
    fun unsettledIntentCountsAndSettledUsageIsNotCountedTwice() {
        val pending = record(3, UsageTotals(turns = 1, unknownTurns = 1))
        assertEquals(3L, QuotaUsage.of(pending, Executor.CLAUDE).calls)
        val settled = pending.copy(usage = UsageTotals(turns = 2, unknownTurns = 1))
        assertEquals(3L, QuotaUsage.of(settled, Executor.CLAUDE).calls)
    }

    @Test
    fun restoredCallCountsDoNotOverflowInt() {
        val usage = UsageTotals(turns = Int.MAX_VALUE, unknownTurns = Int.MAX_VALUE)
        val restored = QuotaUsage.of(record(Int.MAX_VALUE, usage), Executor.CLAUDE)
        assertEquals(2L * Int.MAX_VALUE, restored.calls)
        assertFalse(allowed(TaskEconomy(taskCalls = Int.MAX_VALUE.toLong()), own = listOf(restored)))
    }

    @Test
    fun negativeRestoredCounterIsRejectedAtAdmission() {
        val restored = QuotaUsage.of(record(1, UsageTotals(turns = -1)), Executor.CLAUDE)
        assertFalse(allowed(TaskEconomy(taskCalls = 10), own = listOf(restored)))
    }

    @Test
    fun largeTokenCountersDoNotWrapRemainingBudget() {
        val records = listOf(local.copy(tokens = Long.MAX_VALUE - 1), local.copy(tokens = 1))
        assertFalse(allowed(TaskEconomy(taskTokens = Long.MAX_VALUE), own = records))
        assertTrue(allowed(TaskEconomy(taskTokens = Long.MAX_VALUE), own = records.take(1), input = 1))
        assertFalse(allowed(TaskEconomy(taskTokens = Long.MAX_VALUE), own = records.take(1), input = 2))
    }
}

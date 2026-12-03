package com.dpsmpx.dpai.monitoring

import com.dpsmpx.dpai.accounts.AiBackend
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.tasks.TaskEconomy
import kotlin.test.Test
import kotlin.test.assertFalse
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
}

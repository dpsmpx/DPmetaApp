package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class QueueSnapshotsTest {
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(19))
    private val queue = QueueSnapshots()
    private val task = ids.next(IdKinds.TASK)
    private val messages = listOf(QueuedMessage("продолжай", Timestamp(1)))

    @Test
    fun blockedMessagesAreOnlyUsedForReconciliation() {
        queue.publish(task, messages)
        val review = QueueRecoveryReview("v1", messages)
        assertTrue(queue.block(task, "повреждение", review))
        assertTrue(queue.unavailable(task))
        assertEquals(messages, queue.cached(task))
        assertEquals(review, queue.recovery(task))
        assertTrue(queue.visible(task).isEmpty())
        assertTrue(queue.readyTasks().isEmpty())
        assertFalse(queue.block(task, "повреждение", null))
        assertNull(queue.recovery(task))
        queue.publish(task, emptyList())
        assertFalse(queue.unavailable(task))
        assertEquals(emptyList(), queue.cached(task))
        assertTrue(queue.readyTasks().isEmpty())
    }

    @Test
    fun firstReadFailureKeepsUnknownBaselineAndDoesNotBlockOtherTasks() {
        val other = ids.next(IdKinds.TASK)
        queue.block(task, "чтение", null)
        assertNull(queue.cached(task))
        queue.publish(other, messages)
        assertEquals(listOf(other), queue.readyTasks())
        queue.publish(task, messages)
        assertEquals(listOf(other, task).sortedBy { it.value }, queue.readyTasks())
        assertEquals(messages, queue.visible(task))
    }
}

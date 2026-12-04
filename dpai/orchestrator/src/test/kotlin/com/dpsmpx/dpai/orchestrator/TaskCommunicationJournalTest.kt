package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.AgentMessageStatus
import com.dpsmpx.dpai.contexts.AgentMessageType
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.events.EventType
import com.dpsmpx.dpai.core.events.StreamRef
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.operation.OperationStatus
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.orchestrator.commands.OperationRecord
import com.dpsmpx.dpai.orchestrator.tasks.TaskPlanRecord
import com.dpsmpx.dpai.storage.journal.EventJournal
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.storage.vfs.Vfs
import com.dpsmpx.dpai.tasks.Priority
import com.dpsmpx.dpai.tasks.TaskEvent
import com.dpsmpx.dpai.tasks.TaskPolicy
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.jupiter.api.io.TempDir

class TaskCommunicationJournalTest {
    @Test
    fun historySkipsOlderSegmentsAfterCreationIsKnown(@TempDir dir: Path) {
        val disk = NioVfs(dir)
        val reads = mutableListOf<String>()
        val vfs = object : Vfs by disk {
            override fun read(path: String): ByteArray? {
                reads += path
                return disk.read(path)
            }
        }
        val path = "events.log"
        val journal = assertIs<Outcome.Success<EventJournal>>(EventJournal.open(vfs, path, segmentSize = 2)).value
        val clock = ManualClock()
        val ids = IdGenerator(clock, RandomSource.seeded(202))
        val events = EventRecorder(ids, clock)
        val project = ids.next(IdKinds.PROJECT)
        val task = ids.next(IdKinds.TASK)
        val other = ids.next(IdKinds.TASK)
        val fields = AgentMessageFields(AgentMessageType.IMPLEMENTATION_RESULT, AgentMessageStatus.REPORTED,
            data = JsonObject.of("summary" to JsonString("Изменение готово")))
        fun message(owner: StreamRef) = events.envelope(EventType.TASK_COMMUNICATION_RECORDED, owner, clock.now(), fields.json())
        val planned = TaskEvent.Created(task, "Проверка", "Цель", Priority.NORMAL, emptySet(), emptySet(), TaskPolicy(), clock.now())
        val operation = OperationRecord("plan", "add", OperationStatus.SUCCEEDED, task.value, null, clock.now())
        val creation = events.envelope(EventType.TASK_PLAN_CREATED, StreamRef.SYSTEM, clock.now(), TaskPlanRecord.payload(operation, listOf(planned)))
        val first = message(StreamRef.of(task))
        val second = message(StreamRef.of(task))
        val positions = assertIs<Outcome.Success<List<Long>>>(journal.appendAll(listOf(message(StreamRef.of(other)), message(StreamRef.of(other))))).value
        assertEquals(listOf(1L, 2L), positions)
        assertIs<Outcome.Success<List<Long>>>(journal.appendAll(listOf(creation, first)))
        assertIs<Outcome.Success<Long>>(journal.append(second))

        val communication = TaskCommunication(project, journal)
        fun page(before: Long? = null) = communication.page(task, emptyList(), emptyList(), before)
        reads.clear()
        assertEquals(listOf(first.id, second.id), page().valueOrNull()?.map { it.id })
        val old = "events.log.seg-000000000001"
        val relevant = "events.log.seg-000000000003"
        assertEquals(listOf(old, relevant), reads)
        reads.clear()

        assertEquals(listOf(first.id), page(before = 5).valueOrNull()?.map { it.id })
        assertEquals(emptyList(), page(before = 3).valueOrNull())
        assertEquals(listOf(relevant), reads)

        disk.delete(relevant)
        assertEquals(DiagCode.JOURNAL_CORRUPTED, assertIs<Outcome.Failure>(page()).errors.single().code)
    }
}

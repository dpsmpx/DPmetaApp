package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.AgentMessageStatus
import com.dpsmpx.dpai.contexts.AgentMessage
import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.agentMessageSource
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.security.Origin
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

    private class PacketFixture(dir: Path) {
        val clock = ManualClock()
        val ids = IdGenerator(clock, RandomSource.seeded(203))
        val project = ids.next(IdKinds.PROJECT)
        val task = ids.next(IdKinds.TASK)
        val journal = EventJournal.open(NioVfs(dir), "packet.log").valueOrNull()!!
        val communication = TaskCommunication(project, journal)

        fun message(revision: Long = 1, data: JsonObject = JsonObject.of("summary" to JsonString("готово"))) =
            AgentMessage(ids.next(IdKinds.EVENT), project, task, "orchestrator", "role:NEXT", revision,
                AgentMessage.correlationFor(task), clock.now(), AgentMessageType.IMPLEMENTATION_RESULT,
                AgentMessageStatus.REPORTED, Origin.ORCHESTRATOR, data, emptyList())

        fun size(messages: List<AgentMessage>) = CanonicalJson.write(JsonArray(messages.map(AgentMessage::json))).length

        fun scoped() = ContextProfile(mode = ContextMode.SCOPED, roots = listOf("src"))
    }

    @Test
    fun packetFitsExactJsonArrayBudget(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val message = f.message()
        val size = f.size(listOf(message))
        assertEquals(listOf(message), f.communication.packet(f.task, listOf(message), size))
        assertEquals(emptyList(), f.communication.packet(f.task, listOf(message), size - 1))
    }

    @Test
    fun packetCountsSeparators(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val messages = listOf(f.message(1), f.message(2))
        val size = f.size(messages)
        assertEquals(messages, f.communication.packet(f.task, messages, size))
        assertEquals(listOf(messages.last()), f.communication.packet(f.task, messages, size - 1))
    }

    @Test
    fun packetOrdersByJournalRevision(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val messages = listOf(f.message(3), f.message(1), f.message(2))
        assertEquals(messages.sortedBy { it.revision }, f.communication.packet(f.task, messages, 12000))
    }

    @Test
    fun packetDoesNotRepeatSameMessage(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val message = f.message()
        assertEquals(listOf(message), f.communication.packet(f.task, listOf(message, message), 12000))
    }

    @Test
    fun packetKeepsMostRecentTen(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val messages = (1L..12L).map { f.message(it) }
        assertEquals(messages.takeLast(10), f.communication.packet(f.task, messages.reversed(), 12000))
    }

    @Test
    fun packetRespectsProfileBudget(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val message = f.message(data = JsonObject.of("summary" to JsonString("x".repeat(1500))))
        assertEquals(emptyList(), f.communication.packet(f.task, listOf(message), 12000, profile = f.scoped().copy(maxChars = 1000)))
    }

    @Test
    fun restrictedPacketRejectsMalformedFileField(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val message = f.message(data = JsonObject.of("summary" to JsonString("готово"), "files" to JsonString("outside.txt")))
        assertEquals(emptyList(), f.communication.packet(f.task, listOf(message), 12000, profile = f.scoped()))
    }

    @Test
    fun restrictedPacketChecksEveryFileAndOrigin(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        fun withFiles(revision: Long, paths: List<String>) = f.message(revision, JsonObject.of(
            "summary" to JsonString("готово"), "files" to JsonArray(paths.map(::JsonString))))
        val safe = withFiles(1, listOf("src/a.kt"))
        val unsafe = withFiles(2, listOf("src/a.kt", "outside.txt"))
        val model = withFiles(3, listOf("src/b.kt")).copy(origin = Origin.MODEL)
        assertEquals(listOf(safe), f.communication.packet(f.task, listOf(safe, unsafe, model), 12000, profile = f.scoped()))
    }

    @Test
    fun agentSourceRejectsMixedTaskAndProject(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val first = f.message()
        val other = f.ids.next(IdKinds.TASK)
        val second = f.message(2)
        assertEquals(null, agentMessageSource(f.project, listOf(first, second.copy(task = other, correlation = AgentMessage.correlationFor(other)))))
        assertEquals(null, agentMessageSource(f.project, listOf(first, second.copy(project = f.ids.next(IdKinds.PROJECT)))))
    }

    @Test
    fun agentSourceRejectsDuplicatesAndNonIncreasingRevisions(@TempDir dir: Path) {
        val f = PacketFixture(dir)
        val first = f.message(1)
        val second = f.message(2)
        assertEquals(null, agentMessageSource(f.project, listOf(first, first)))
        assertEquals(null, agentMessageSource(f.project, listOf(second, first)))
        assertEquals(null, agentMessageSource(f.project, listOf(first, second.copy(revision = 1))))
        assertEquals(f.size(listOf(first, second)), agentMessageSource(f.project, listOf(first, second))?.content?.length)
    }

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

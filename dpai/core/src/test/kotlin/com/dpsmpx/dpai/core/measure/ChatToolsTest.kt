package com.dpsmpx.dpai.core.measure

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class ChatToolsTest {
    @Test fun durationCountsParallelIntervalsOnceAndKeepsEachResult() {
        val clock = ManualClock()
        val recording = ChatTools.Recorder(clock)
        val read = recording.begin("Read", "Чтение файла")
        clock.advance(10.milliseconds)
        val command = recording.begin("Bash", "Выполнение команды", command = true)
        clock.advance(20.milliseconds)
        recording.finish(read, ChatToolState.FINISHED, 58)
        assertNull(recording.snapshot()!!.elapsedMs)
        clock.advance(20.milliseconds)
        recording.finish(command, ChatToolState.FAILED, exitCode = 1)
        clock.advance(100.milliseconds)
        val captured = recording.snapshot()!!
        assertEquals(50L, captured.elapsedMs)
        assertEquals(70L, captured.sumMs)
        val input = javaClass.getResource("/chat/tools.json")!!.readText()
        val diagnostics = DiagnosticCollector()
        val stored = JsonFields.root(JsonParser().parse(input).valueOrNull()!!, diagnostics)!!.let(ChatTools::read)
        assertEquals(captured, stored)
        assertFalse(diagnostics.hasErrors)
        val work = ChatWork(ChatTokens(1000), 2000, captured)
        assertEquals(work, ChatWork.read(JsonFields.root(work.toJson(), diagnostics)!!))
        assertFalse(diagnostics.hasErrors)
    }

    @Test fun previewIsLimitedButHistoryRetainsCallsAndMasksSecrets() {
        val recording = ChatTools.Recorder()
        val token = "sk-ant-" + "api03-" + "A".repeat(40)
        repeat(70) {
            val call = recording.begin("Read", "$token\n")
            if (it != 0) recording.finish(call, ChatToolState.FINISHED, 0)
        }
        val partial = recording.snapshot(partial = true, maxRows = 20)!!
        assertEquals(70L, partial.tools)
        assertEquals(50L, partial.omitted)
        assertEquals(70L, recording.snapshot()!!.calls.size)
        assertNull(partial.elapsedMs)
        assertNull(partial.sumMs)
        assertEquals(ChatToolState.UNKNOWN, partial.calls.first().state)
        assertNull(partial.calls.first().resultBytes)
        assertEquals(0L, partial.calls[1].resultBytes)
        assertTrue(token !in partial.toJson().toString())
    }
}

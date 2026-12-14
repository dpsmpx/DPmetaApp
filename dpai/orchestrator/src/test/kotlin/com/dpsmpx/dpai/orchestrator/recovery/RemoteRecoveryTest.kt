package com.dpsmpx.dpai.orchestrator.recovery

import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.events.EventType
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.execution.agent.RunSpec
import com.dpsmpx.dpai.execution.agent.RunState
import com.dpsmpx.dpai.execution.claude.MockScenario
import com.dpsmpx.dpai.execution.process.LocalProcessHost
import com.dpsmpx.dpai.execution.process.OutputLine
import com.dpsmpx.dpai.execution.process.ProcessHost
import com.dpsmpx.dpai.execution.process.ProcessSpec
import com.dpsmpx.dpai.execution.process.RunningProcess
import com.dpsmpx.dpai.execution.process.run
import com.dpsmpx.dpai.execution.ssh.SshProcessHost
import com.dpsmpx.dpai.execution.target.SshEndpoint
import com.dpsmpx.dpai.execution.target.TargetPlatform
import com.dpsmpx.dpai.sessions.Sessions
import com.dpsmpx.dpai.testkit.RealTime
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir

/** Настоящие SSH, супервизор и журнал. Вместо платного вызова CLI процесс выводит тестовый протокол. */
class RemoteRecoveryTest {
    @TempDir lateinit var dir: Path

    private data class Target(val ssh: SshProcessHost, val agent: String, val h: RecoveryHarness,
                              val id: SessionId, val lines: String) {
        fun client() = AgentClient(ssh, listOf(agent), null, "ssh")

        fun command(vararg args: String): List<String> {
            val result = ssh.run(ProcessSpec(args.toList()), 20.seconds)
            val completed = requireNotNull(result.valueOrNull()) { result.diagnostics.toString() }
            assertTrue(completed.ok, completed.stderr.toString())
            return completed.stdout
        }
    }

    private fun target(): Target {
        val spec = System.getProperty("dpai.test.ssh")?.split(":", limit = 4)
        assumeTrue(spec?.getOrNull(2) == "posix", "нужен dpai.test.ssh (posix)")
        val (userHost, port, _, agent) = requireNotNull(spec)
        val endpoint = SshEndpoint.of(userHost.substringAfter('@'), userHost.substringBefore('@'), port.toInt(),
            System.getProperty("dpai.test.ssh.identity"), System.getProperty("dpai.test.ssh.knownHosts")).valueOrNull()!!
        val ssh = SshProcessHost(endpoint, TargetPlatform.POSIX, LocalProcessHost())
        val h = RecoveryHarness(dir, RandomSource.secure().nextLong())
        h.slots(1)
        val id = h.launch(MockScenario.SLOW_OUTPUT)
        h.pollAll()
        while (h.host.advance(id)) continue
        val lines = h.agent.events(id, 0, 100).valueOrNull()!!.events.filter { it.type == EventType.TARGET_PROCESS_OUTPUT }
            .joinToString("\n", postfix = "\n") { (it.payload["text"] as JsonString).value }
        h.host.reachable = false
        h.crash()
        return Target(ssh, agent, h, id, lines)
    }

    @Test fun disconnectDuringRemoteOutputResumesFromTheLastSequence() {
        val target = target()
        val id = target.id
        val client = target.client()
        val gate = target.command("mktemp", "-d", "/tmp/dpai-follow.XXXXXXXXXX").single()
        require(Regex("/tmp/dpai-follow[.][a-zA-Z0-9]{10}").matches(gate))
        var released = false
        var exited = false
        var channel: RunningProcess? = null
        try {
            // После первой строки ждём явного сигнала: тест не зависит от скорости SSH и JVM.
            val script = """IFS= read -r first && printf '%s\n' "${'$'}first" || exit 1
                |while test -d "${'$'}1"; do sleep 1; done
                |cat""".trimMargin()
            val started = client.start(id, RunSpec(listOf("sh", "-c", script, "turn", gate), stdin = target.lines, timeout = 120.seconds))
            assertTrue(started.isSuccess, started.diagnostics.toString())
            val output = CopyOnWriteArrayList<Pair<Long, String>>()
            fun follow(connection: AgentClient, after: Long): RunningProcess {
                val stream = connection.follow(id, after) { reply ->
                    for (event in reply.valueOrNull()?.events.orEmpty()) if (event.type == EventType.TARGET_PROCESS_OUTPUT)
                        output += event.sequence to (event.payload["text"] as JsonString).value
                }
                return requireNotNull(stream.valueOrNull()) { stream.diagnostics.toString() }
            }
            val first = follow(client, 0)
            channel = first
            RealTime.await(40.seconds, "первый фрагмент SSH") { output.firstOrNull() }
            assertTrue(first.isAlive)
            assertTrue(first.stop(2.seconds).survivors.isEmpty())
            assertTrue(!first.isAlive)
            val cursor = output.single().first
            val reconnected = target.client()
            val reader = Reconciler(Sessions(), target.h.clock, 2)
            val running = reader.reconcile(target.h.sessions, id, reconnected)
            assertEquals(Resolution.RESOLVED_RUNNING, running.resolution, running.diagnostics.toString())
            target.h.commitS(running.events)
            val second = follow(reconnected, cursor)
            channel = second
            target.command("rmdir", gate)
            released = true
            assertEquals(0, second.awaitExit(60.seconds))
            assertEquals(target.lines.removeSuffix("\n").lines(), output.map { it.second })
            assertTrue(output.zipWithNext().all { (a, b) -> a.first < b.first })
            target.h.crash()
            val done = reader.reconcile(target.h.sessions, id, reconnected)
            assertEquals(Resolution.RESOLVED_COMPLETED, done.resolution, done.diagnostics.toString())
            assertEquals(1, reconnected.status(id).valueOrNull()?.turn)
            exited = true
        } finally {
            channel?.takeIf { it.isAlive }?.stop(2.seconds)
            if (!released) target.command("rmdir", gate)
            if (!exited) client.stop(id)
        }
    }

    @Test fun lostPageAfterRemoteExitIsReadAgainWithoutStartingAnotherTurn() {
        val target = target()
        val (ssh, agent, h, id, lines) = target
        val client = target.client()
        val started = client.start(id, RunSpec(listOf("cat"), stdin = lines, timeout = 30.seconds))
        assertTrue(started.isSuccess, started.diagnostics.toString())
        RealTime.await(60.seconds, "выход процесса") { client.status(id).valueOrNull()?.takeIf { it.state == RunState.EXITED } }
        var pages = 0
        val lostReply = object : ProcessHost {
            override fun start(spec: ProcessSpec, onOutput: (OutputLine) -> Unit): Outcome<RunningProcess> {
                val drop = "events" in spec.command && ++pages == 2
                return ssh.start(spec) { if (!drop) onOutput(it) }
            }
        }
        val reader = Reconciler(Sessions(), h.clock, 2)
        val uncertain = reader.reconcile(h.sessions, id, AgentClient(lostReply, listOf(agent), null, "ssh"))
        assertEquals(2, pages)
        assertEquals(Resolution.UNKNOWN, uncertain.resolution)
        assertTrue(uncertain.events.isEmpty())
        val recovered = reader.reconcile(h.sessions, id, client)
        assertEquals(Resolution.RESOLVED_COMPLETED, recovered.resolution, recovered.diagnostics.toString())
        assertEquals(1, client.status(id).valueOrNull()?.turn)
    }
}

package com.dpsmpx.dpai.orchestrator.recovery

import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.events.EventType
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
import com.dpsmpx.dpai.execution.ssh.SshProcessHost
import com.dpsmpx.dpai.execution.target.SshEndpoint
import com.dpsmpx.dpai.execution.target.TargetPlatform
import com.dpsmpx.dpai.sessions.Sessions
import com.dpsmpx.dpai.testkit.RealTime
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir

/** Настоящие SSH, супервизор и журнал. Вместо платного вызова CLI процесс выводит тестовый протокол. */
class RemoteRecoveryTest {
    @TempDir lateinit var dir: Path

    @Test fun lostPageAfterRemoteExitIsReadAgainWithoutStartingAnotherTurn() {
        val spec = System.getProperty("dpai.test.ssh")?.split(":", limit = 4)
        assumeTrue(spec?.getOrNull(2) == "posix", "нужен dpai.test.ssh (posix)")
        val (userHost, port, _, agent) = requireNotNull(spec)
        val endpoint = SshEndpoint.of(userHost.substringAfter('@'), userHost.substringBefore('@'), port.toInt(),
            System.getProperty("dpai.test.ssh.identity"), System.getProperty("dpai.test.ssh.knownHosts")).valueOrNull()!!
        val ssh = SshProcessHost(endpoint, TargetPlatform.POSIX, LocalProcessHost())
        val client = AgentClient(ssh, listOf(agent), null, "ssh")
        val h = RecoveryHarness(dir, RandomSource.secure().nextLong())
        h.slots(1)
        val id = h.launch(MockScenario.SLOW_OUTPUT)
        h.pollAll()
        while (h.host.advance(id)) continue
        val lines = h.agent.events(id, 0, 100).valueOrNull()!!.events.filter { it.type == EventType.TARGET_PROCESS_OUTPUT }
            .joinToString("\n", postfix = "\n") { (it.payload["text"] as JsonString).value }
        h.host.reachable = false
        h.crash()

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

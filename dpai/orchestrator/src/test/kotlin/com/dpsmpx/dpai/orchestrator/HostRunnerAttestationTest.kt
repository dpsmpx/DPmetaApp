package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.target.EnvironmentKind
import com.dpsmpx.dpai.execution.target.EnvironmentObservation
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.git.Worktree
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.URI
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.seconds

class HostRunnerAttestationTest {
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(422))
    private val target = ids.next(IdKinds.TARGET)
    private val session = ids.next(IdKinds.SESSION)
    private val route = "a".repeat(64)
    private val repo = Repository(ids.next(IdKinds.REPOSITORY), target, "/repo")
    private val tree = Worktree(ids.next(IdKinds.WORKTREE), repo.id, "/work/проверка", "work", session)
    private val rules = EnvironmentRequirements.Required("policy", setOf(EnvironmentKind.VM), setOf("network"))
    private val env = EnvironmentObservation(
        target, "vm", "g1", "binding", "rules", EnvironmentKind.VM,
        setOf("network"), true, clock.now(), clock.now() + 40.seconds,
    )
    private val workspace = WorkspaceObservation(
        target, "vm", "g1", "binding", "rules", repo.id, tree.id, tree.path, tree.branch,
        "mount", true, clock.now(), clock.now() + 20.seconds,
    )
    private val sample = HostRunnerSnapshot(session, route, rules, env, workspace, repo, tree, false)
    private val key = generateKey("secp256r1")
    private val nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
    private val challenge = ControllerChallenge(session, target, route, nonce)

    @Test fun clientAcceptsHostReplyAndExpiryMatchesTheShortestObservation() {
        var facts = sample
        val host = HostRunnerAttestation(key.private, clock) { peer, _ ->
            assertEquals("registered-client", peer)
            facts
        }
        val url = URI("https://controller.example/attest").toURL()
        val exchange = HttpsRunnerAttestationExchange(url, clock) {
            HttpsRunnerAttestationTest.Fixture(it) { request ->
                assertIs<Outcome.Success<ByteArray>>(host.answer("registered-client", request.toByteArray())).value
            }
        }
        val client = SignedRunnerAttestationSource(key.public as ECPublicKey, exchange::exchange, clock)
        val first = assertIs<Outcome.Success<RunnerWorkspaceAttestation?>>(client.read(session, target, route)).value!!
        val controllerPolicy = CliEnvironmentAdmission({ rules }, { env }, clock::now, { workspace })
        val proof = controllerPolicy.check(target).valueOrNull()
        val independentlyBound = controllerPolicy.workspaceBinding(proof, repo, false, tree, session).valueOrNull()!!
        assertEquals(independentlyBound.fingerprint, first.fingerprint)
        assertEquals(workspace.expiresAt, first.expiresAt)
        assertEquals(tree.path, first.workDir)
        facts = facts.copy(workspace = workspace.copy(mountRevision = "new"))
        val second = assertIs<Outcome.Success<RunnerWorkspaceAttestation?>>(client.read(session, target, route)).value!!
        assertNotEquals(first.fingerprint, second.fingerprint)
    }

    @Test fun loopbackHttpsChecksTlsIdentityFramingAndSignedProof() {
        val dir = Files.createTempDirectory("dpai-controller-tls")
        try {
            LoopbackControllerTls(dir).use { tls ->
                val calls = AtomicInteger()
                val host = HostRunnerAttestation(key.private, clock) { peer, request ->
                    calls.incrementAndGet()
                    if (peer == tls.allowedFingerprint && request.session == session) sample else null
                }
                val endpoint = HostRunnerHttpsEndpoint("/attest", host)
                tls.start(endpoint)
                val exchange = HttpsRunnerAttestationExchange(tls.url, clock) { tls.open(it) }
                val client = SignedRunnerAttestationSource(key.public as ECPublicKey, exchange::exchange, clock)
                assertEquals(tree.path, client.read(session, target, route).valueOrNull()?.workDir)
                assertEquals(1, calls.get())
                val allowedSession = tls.seenSession

                val foreign = HttpsRunnerAttestationExchange(tls.url, clock) {
                    tls.open(it, 1).apply { setRequestProperty("X-Client-Cert-SHA256", tls.allowedFingerprint) }
                }
                assertEquals(DiagCode.OPERATION_NOT_ALLOWED, foreign.exchange(challenge).errors.single().code)
                assertEquals(2, calls.get())
                val anonymous = HttpsRunnerAttestationExchange(tls.url, clock) {
                    tls.open(it, 2).apply { setRequestProperty("X-Client-Cert-SHA256", tls.allowedFingerprint) }
                }
                assertEquals(DiagCode.NETWORK_UNREACHABLE, anonymous.exchange(challenge).errors.single().code)
                assertEquals(2, calls.get())

                val payload = challenge.wireBytes()
                val headers = mapOf("Content-Type" to listOf("application/json"), "Content-Length" to listOf("${payload.size}"))
                val unreadable = object : InputStream() {
                    override fun read(): Int = error("rejected request body must not be read")
                }
                assertEquals(403, endpoint.answer(null, "POST", "/attest",
                    headers + ("X-Client-Cert-SHA256" to listOf(tls.allowedFingerprint)), unreadable).status)
                assertEquals(404, endpoint.answer(allowedSession, "POST", "/attest?a=b", headers, unreadable).status)
                val wrongMethod = endpoint.answer(allowedSession, "GET", "/attest", headers, unreadable)
                assertEquals(405, wrongMethod.status)
                assertEquals("POST", wrongMethod.headers["Allow"])
                assertEquals(415, endpoint.answer(allowedSession, "POST", "/attest",
                    headers + ("Content-Encoding" to listOf("gzip")), unreadable).status)
                assertEquals(400, endpoint.answer(allowedSession, "POST", "/attest",
                    headers + ("Transfer-Encoding" to listOf("chunked")), unreadable).status)
                assertEquals(400, endpoint.answer(allowedSession, "POST", "/attest",
                    headers + ("content-length" to listOf("${payload.size}")), unreadable).status)
                assertEquals(413, endpoint.answer(allowedSession, "POST", "/attest",
                    headers + ("Content-Length" to listOf("2049")), unreadable).status)
                for (bytes in listOf(payload + byteArrayOf(32), payload.copyOf(payload.size - 1), ByteArray(payload.size))) {
                    val bad = endpoint.answer(allowedSession, "POST", "/attest", headers, ByteArrayInputStream(bytes))
                    assertEquals(400, bad.status)
                    assertEquals(null, bad.body)
                    assertEquals("no-store", bad.headers["Cache-Control"])
                }
                assertEquals(2, calls.get())
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test fun productionClientContextRequiresBothPinnedCertificatesAndPlatformTrust() {
        val dir = Files.createTempDirectory("dpai-pinned-controller")
        try {
            LoopbackControllerTls(dir).use { tls ->
                val calls = AtomicInteger()
                val host = HostRunnerAttestation(key.private, clock) { peer, _ ->
                    calls.incrementAndGet()
                    if (peer == tls.allowedFingerprint) sample else null
                }
                tls.start(HostRunnerHttpsEndpoint("/attest", host))
                val config = RunnerControllerConfig.parse(tls.url.toExternalForm(), key.public.encoded).valueOrNull()!!
                val pins = ControllerTlsPins(tls.serverFingerprint, tls.allowedFingerprint)
                val rightClient = tls.identity(registered = true)
                var trustLookups = 0
                val platform = {
                    trustLookups++
                    tls.serverTrust(trusted = true)
                }
                assertIs<Outcome.Failure>(pins.socketFactory(null, platform))
                assertIs<Outcome.Failure>(pins.socketFactory(tls.identity(registered = false), platform))
                assertEquals(0, trustLookups)
                assertEquals(0, calls.get())

                val wrongPin = pins.copy(serverLeaf = "f".repeat(64)).socketFactory(rightClient, platform).valueOrNull()!!
                val wrongTrust = pins.socketFactory(rightClient) { tls.serverTrust(trusted = false) }.valueOrNull()!!
                for (factory in listOf(wrongPin, wrongTrust)) {
                    val result = config.source(clock, factory).read(session, target, route)
                    assertEquals(DiagCode.NETWORK_UNREACHABLE, result.errors.single().code)
                }
                assertEquals(0, calls.get())

                val factory = pins.socketFactory(rightClient, platform).valueOrNull()!!
                val proof = config.source(clock, factory).read(session, target, route).valueOrNull()!!
                assertEquals(tree.path, proof.workDir)
                assertEquals(1, calls.get())
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test fun rejectsUnauthenticatedMalformedAndUnauthorizedRequests() {
        val calls = mutableListOf<String>()
        val host = HostRunnerAttestation(key.private, clock) { peer, _ -> calls += peer; null }
        val valid = challenge.wireBytes()
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, host.answer(null, valid).errors.single().code)
        val edited = valid.toString(Charsets.UTF_8)
        val invalid = listOf(
            challenge.copy(nonce = nonce.dropLast(1) + "B").wireBytes(),
            edited.replace("\"location\":", "\"unknown\":").toByteArray(),
            (edited.dropLast(1) + ",\"nonce\":\"$nonce\"}").toByteArray(),
            ByteArray(2049), byteArrayOf(0xc3.toByte(), 0x28),
        )
        for (request in invalid) assertEquals(DiagCode.VALUE_INVALID, host.answer("other", request).errors.single().code)
        assertEquals(emptyList(), calls)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, host.answer("other", valid).errors.single().code)
        assertEquals(listOf("other"), calls)
    }

    @Test fun refusesUntrustedChangedExpiredOrCrossTargetObservations() {
        val invalid = listOf(
            sample.copy(remote = true),
            sample.copy(location = "b".repeat(64)),
            sample.copy(session = ids.next(IdKinds.SESSION)),
            sample.copy(tree = tree.copy(owner = null)),
            sample.copy(tree = tree.copy(removed = true)),
            sample.copy(repository = repo.copy(target = ids.next(IdKinds.TARGET))),
            sample.copy(environment = env.copy(kind = EnvironmentKind.CONTAINER)),
            sample.copy(environment = env.copy(confirmedCapabilities = emptySet())),
            sample.copy(workspace = workspace.copy(trustedHost = false)),
            sample.copy(workspace = workspace.copy(generation = "recreated")),
            sample.copy(workspace = workspace.copy(expiresAt = clock.now())),
        )
        for (facts in invalid) {
            val host = HostRunnerAttestation(key.private, clock) { _, _ -> facts }
            assertEquals(DiagCode.OPERATION_NOT_ALLOWED, host.answer("client", challenge.wireBytes()).errors.single().code)
        }
    }

    @Test fun refusesUnavailableHostSourceWithoutLeakingItsException() {
        val host = HostRunnerAttestation(key.private, clock) { _, _ ->
            throw IllegalStateException("private-control-endpoint")
        }
        val error = host.answer("client", challenge.wireBytes()).errors.single()
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, error.code)
        assertEquals("контроллер не подтвердил допуск к маршруту CLI", error.message)
    }

    @Test fun refusesSigningWithOtherCurve() {
        val foreign = generateKey("secp384r1")
        val host = HostRunnerAttestation(foreign.private, clock) { _, _ -> sample }
        assertIs<Outcome.Failure>(host.answer("client", challenge.wireBytes()))
    }

    private fun generateKey(curve: String) = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(curve))
    }.generateKeyPair()
}

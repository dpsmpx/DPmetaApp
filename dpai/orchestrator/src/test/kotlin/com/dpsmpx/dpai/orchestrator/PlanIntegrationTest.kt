package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.execution.process.Completed
import com.dpsmpx.dpai.execution.process.LocalProcessHost
import com.dpsmpx.dpai.execution.process.ProcessSpec
import com.dpsmpx.dpai.execution.process.run
import com.dpsmpx.dpai.git.GitCommands
import com.dpsmpx.dpai.orchestrator.git.GitService
import com.dpsmpx.dpai.orchestrator.git.PlanIntegration
import com.dpsmpx.dpai.orchestrator.verification.ProcessStepRunner
import com.dpsmpx.dpai.security.ApprovalLedger
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.verification.StepRunner
import com.dpsmpx.dpai.verification.VerificationProfile
import com.dpsmpx.dpai.verification.Verifier
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.verification.VerifyStep
import java.nio.file.Path
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Настоящие refs, индекс и процессы: ошибка объединения не должна менять рабочую копию автора. */
class PlanIntegrationTest {
    @TempDir lateinit var dir: Path
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(228))
    private val project = ids.next(IdKinds.PROJECT)
    private val task = ids.next(IdKinds.TASK)
    private val approval = ids.next(IdKinds.APPROVAL)
    private val host = LocalProcessHost()
    private val root get() = dir.resolve("repo").toString()
    private val git = GitService(host, GitCommands(ApprovalLedger()), clock)
    private val records = mutableListOf<JsonObject>()
    private lateinit var base: String
    private lateinit var source: String
    private val store get() = DocumentStore(NioVfs(dir), "documents")
    private val profile = VerificationProfile(project, mapOf(VerifyLevel.NORMAL to listOf(
        VerifyStep("проверить сочетание", listOf("sh", "-c", "test \"\$(cat left)\$(cat right)\" != 11")))))

    private fun command(path: String = root, vararg args: String): String {
        val result = assertIs<Outcome.Success<Completed>>(host.run(ProcessSpec(listOf("git", "-C", path, *args)), kotlin.time.Duration.parse("1m"))).value
        assertEquals(0, result.exitCode, (result.stderr + result.stdout).joinToString("\n"))
        return result.stdout.joinToString("\n").trim()
    }

    private fun write(path: String, text: String) = dir.resolve("repo").resolve(path).toFile().writeText(text)
    private fun head() = command(root, "rev-parse", "HEAD")
    private fun commit(message: String): String {
        command(root, "add", "--", ".")
        command(root, "commit", "-q", "-m", message)
        return head()
    }

    @BeforeEach fun prepare() {
        dir.resolve("repo").toFile().mkdirs()
        command(root, "init", "-q", "-b", "main")
        command(root, "config", "user.name", "DPAI integration test")
        command(root, "config", "user.email", "dpai-test@example.org")
        write("left", "0"); write("right", "0")
        commit("начало")
        command(root, "checkout", "-q", "-b", "task")
        write("right", "1")
        source = commit("правая часть")
        command(root, "checkout", "-q", "main")
        write("independent", "готово")
        base = commit("основная ветка")
    }

    private fun request() = ids.next(IdKinds.WORKTREE).let { id ->
        PlanIntegration.Request(project, task, approval, root, "main", "task", source,
            dir.resolve("trees/check-${id.value}").toString(), "refs/dpai/integration/${task.value}/${id.value}")
    }

    private fun persist(value: JsonObject): Outcome<Unit> {
        // Свидетельство должно стать устойчивым до продвижения ветки.
        assertEquals(base, head())
        records += value
        return when (val saved = store.write("integration", value)) {
            is Outcome.Failure -> saved
            is Outcome.Success -> Outcome.success(Unit, saved.diagnostics)
        }
    }

    private fun apply(request: PlanIntegration.Request = request(), runner: StepRunner = ProcessStepRunner(host),
        checks: VerificationProfile? = profile, save: (JsonObject) -> Outcome<Unit> = ::persist,
        authorize: () -> Outcome<Unit> = { Outcome.success(Unit) }) =
        PlanIntegration(git, Verifier(runner, clock), clock).apply(request, checks, VerifyLevel.NORMAL, save, authorize)

    private fun assertUntouched() {
        assertEquals(base, head())
        assertEquals(source, command(root, "rev-parse", "task"))
        assertEquals("", command(root, "status", "--porcelain"))
        assertFalse(dir.resolve("repo/.git/MERGE_HEAD").toFile().exists())
    }

    @Test fun promotesOnlyVerifiedCandidateAndKeepsEvidence() {
        val request = request()
        val result = assertIs<Outcome.Success<PlanIntegration.Verified>>(apply(request)).value
        assertEquals(result.commit, head())
        assertEquals(source, command(root, "rev-parse", "task"))
        assertEquals(result.commit, command(root, "rev-parse", request.reference))
        assertEquals(base, command(root, "merge-base", base, result.commit))
        assertEquals(source, command(root, "merge-base", source, result.commit))
        assertEquals(listOf("PREPARING", "CHECKING", "VERIFIED"), records.map { (it["state"] as JsonString).value })
        val saved = assertNotNull(store.read("integration").valueOrNull()?.content)
        assertIs<Outcome.Success<JsonObject>>(PlanIntegration.readEvidence(saved, project, task))
        assertIs<Outcome.Failure>(PlanIntegration.readEvidence(JsonObject(saved.fields + ("candidate" to JsonString(source))), project, task))
        assertEquals(JsonString(result.commit), saved["candidate"])
        assertEquals(JsonString(result.report.hash.hex), saved["reportHash"])
        assertEquals(JsonString(result.commit), (saved["report"] as JsonObject)["commit"])
        assertFalse(Path.of(request.worktree).toFile().exists())
    }

    @Test fun individuallyPassingChangesFailTogetherWithoutAdvancingMain() {
        write("left", "1"); base = commit("левая часть")
        val check = ProcessStepRunner(host)
        // Оба исходных дерева проходят этот же профиль по отдельности.
        assertEquals(0, check.run(profile.levels.getValue(VerifyLevel.NORMAL).single().command, root, kotlin.time.Duration.parse("1m")).valueOrNull()?.let { it.exitCode })
        command(root, "checkout", "-q", "task")
        assertEquals(0, check.run(profile.levels.getValue(VerifyLevel.NORMAL).single().command, root, kotlin.time.Duration.parse("1m")).valueOrNull()?.exitCode)
        command(root, "checkout", "-q", "main")
        val request = request()
        val result = assertIs<Outcome.Failure>(apply(request))
        assertEquals(DiagCode.VERIFICATION_FAILED, result.errors.first().code)
        assertUntouched()
        val saved = assertNotNull(store.read("integration").valueOrNull()?.content)
        assertEquals(JsonString("FAILED"), saved["state"])
        assertEquals(saved["candidate"], JsonString(command(root, "rev-parse", request.reference)))
    }

    @Test fun conflictIsAbortedInTemporaryTreeOnly() {
        write("right", "2"); base = commit("конфликт")
        val request = request()
        assertIs<Outcome.Failure>(apply(request))
        assertUntouched()
        assertFalse(Path.of(request.worktree).toFile().exists())
        assertEquals(listOf(JsonString("PREPARING"), JsonString("BLOCKED")), records.map { it["state"] })
    }

    @Test fun parallelTreesKeepBothCheckpointsAndRetryOnlyResolvedIntegration() {
        val first = dir.resolve("first")
        val second = dir.resolve("second")
        command(root, "worktree", "add", "-q", "-b", "peer", first.toString(), base)
        command(root, "worktree", "add", "-q", second.toString(), "task")
        val ready = java.util.concurrent.CyclicBarrier(2)
        fun edit(tree: Path, text: String): String {
            tree.resolve("right").toFile().writeText(text)
            tree.resolve("progress-$text").toFile().appendText("once\n")
            ready.await(30, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(text, tree.resolve("right").toFile().readText())
            command(tree.toString(), "add", "--", ".")
            command(tree.toString(), "commit", "-q", "-m", text)
            return command(tree.toString(), "rev-parse", "HEAD")
        }
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        val peer = try {
            val a = workers.submit<String> { edit(first, "one") }
            val b = workers.submit<String> { edit(second, "two") }
            source = b.get()
            a.get()
        } finally {
            workers.shutdownNow()
        }
        val peerRequest = request().copy(sourceBranch = "peer", source = peer, task = ids.next(IdKinds.TASK),
            approval = ids.next(IdKinds.APPROVAL))
        val promoted = assertIs<Outcome.Success<PlanIntegration.Verified>>(apply(peerRequest,
            save = { assertIs<Outcome.Success<*>>(store.write("peer", it)); Outcome.success(Unit) })).value
        base = promoted.commit
        val blocked = request()
        assertIs<Outcome.Failure>(apply(blocked))
        assertUntouched()
        val saved = assertNotNull(store.read("integration").valueOrNull()?.content)
        assertIs<Outcome.Success<JsonObject>>(PlanIntegration.readEvidence(saved, project, task))
        assertEquals(JsonString("BLOCKED"), saved["state"])
        assertEquals(JsonString(base), saved["base"])
        assertEquals(JsonString(source), saved["source"])
        assertEquals("one", first.resolve("right").toFile().readText())
        assertEquals("two", second.resolve("right").toFile().readText())

        // Оператор объединяет версии в остановленной ветке. Новый HEAD требует нового согласия.
        val merge = host.run(ProcessSpec(listOf("git", "-C", second.toString(), "merge", "--no-commit", base)),
            kotlin.time.Duration.parse("1m"))
        assertEquals(1, merge.valueOrNull()?.exitCode)
        assertEquals("right", command(second.toString(), "diff", "--name-only", "--diff-filter=U"))
        second.resolve("right").toFile().writeText("one+two")
        command(second.toString(), "commit", "-qam", "resolution")
        assertIs<Outcome.Failure>(apply(blocked))
        source = command(second.toString(), "rev-parse", "HEAD")
        val retry = request().copy(approval = ids.next(IdKinds.APPROVAL))
        assertIs<Outcome.Success<PlanIntegration.Verified>>(apply(retry))
        assertEquals("one+two", Path.of(root, "right").toFile().readText())
        for (name in listOf("one", "two")) assertEquals("once\n", Path.of(root, "progress-$name").toFile().readText())
        assertEquals(1, records.count { it["state"] == JsonString("CHECKING") })
    }

    @Test fun sourceChangedDuringCheckRequiresNewApproval() {
        val old = source
        val runner = StepRunner { _, _, _ ->
            command(root, "update-ref", "refs/heads/task", base, old)
            Outcome.success(Completed(0, emptyList(), emptyList()))
        }
        assertIs<Outcome.Failure>(apply(runner = runner))
        assertEquals(base, head())
        assertEquals(base, command(root, "rev-parse", "task"))
        assertEquals(JsonString("BLOCKED"), records.last()["state"])
    }

    @Test fun targetChangedDuringCheckIsPreserved() {
        val runner = StepRunner { _, _, _ ->
            write("external", "чужая работа"); commit("внешний коммит")
            Outcome.success(Completed(0, emptyList(), emptyList()))
        }
        val result = apply(runner = runner, save = { records += it; Outcome.success(Unit) })
        assertIs<Outcome.Failure>(result)
        assertEquals("чужая работа", dir.resolve("repo/external").toFile().readText())
        assertEquals(base, command(root, "rev-parse", "HEAD^"))
        assertEquals(source, command(root, "rev-parse", "task"))
    }

    @Test fun modifiedCandidateCannotBePromotedAndIsKept() {
        val request = request()
        val runner = StepRunner { _, path, _ ->
            Path.of(path, "left").toFile().writeText("подмена")
            Outcome.success(Completed(0, emptyList(), emptyList()))
        }
        val result = assertIs<Outcome.Failure>(apply(request, runner))
        assertUntouched()
        assertTrue(Path.of(request.worktree).toFile().exists())
        assertTrue(result.warnings.isNotEmpty())
    }

    @Test fun generatedUntrackedOutputIsPreservedWithoutBlockingVerifiedCommit() {
        val request = request()
        val runner = StepRunner { _, path, _ ->
            Path.of(path, "check-report.txt").toFile().writeText("важный отчёт")
            Outcome.success(Completed(0, emptyList(), emptyList()))
        }
        val result = assertIs<Outcome.Success<PlanIntegration.Verified>>(apply(request, runner))
        assertEquals(result.value.commit, head())
        assertEquals("важный отчёт", Path.of(request.worktree, "check-report.txt").toFile().readText())
        assertTrue(result.warnings.isNotEmpty())
        assertEquals(source, command(root, "rev-parse", "task"))
    }

    @Test fun replaceObjectsCannotSubstituteTheApprovedSource() {
        command(root, "replace", source, base)
        val request = request()
        val actualFiles = StepRunner { _, path, _ ->
            assertEquals("1", Path.of(path, "right").toFile().readText())
            Outcome.success(Completed(0, emptyList(), emptyList()))
        }
        val result = assertIs<Outcome.Success<PlanIntegration.Verified>>(apply(request, actualFiles))
        assertEquals(result.value.commit, head())
        assertEquals(source, command(root, "--no-replace-objects", "merge-base", source, head()))
    }

    @Test fun existingCandidateRefCannotBeOverwritten() {
        val request = request()
        command(root, "update-ref", request.reference, base)
        assertIs<Outcome.Failure>(apply(request))
        assertUntouched()
        assertEquals(base, command(root, "rev-parse", request.reference))
        assertEquals(JsonString("BLOCKED"), records.last()["state"])
    }

    @Test fun failedOrUnavailableRequiredCheckNeverPasses() {
        val failed = StepRunner { _, _, _ -> Outcome.success(Completed(3, listOf("ошибка"), emptyList())) }
        assertIs<Outcome.Failure>(apply(runner = failed))
        assertEquals(JsonString("FAILED"), records.last()["state"])
        val unavailable = StepRunner { _, _, _ -> Outcome.failure(DiagCode.PROCESS_TIMEOUT, "тайм-аут") }
        assertIs<Outcome.Failure>(apply(runner = unavailable))
        assertEquals(JsonString("INCOMPLETE"), records.last()["state"])
        assertTrue((records.last()["failure"] as JsonString).value.contains("PROCESS_TIMEOUT"))
        assertUntouched()
    }

    @Test fun storageFailureBeforeCreationOrPromotionPreventsIntegration() {
        for (failAt in listOf("PREPARING", "CHECKING", "VERIFIED")) {
            val request = request()
            assertIs<Outcome.Failure>(apply(request, save = {
                if (it["state"] == JsonString(failAt)) Outcome.failure(DiagCode.STORAGE_IO_FAILED, "диск недоступен")
                else persist(it)
            }))
            assertUntouched()
            assertFalse(Path.of(request.worktree).toFile().exists())
        }
    }

    @Test fun missingRequiredProfileDirtyRootAndWithdrawnAuthorizationBlockIntegration() {
        assertIs<Outcome.Failure>(apply(checks = null))
        assertIs<Outcome.Failure>(apply(checks = profile.copy(levels = mapOf(VerifyLevel.NORMAL to listOf(
            profile.levels.getValue(VerifyLevel.NORMAL).single().copy(required = false))))))
        assertIs<Outcome.Failure>(apply(authorize = { Outcome.failure(DiagCode.CANCELLED_BY_USER, "остановлено") }))
        assertTrue(records.isEmpty())
        write("new-local-file", "не трогать")
        assertIs<Outcome.Failure>(apply())
        assertTrue(records.isEmpty())
        assertEquals(base, head())
        assertEquals("не трогать", dir.resolve("repo/new-local-file").toFile().readText())
    }

    @Test fun restartRetriesActualCodeAndDoesNotTrustStoredPassedReport() {
        var calls = 0
        val runner = StepRunner { _, _, _ -> calls++; Outcome.success(Completed(0, emptyList(), emptyList())) }
        var authorized = true
        val pausedRunner = StepRunner { _, _, _ -> authorized = false; runner.run(emptyList(), root, kotlin.time.Duration.ZERO) }
        assertIs<Outcome.Failure>(apply(runner = pausedRunner, authorize = {
            if (authorized) Outcome.success(Unit) else Outcome.failure(DiagCode.CANCELLED_BY_USER, "пауза")
        }))
        assertEquals(JsonString("BLOCKED"), store.read("integration").valueOrNull()?.content?.get("state"))
        assertUntouched()
        val result = assertIs<Outcome.Success<PlanIntegration.Verified>>(apply(runner = runner)).value
        assertEquals(2, calls)
        // Имитация перезапуска после fast-forward, но до события TASK_MERGED.
        base = result.commit
        val repeated = assertIs<Outcome.Success<PlanIntegration.Verified>>(apply(runner = runner)).value
        assertEquals(3, calls)
        assertEquals(base, repeated.commit)
        assertEquals(base, head())
    }
    @Test fun copiedEvidenceKeepsKnownHashesAndMasksCommandSecrets() {
        val secret = "a1".repeat(32)
        val sensitive = VerificationProfile(project, mapOf(VerifyLevel.NORMAL to listOf(VerifyStep("сборка", listOf("tool", "--credential", secret)))))
        val runner = StepRunner { _, _, _ -> Outcome.success(Completed(0, emptyList(), emptyList())) }
        assertIs<Outcome.Success<PlanIntegration.Verified>>(apply(checks = sensitive, runner = runner))
        val saved = records.last()
        val display = assertIs<Outcome.Success<JsonObject>>(PlanIntegration.redactedEvidence(saved)).value
        for (key in listOf("base", "source", "candidate", "planHash", "reportHash")) assertEquals(saved[key], display[key])
        assertEquals(saved["candidate"], (display["report"] as JsonObject)["commit"])
        assertFalse(CanonicalJson.write(display).contains(secret))
        assertTrue(CanonicalJson.write(display).contains("<redacted>"))
    }

    @Test fun evidenceCorpusRejectsForeignBindingUnknownStateAndFutureVersion() {
        val root = System.getProperty("dpai.repoRoot") ?: error("нет dpai.repoRoot")
        val input = Path.of(root, "tests/data/integration-check/preparing.json").toFile().readText()
        val fixture = assertIs<JsonObject>(JsonParser().parse(input).valueOrNull())
        val value = JsonObject(fixture.fields + mapOf("project" to JsonString(project.value), "task" to JsonString(task.value)))
        assertIs<Outcome.Success<JsonObject>>(PlanIntegration.readEvidence(value, project, task))
        assertIs<Outcome.Failure>(PlanIntegration.readEvidence(value, project, ids.next(IdKinds.TASK)))
        assertIs<Outcome.Failure>(PlanIntegration.readEvidence(JsonObject(value.fields + ("state" to JsonString("NEW"))), project, task))
        val future = assertIs<Outcome.Failure>(PlanIntegration.readEvidence(JsonObject(value.fields + ("version" to JsonNumber.of(2))), project, task))
        assertTrue(future.errors.any { it.code == DiagCode.FORMAT_VERSION_NEWER })
        assertIs<Outcome.Failure>(PlanIntegration.readEvidence(JsonObject(value.fields + ("state" to JsonString("VERIFIED"))), project, task))
    }


    @Test fun changedPinnedCandidateCannotAdvanceMain() {
        val request = request()
        val runner = StepRunner { _, _, _ ->
            command(root, "update-ref", request.reference, base)
            Outcome.success(Completed(0, emptyList(), emptyList()))
        }
        assertIs<Outcome.Failure>(apply(request, runner))
        assertUntouched()
        assertEquals(JsonString("BLOCKED"), records.last()["state"])
    }

    @Test fun removedPinnedCandidateCannotAdvanceMain() {
        val request = request()
        val runner = StepRunner { _, _, _ ->
            command(root, "update-ref", "-d", request.reference)
            Outcome.success(Completed(0, emptyList(), emptyList()))
        }
        assertIs<Outcome.Failure>(apply(request, runner))
        assertUntouched()
    }

    @Test fun evidenceRejectsContradictoryReportsEvenWithRecomputedHash() {
        assertIs<Outcome.Success<PlanIntegration.Verified>>(apply())
        val saved = records.last()
        val report = assertIs<JsonObject>(saved["report"])
        val step = assertIs<JsonObject>(assertIs<JsonArray>(report["steps"]).items.single())
        fun withReport(r: JsonObject) = JsonObject(saved.fields + mapOf(
            "report" to r, "reportHash" to JsonString(Hashing.sha256(r).hex)))
        fun changeReport(key: String, value: com.dpsmpx.dpai.core.serialization.JsonValue) =
            withReport(JsonObject(report.fields + (key to value)))
        fun changeStep(key: String, value: com.dpsmpx.dpai.core.serialization.JsonValue) =
            changeReport("steps", JsonArray(listOf(JsonObject(step.fields + (key to value)))))
        val invalid = listOf(
            changeReport("level", JsonString("FULL")),
            changeReport("format", JsonString("foreign")),
            changeReport("version", JsonNumber.of(99)),
            changeReport("steps", JsonArray(emptyList())),
            changeReport("steps", JsonArray(listOf(step, step))),
            changeStep("required", JsonBool(false)),
            changeStep("required", JsonString("true")),
            changeStep("name", JsonString("")),
            changeStep("result", JsonString("FAILED")),
            changeStep("result", JsonString("UNAVAILABLE")),
            changeStep("result", JsonString("PRE_EXISTING")),
            changeStep("result", JsonString("unknown")),
            JsonObject(saved.fields + ("state" to JsonString("PREPARING"))),
            JsonObject(saved.fields + ("state" to JsonString("CHECKING"))),
        )
        for (value in invalid) {
            assertIs<Outcome.Failure>(PlanIntegration.readEvidence(value, project, task), CanonicalJson.write(value))
        }
        assertIs<Outcome.Success<JsonObject>>(PlanIntegration.readEvidence(saved, project, task))
    }
}

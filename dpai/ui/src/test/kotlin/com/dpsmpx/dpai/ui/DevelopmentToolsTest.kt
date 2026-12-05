package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.automation.AutomationCatalog
import com.dpsmpx.dpai.automation.AutomationInvocation
import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.operation.Actor
import com.dpsmpx.dpai.core.operation.ActorKind
import com.dpsmpx.dpai.core.operation.Provenance
import com.dpsmpx.dpai.core.operations.ActionLevel
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.*
import com.dpsmpx.dpai.execution.target.TargetPlatform
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.files.LocalTree
import com.dpsmpx.dpai.git.GitStatus
import com.dpsmpx.dpai.core.measure.Measure
import java.nio.file.Path
import org.junit.jupiter.api.io.TempDir
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class DevelopmentToolsTest {
    @TempDir lateinit var dir: Path
    private val clock = ManualClock()
    private val tree get() = LocalTree(dir)
    private fun file(path: String, text: String) { val f = dir.resolve(path).toFile(); f.parentFile.mkdirs(); f.writeText(text) }
    private fun run(tool: String, values: Map<String, String> = emptyMap(), source: FileTree = tree) =
        DevelopmentTools.run("development.$tool", values, source, "/project", clock)
    private fun status(vararg paths: String) = GitStatus("main", "a".repeat(40), Measure.unknown("test"), Measure.unknown("test"), paths.toList(), emptyList(), emptyList())

    @Test fun structureExcludesSecretsGeneratedTreesAndLinks() {
        file("build.gradle.kts", "plugins {}")
        file("src/App.kt", "class App")
        file(".env", "never expose")
        file(".git/config", "not source")
        file("build/generated/Noise.kt", "class Noise")
        val result = run("structure").valueOrNull()!!
        assertEquals(json(2), result["files"])
        assertEquals(json(false), result["contentSnapshot"])
        assertEquals(json("READ_ONLY"), result["effect"])
        assertFalse(CanonicalJson.write(result).contains("never expose"))
        assertEquals("class App", dir.resolve("src/App.kt").toFile().readText())
    }

    @Test fun relevantFilesAreClearlyLexicalAndKeepUsefulPaths() {
        file("src/AccountStore.kt", "class AccountStore")
        file("src/Unrelated.kt", "class Unrelated")
        val report = run("find_files", mapOf("query" to "account store")).valueOrNull()!!
        assertEquals(json(false), report["semantic"])
        assertTrue(CanonicalJson.write(report).contains("src/AccountStore.kt"))
        assertFalse(CanonicalJson.write(report).contains("src/Unrelated.kt"))
    }

    @Test fun explicitLogUsesTheSameNormalizerWithoutInventingAToolVersionOrSuccess() {
        file("reports/runtime.log", "src/App.kt:7:2: error: unresolved reference 'sample'\nsrc/App.kt:7:2: error: unresolved reference 'sample'")
        val report = run("diagnostics", mapOf("path" to "reports/runtime.log")).valueOrNull()!!
        assertEquals(json(1), report["errors"], "дублированная диагностика объединена")
        val item = (report["items"] as JsonArray).items.single() as JsonObject
        assertEquals(JsonNull, item["toolVersion"])
        assertEquals(json(false), item["rootCauseProven"])
        assertEquals(json(false), report["complete"])
    }

    @Test fun compileDatabaseReportsVariantsWithoutCommandsOrForbiddenPaths() {
        val path = "build/compile_commands.json"
        file(path, """
            [
              {"directory":"/project/build","file":"../src/main.cc","command":"clang++ -DSAMPLE_FLAG=private_value"},
              {"directory":"/project","file":"src/main.cc","arguments":["g++","src/main.cc"]},
              {"directory":"/project","file":"other/hidden.cc","command":"g++ other/hidden.cc"},
              {"directory":"/project-other","file":"src/external.cc","command":"g++ src/external.cc"}
            ]
        """.trimIndent())
        val area = ContextProfile(mode = ContextMode.SCOPED, roots = listOf("src", path))
        val report = run("compile_database", mapOf("path" to path), ContextTree(tree, area, reports = true)).valueOrNull()!!
        assertEquals(json(4), report["entries"])
        assertEquals(json(2), report["excludedEntries"])
        assertEquals(JsonArray(listOf(json("src/main.cc"))), report["files"])
        assertEquals(json(1), report["filesWithMultipleCommands"])
        val encoded = CanonicalJson.write(report)
        assertFalse("private_value" in encoded)
        assertFalse("hidden.cc" in encoded)
        assertFalse("external.cc" in encoded)
        val windows = PlatformReports.compileDatabase(
            """[{"directory":"C:/Project/Build","file":"../src/main.cc","arguments":["cl.exe"]}]""",
            "c:\\project", TargetPlatform.WINDOWS, { true }, { false },
        ).valueOrNull()!!
        assertEquals(JsonArray(listOf(json("src/main.cc"))), windows["files"])
    }

    @Test fun manifestReadsNamespaceAndDisclosesOnlyDeclaredValues() {
        val path = "app/src/main/AndroidManifest.xml"
        file(path, """
            <manifest xmlns:a="http://schemas.android.com/apk/res/android">
              <uses-sdk a:minSdkVersion="35" a:targetSdkVersion="34"/>
              <uses-permission a:name="android.permission.INTERNET"/>
              <application>
                <activity a:name=".Start"><intent-filter/></activity>
                <receiver a:name=".Events" a:exported="false"><intent-filter/></receiver>
              </application>
            </manifest>
        """.trimIndent())
        val report = run("android_manifest", mapOf("path" to path)).valueOrNull()!!
        assertEquals(json(35), report["minSdk"])
        assertEquals(json(34), report["targetSdk"])
        assertEquals(JsonArray(listOf(json("MIN_SDK_ABOVE_TARGET"), json("MISSING_EXPORTED"))), report["issues"])
        assertEquals(1, (report["intentFilterWithoutExported"] as JsonArray).items.size)
        file(path, """<manifest xmlns:a="http://schemas.android.com/apk/res/android"><uses-sdk a:minSdkVersion="@integer/min"/></manifest>""")
        val unresolved = run("android_manifest", mapOf("path" to path)).valueOrNull()!!
        assertEquals(JsonNull, unresolved["minSdk"])
        assertEquals(json(true), unresolved["minSdkDeclared"])
        assertEquals(JsonArray(emptyList()), unresolved["issues"])
        file(path, "<!DOCTYPE manifest [<!ELEMENT manifest ANY>]><manifest/>")
        assertIs<Outcome.Failure>(run("android_manifest", mapOf("path" to path)))
    }

    @Test fun largeResultRemainsValidBoundedJsonAndDisclosesTruncation() {
        val segment = "a".repeat(180)
        repeat(100) { file("$segment/module$it/build.gradle.kts", "plugins {}") }
        val report = run("structure").valueOrNull()!!
        val encoded = CanonicalJson.write(report)
        assertTrue(encoded.length <= 24_000)
        assertTrue(JsonParser().parse(encoded).isSuccess)
        assertEquals(json(true), report["truncated"])
    }

    @Test fun impactFindsTransitiveCandidatesAndRequiresFullVerification() {
        file("a/build.gradle.kts", "dependencies { implementation(project(\":b\")) }")
        file("b/build.gradle.kts", "plugins {}")
        file("a/src/test/A_test.kt", "test")
        val report = DevelopmentTools.run("development.impact", emptyMap(), tree, "/project", clock,
            git = { Outcome.success(DevelopmentTools.GitEvidence(status("b/src/main/B.kt"))) }).valueOrNull()!!
        assertEquals(JsonArray(listOf(json("a"), json("b"))), report["potentiallyAffectedModules"])
        assertEquals(json(true), report["fullVerificationRequired"])
        assertEquals(json(false), report["testSelectionProven"])
        assertEquals(json(false), report["complete"])
        assertTrue(CanonicalJson.write(report).contains("a/src/test/A_test.kt"))
    }

    @Test fun cancellationAndMonotonicDeadlineStopTraversalWithoutWrites() {
        var calls = 0
        val source = object : FileTree by tree {
            override fun list(dir: String) = tree.list(dir).also { calls++; clock.advance(61.seconds) }
            override fun write(path: String, bytes: ByteArray) = error("analysis must not write")
        }
        assertEquals(DiagCode.CANCELLED_BY_USER, run("structure", source = source).errors.single().code)
        assertEquals(1, calls)
        val blocked = DevelopmentTools.run("development.structure", emptyMap(), source, "/project", clock, cancelled = { true })
        assertIs<Outcome.Failure>(blocked)
        assertEquals(1, calls)
    }

    @Test fun reportMayReadBuildOutputButStillRejectsSecretsAndTraversal() {
        file("build/results.xml", "<testsuite tests='0'/>")
        assertIs<Outcome.Success<*>>(run("tests", mapOf("path" to "build/results.xml")))
        for (path in listOf("../outside.xml", "/absolute.xml", "build/.env", "build/.ssh/id_rsa", ".gradle/data.xml")) {
            assertIs<Outcome.Failure>(run("tests", mapOf("path" to path)))
        }
        assertIs<Outcome.Failure>(run("structure", mapOf("unknown" to "value")))
    }

    @Test fun artifactChecksActualBytesAndNeverClaimsSignatureVerification() {
        file("build/output.apk", "synthetic bytes")
        val digest = Hashing.sha256("synthetic bytes").hex
        val ok = run("artifact", mapOf("path" to "build/output.apk", "sha256" to digest)).valueOrNull()!!
        assertEquals(json(true), ok["checksumVerified"])
        assertEquals(json(false), ok["signatureVerified"])
        assertEquals(DiagCode.STATE_CONFLICT, run("artifact", mapOf("path" to "build/output.apk", "sha256" to "0".repeat(64))).errors.single().code)
    }

    @Test fun semanticInputIsRecheckedAfterProviderReturns() {
        file("src/App.kt", "class App")
        val report = DevelopmentTools.run("development.symbol", mapOf("path" to "src/App.kt", "sha256" to Hashing.sha256("class App").hex),
            tree, "/project", clock, semantic = { _, _, _ -> file("src/App.kt", "class Changed"); Outcome.success(JsonObject.of()) })
        assertEquals(DiagCode.STATE_CONFLICT, report.errors.single().code)
    }

    @Test fun duplicateBytesAreNotCalledUnusedComponents() {
        val body = "class Sample { fun run() = Unit }\n"
        file("a/Sample.kt", body); file("b/Sample.kt", body); file("c/Sample.kt", body + "// different")
        val report = run("duplicates").valueOrNull()!!
        assertEquals(json(false), report["semantic"])
        assertEquals(1, (report["groups"] as JsonArray).items.size)
        assertFalse(CanonicalJson.write(report["groups"]!!).contains("c/Sample.kt"))
    }

    @Test fun compilerDependenciesReadOnlySelectedReportsAndKeepRawByteHashes() {
        val now = "build/current.d"
        val base = "build/base.d"
        val current = "obj.o: ../src/main.cpp ../include/new.h /project/.env /private/hidden.h\n"
        val previous = "obj.o: ../src/main.cpp ../include/old.h\n"
        // UTF-8 BOM подтверждает, что SHA относится к исходным байтам, до удаления BOM декодером.
        val bytes = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + current.toByteArray(Charsets.UTF_8)
        val raw = dir.resolve(now).toFile().apply { parentFile.mkdirs(); writeBytes(bytes) }
        file(base, previous)
        val reads = mutableListOf<String>()
        val tracked = object : FileTree by tree {
            override fun read(path: String, maxBytes: Long): Outcome<ByteArray> {
                reads += path
                return tree.read(path, maxBytes)
            }
        }
        val area = ContextProfile(mode = ContextMode.SCOPED, roots = listOf(now, base, "src", "include"))
        val report = assertIs<Outcome.Success<JsonObject>>(run("cpp_dependencies", mapOf("path" to now, "baseline" to base, "directory" to "build"),
            ContextTree(tracked, area, reports = true))).value
        assertEquals(listOf(now, base), reads)
        assertEquals(json(Hashing.sha256(bytes).toString()), report["inputHash"])
        assertEquals(json(2), report["files"])
        assertEquals(json(1), report["addedFiles"])
        assertEquals(json(1), report["removedFiles"])
        assertEquals(json(0), report["targets"])
        assertEquals(json(false), report["scopeComplete"])
        assertEquals(json("READ_ONLY"), report["effect"])
        assertEquals(bytes.toList(), raw.readBytes().toList())
        val output = CanonicalJson.write(report)
        assertFalse(output.contains("hidden.h"))
        assertFalse(output.contains(".env"))
        assertFalse(output.contains("build/obj.o"))
        assertIs<Outcome.Failure>(run("cpp_dependencies", mapOf("path" to now), ContextTree(tree,
            area.copy(roots = listOf("src")), reports = true)))
        assertIs<Outcome.Failure>(run("cpp_dependencies", mapOf("path" to ".env")))
        assertIs<Outcome.Failure>(run("cpp_dependencies", mapOf("path" to now, "unexpected" to "value")))
    }

    @Test fun sharedCatalogKeepsAuthorizationAndRejectsStaleRevisionsBeforeReads() {
        val definitions = DevelopmentTools.describe("/project", TargetPlatform.POSIX, true)
        val expected = setOf("structure", "find_files", "impact", "diff", "history", "diagnostics", "tests", "quality",
            "measurements", "artifact", "duplicates", "symbol", "compile_database", "android_manifest", "cpp_dependencies")
        assertEquals(expected.map { "development.$it" }.toSet(), definitions.map { it.id }.toSet())
        assertTrue(definitions.all { it.level == ActionLevel.READ && it.invocation == AutomationInvocation.DIRECT })
        assertFalse(DevelopmentTools.describe("/project", TargetPlatform.POSIX, false).single { it.id == "development.symbol" }.available)
        val catalog = AutomationCatalog.of(definitions).valueOrNull()!!
        val d = definitions.first()
        var reads = 0
        val result = catalog.invoke(d.id, d.revision, JsonObject.of(), Provenance(Actor(ActorKind.AGENT, "test")),
            IdGenerator(clock, RandomSource.seeded(223)), clock, { false },
            { Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "not this project") }, { _, _ -> reads++; Outcome.success(JsonObject.of()) })
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, result.diagnostics.single().code)
        assertEquals(0, reads)
        val stale = catalog.invoke(d.id, "0".repeat(64), JsonObject.of(), Provenance(Actor(ActorKind.USER, "test")),
            IdGenerator(clock, RandomSource.seeded(224)), clock, { false }, { Outcome.success(Unit) },
            { _, _ -> reads++; Outcome.success(JsonObject.of()) })
        assertEquals(DiagCode.STATE_CONFLICT, stale.diagnostics.single().code)
        assertEquals(0, reads)
    }
}

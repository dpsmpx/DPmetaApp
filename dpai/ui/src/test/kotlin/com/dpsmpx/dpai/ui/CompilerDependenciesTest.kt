package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpai.execution.target.TargetPlatform
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CompilerDependenciesTest {
    private fun corpus(name: String) = File(System.getProperty("dpai.repoRoot"), "tests/data/depfile/$name").readText()
    private fun input(text: String) = CompilerDependencies.Input(text, Hashing.sha256(text))
    private fun report(text: String, baseline: String? = null, root: String = "/project", directory: String = root,
        platform: TargetPlatform = TargetPlatform.POSIX, allowed: (String) -> Boolean = { true },
        cancelled: () -> Boolean = { false }) =
        CompilerDependencies.report(input(text), baseline?.let(::input), root, directory, platform, allowed, cancelled)

    @Test fun gccCorpusPreservesEscapesAndSeparatesPhonyRules() {
        val text = corpus("gcc-special.d")
        val parsed = assertIs<Outcome.Success<List<CompilerDependencies.Rule>>>(CompilerDependencies.parse(text)).value
        assertEquals(listOf("build/main obj.o"), parsed.first().targets)
        assertEquals(listOf("main.cpp", "a b.h", "hash#name.h", "dollar\$name.h", "colon:name.h", "back\\slash.h"), parsed.first().dependencies)
        assertEquals(5, parsed.count { it.dependencies.isEmpty() })
        val result = assertIs<Outcome.Success<JsonObject>>(report(text)).value
        assertEquals(json(1), result["compileRules"])
        assertEquals(json(5), result["phonyRules"])
        assertEquals(json(4), result["files"])
        assertEquals(json(4), result["dependencies"])
        assertEquals(json(2), result["excludedDependencyReferences"])
        assertEquals(json(Hashing.sha256(text).toString()), result["inputHash"])
        assertEquals(json(false), result["freshnessVerified"])
        assertEquals(json(false), result["directIncludeGraph"])
    }

    @Test fun cmakeWorkingDirectoryAndGeneratedHeadersAreExplicit() {
        val result = assertIs<Outcome.Success<JsonObject>>(report(corpus("cmake.d"), directory = "build")).value
        assertEquals(json(3), result["files"])
        assertEquals(json(3), result["dependencies"])
        assertEquals(json(1), result["phonyRules"])
        assertEquals(JsonArray(listOf("src/main.cpp", "include/api.h", "build/generated/config.h").map { path ->
            JsonObject.of("path" to json(path), "targets" to json(1))
        }), result["items"])
        assertTrue(CanonicalJson.write(result).contains("build/CMakeFiles/demo.dir/main.cpp.o"))
        val wrong = assertIs<Outcome.Success<JsonObject>>(report(corpus("cmake.d"))).value
        assertTrue(wrong["files"] != result["files"], "каталог не угадывается из расположения depfile")
    }

    @Test fun windowsDriveColonCrLfAndBackslashesUseTargetPlatform() {
        val forward = assertIs<Outcome.Success<JsonObject>>(report(corpus("windows.d"), root = "c:\\Repo", platform = TargetPlatform.WINDOWS)).value
        assertEquals(json(1), forward["targets"])
        assertEquals(json(2), forward["files"])
        assertEquals(json(1), forward["excludedDependencyReferences"])
        assertFalse(CanonicalJson.write(forward).contains("private.hpp"))
        val backslash = assertIs<Outcome.Success<JsonObject>>(report(corpus("windows-backslashes.d"), root = "C:\\Repo",
            directory = "C:\\Repo\\build", platform = TargetPlatform.WINDOWS)).value
        assertEquals(forward["items"], backslash["items"])
        assertTrue(CanonicalJson.write(backslash).contains("build/obj.o"))
    }

    @Test fun sameGlobalHeaderSetStillDetectsMovedTargetDependency() {
        val before = "build/a.o: src/a.cpp\nbuild/b.o: src/b.cpp include/shared.h\n"
        val current = "build/a.o: src/a.cpp include/shared.h\nbuild/b.o: src/b.cpp\n"
        val result = assertIs<Outcome.Success<JsonObject>>(report(current, before)).value
        assertEquals(json(1), result["addedEdges"])
        assertEquals(json(1), result["removedEdges"])
        assertEquals(json(0), result["addedFiles"])
        assertEquals(json(0), result["removedFiles"])
        assertEquals(JsonArray(listOf(JsonObject.of("target" to json("build/a.o"), "dependency" to json("include/shared.h")))), result["added"])
        assertEquals(json(Hashing.sha256(before).toString()), result["baselineInputHash"])
    }

    @Test fun scopeFiltersBeforeReturningNamesAndStillComparesVisibleFiles() {
        val before = "build/a.o: src/main.cpp include/old.h /private/hidden.h\n"
        val current = "build/a.o: src/main.cpp include/new.h /project/.env /project-other/hidden.h\n"
        val result = assertIs<Outcome.Success<JsonObject>>(report(current, before, allowed = { !it.startsWith("build/") })).value
        assertEquals(json(0), result["targets"])
        assertEquals(json(1), result["excludedTargetReferences"])
        assertEquals(json(2), result["excludedDependencyReferences"])
        assertEquals(json(1), result["addedFiles"])
        assertEquals(json(1), result["removedFiles"])
        assertEquals(json(0), result["addedEdges"])
        assertEquals(json(false), result["scopeComplete"])
        val payload = CanonicalJson.write(result)
        for (hidden in listOf("build/a.o", ".env", "/private", "hidden.h", "project-other")) assertFalse(payload.contains(hidden), hidden)
    }

    @Test fun externalCompilerDirectoryCanReferenceOnlyVisibleProjectSources() {
        val result = assertIs<Outcome.Success<JsonObject>>(report("a.o: /project/src/main.cpp /system/api.h\n", directory = "/tmp/build")).value
        assertEquals(json(0), result["targets"])
        assertEquals(json(1), result["files"])
        assertEquals(json(1), result["excludedTargetReferences"])
        assertEquals(json(1), result["excludedDependencyReferences"])
        assertFalse(CanonicalJson.write(result).contains("/tmp"))
        assertFalse(CanonicalJson.write(result).contains("/system"))
    }

    @Test fun escapedBackslashParityCommentsAndContinuationsArePreserved() {
        val text = "# comment \\\n ignored.o: ignored.h\nobj.o: a\\ b.h \\\n\tinclude/x.h \\\\ # trailing\n"
        val parsed = assertIs<Outcome.Success<List<CompilerDependencies.Rule>>>(CompilerDependencies.parse(text)).value
        assertEquals(1, parsed.size)
        assertEquals(listOf("a b.h", "include/x.h", "\\"), parsed.single().dependencies)
        val soft = assertIs<Outcome.Success<List<CompilerDependencies.Rule>>>(CompilerDependencies.parse("a.o: a.h\\\n b.h")).value
        assertEquals(listOf("a.h", "b.h"), soft.single().dependencies)
    }

    @Test fun variableFunctionsRecipesMalformedAndControlInputAreRejected() {
        for (text in listOf("", "# only comment\n", "include other.mk", "a.o:a.cpp", ": source.cpp", "a.o: \$(shell echo unsafe)",
            "a.o: \${HOME}/a.h", "a.o: \$HOME/a.h", "a.o: a.h; echo unsafe", "a.o: a.h | order.h", "%.o: %.cpp",
            "a.o: a.h\n\techo unsafe", "a.o: bad\u0000.h", "a.o: unfinished\\")) {
            assertIs<Outcome.Failure>(CompilerDependencies.parse(text), text)
        }
        val dollar = assertIs<Outcome.Success<List<CompilerDependencies.Rule>>>(CompilerDependencies.parse("a.o: dollar\$\$name.h")).value
        assertEquals(listOf("dollar\$name.h"), dollar.single().dependencies)
        assertIs<Outcome.Failure>(report("a.o: a.cpp\n", "malformed base"))
    }

    @Test fun inputWordsRulesPathAndCartesianExpansionAreBounded() {
        assertIs<Outcome.Failure>(CompilerDependencies.parse(" ".repeat(CompilerDependencies.MAX_CHARS + 1)))
        assertIs<Outcome.Failure>(CompilerDependencies.parse("a.o: " + "x".repeat(4097)))
        assertIs<Outcome.Failure>(CompilerDependencies.parse("a: b\n".repeat(20001)))
        assertIs<Outcome.Failure>(CompilerDependencies.parse("a.o: " + "a ".repeat(200001)))
        val targets = (1..300).joinToString(" ") { "o$it.o" }
        val deps = (1..700).joinToString(" ") { "h$it.h" }
        assertIs<Outcome.Failure>(report("$targets: $deps\n"))
        val repeated = (1..100).joinToString(" ") { "o$it.o" } + ": " + (1..1200).joinToString(" ") { "h$it.h" } + "\n"
        assertIs<Outcome.Failure>(report(repeated.repeat(2)))
    }

    @Test fun cancellationStopsParsingAndScopeProjection() {
        assertEquals(DiagCode.CANCELLED_BY_USER, assertIs<Outcome.Failure>(CompilerDependencies.parse("a.o: a.h", { true })).errors.first().code)
        var checks = 0
        val text = "a.o: " + (1..50).joinToString(" ") { "include/a$it.h" }
        val stopped = assertIs<Outcome.Failure>(report(text, cancelled = { ++checks >= 8 }))
        assertEquals(DiagCode.CANCELLED_BY_USER, stopped.errors.first().code)
        assertTrue(checks < 60)
    }

    @Test fun detailsAreTruncatedWithoutChangingExactCounts() {
        val text = (1..20).joinToString("\n") { "build/o$it.o: " + (1..15).joinToString(" ") { h -> "include/h$h.h" } }
        val result = assertIs<Outcome.Success<JsonObject>>(report(text)).value
        assertEquals(json(20), result["targets"])
        assertEquals(json(300), result["dependencies"])
        assertEquals(json(15), result["files"])
        assertEquals(json(true), result["truncated"])
        assertEquals(12, (result["sampleRules"] as JsonArray).items.size)
    }
}

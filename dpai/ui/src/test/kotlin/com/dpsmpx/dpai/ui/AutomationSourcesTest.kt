package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.automation.AutomationCatalog
import com.dpsmpx.dpai.automation.AutomationInvocation
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.execution.target.TargetPlatform
import com.dpsmpx.dpai.files.LocalTree
import com.dpsmpx.dpai.orchestrator.linux.LinuxEnvironment
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class AutomationSourcesTest {
    @TempDir lateinit var dir: Path
    private val profile = ManualProfile(ManualProfileKind.CHECK, listOf(ManualStep("Тест", listOf("check", "--mode", "\${MODE}"), 60)),
        params = listOf(ManualParam("MODE", "Режим", listOf("fast", "full"))))

    @Test fun manualProfileKeepsItsParametersAndDoesNotExposeCommands() {
        val defs = ManualAutomations.describe(mapOf(ManualProfileKind.CHECK to profile), null, "/project", TargetPlatform.POSIX)
        val check = defs.first { it.id == "manual.check" }
        assertTrue(check.available)
        assertEquals(listOf("fast", "full"), check.parameters.single().choices)
        assertEquals(60L, check.timeoutSeconds)
        assertFalse(CanonicalJson.write(check.toJson()).contains("--mode"))
        assertFalse(defs.first { it.id == "manual.build" }.available)
        assertEquals(AutomationInvocation.OPEN_UI, defs.first { it.id == "manual.run" }.invocation)
        assertIs<Outcome.Success<*>>(AutomationCatalog.of(defs))
    }

    @Test fun sensitiveChoicesStayInTheNativeProfileAndOutOfTheApiSchema() {
        val value = listOf("sensitive", "choice", "never", "send").joinToString("_")
        val original = profile.copy(params = profile.params + ManualParam("API_KEY", "Ключ", listOf(value)))
        val check = ManualAutomations.describe(mapOf(ManualProfileKind.CHECK to original), null, "/project", TargetPlatform.POSIX).first()
        assertEquals(listOf("MODE"), check.parameters.map { it.name })
        assertFalse(CanonicalJson.write(check.toJson()).contains(value))
        assertEquals(value, original.params.last().choices.single(), "адаптер не переписывает исходный профиль")
    }

    @Test fun sourceRevisionChangesWhenOnlyACommandArgumentChanges() {
        val a = ManualAutomations.describe(mapOf(ManualProfileKind.CHECK to profile), null, "/project", TargetPlatform.POSIX).first()
        val b = ManualAutomations.describe(mapOf(ManualProfileKind.CHECK to profile.copy(steps = listOf(ManualStep("Тест", listOf("other"), 60)))), null, "/project", TargetPlatform.POSIX).first()
        assertNotEquals(a.revision, b.revision)
    }

    @Test fun sameProfileAndPathOnAnotherHostIsNotTheSameRevision() {
        val ids = IdGenerator(ManualClock(), RandomSource.seeded(216))
        val target = TargetForm.validate(ids.next(IdKinds.TARGET), "ПК", "pc.invalid", "22", "user", false, "agent", "/home/user/.claude").valueOrNull()!!
        val project = ProjectForm.validate(ids, target, "/project", "/trees", "main", "").valueOrNull()!!
        val entries = ManualAutomations.describe(mapOf(ManualProfileKind.CHECK to profile), null, project.root, target.platform)
        val a = AutomationContext.bind(entries, project, target).valueOrNull()!!.entries.first().revision
        val b = AutomationContext.bind(entries, project, target.copy(host = "other.invalid")).valueOrNull()!!.entries.first().revision
        assertNotEquals(a, b)
    }

    @Test fun environmentAdapterUsesTheExistingOperationsAndDoesNotRunThem() {
        val entries = EnvironmentAutomations.describe(inApp = true, installed = true, root = "/project")
        assertEquals(LinuxEnvironment.Apk.entries.size + 4, entries.size)
        assertEquals(LinuxEnvironment.Apk.entries.map { "environment.apk.${it.name.lowercase()}" }.toSet(), entries.filter { it.id.startsWith("environment.apk.") }.map { it.id }.toSet())
        assertEquals(AutomationInvocation.DIRECT, entries.single { it.id == "environment.apk.add" }.invocation)
        assertEquals(AutomationInvocation.OPEN_UI, entries.single { it.id == "environment.apk.del" }.invocation)
        assertEquals(com.dpsmpx.dpai.core.operations.ActionLevel.DANGEROUS, entries.single { it.id == "environment.command" }.level)
        assertTrue(EnvironmentAutomations.describe(false, true, "/project").none { it.available })
        assertTrue(EnvironmentAutomations.describe(true, false, "/project").none { it.available })
    }

    @Test fun defaultCmakeCheckRejectsAnEmptyTestSuite() {
        val root = dir.toFile()
        root.resolve("CMakeLists.txt").writeText("project(sample)")
        val check = ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.CHECK)!!
        assertEquals("ctest", check.steps.last().command.first())
        assertTrue("--no-tests=error" in check.steps.last().command)
        assertEquals(2, ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.BUILD)!!.steps.size)
        assertEquals(null, ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.DEPENDENCIES))
        root.resolve("CMakeLists.txt").delete()
        root.resolve("Makefile").writeText("all:\n\ttrue\n")
        assertEquals(null, ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.CHECK))
    }

    @Test fun pythonUsesTheConfiguredRunnerAndChecksTestsDirectory() {
        val config = dir.resolve("pyproject.toml").toFile()
        config.writeText("[project]\nname = \"sample\"\n[tool.pytest.ini_options]\n")
        dir.resolve("tests").toFile().mkdir()
        val tree = LocalTree(dir)
        val pytest = ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK)!!.resolve(emptyMap()).valueOrNull()!!.steps.single().command
        assertEquals(listOf("python3", "-m", "pytest", "-q"), pytest)
        config.writeText("[project]\nname = \"sample\"\n")
        val unittest = ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK, TargetPlatform.WINDOWS)!!.resolve(emptyMap()).valueOrNull()!!.steps.single().command
        assertEquals(listOf("python", "-c"), unittest.take(2))
        assertTrue("countTestCases()" in unittest[2])
        assertEquals("tests", unittest.last())
    }

    @Test fun windowsDefaultsUseItsWrapperWhenBothWrappersExist() {
        dir.resolve("gradlew").toFile().writeText("#!/bin/sh")
        dir.resolve("gradlew.bat").toFile().writeText("@echo off")
        val windows = ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.CHECK, TargetPlatform.WINDOWS)!!
        val posix = ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.CHECK, TargetPlatform.POSIX)!!
        assertEquals(listOf("cmd.exe", "/c", "gradlew.bat", "check"), windows.steps.single().command)
        assertEquals(listOf("sh", "gradlew", "check"), posix.steps.single().command)
        assertEquals(emptySet(), posix.needs, "обычный Gradle не требует Android SDK")
        val manifest = dir.resolve("app/src/main/AndroidManifest.xml").toFile()
        manifest.parentFile.mkdirs()
        manifest.writeText("<manifest/>")
        assertEquals(setOf(ManualNeed.ANDROID_SDK), ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.BUILD)!!.needs)
    }

    @Test fun gradleDetectsAndroidModuleOutsideConventionalAppDirectory() {
        dir.resolve("gradlew").toFile().writeText("#!/bin/sh")
        val manifest = dir.resolve("mobile/src/main/AndroidManifest.xml").toFile()
        manifest.parentFile.mkdirs()
        manifest.writeText("<manifest/>")
        val tree = LocalTree(dir)
        for (kind in listOf(ManualProfileKind.BUILD, ManualProfileKind.CHECK)) {
            assertEquals(setOf(ManualNeed.ANDROID_SDK), ProjectProfileDefaults.default(tree, kind)!!.needs)
        }
    }

    @Test fun gradleDoesNotOfferWrapperFromAnotherPlatform() {
        val tree = LocalTree(dir)
        val shell = dir.resolve("gradlew").toFile()
        shell.writeText("#!/bin/sh")
        assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.BUILD, TargetPlatform.WINDOWS))
        shell.delete()
        dir.resolve("gradlew.bat").toFile().writeText("@echo off")
        assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK, TargetPlatform.POSIX))
    }

    @Test fun directoriesAreNotBuildMarkers() {
        dir.resolve("CMakeLists.txt").toFile().mkdir()
        dir.resolve("gradlew").toFile().mkdir()
        dir.resolve("pyproject.toml").toFile().mkdir()
        assertEquals(null, ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.BUILD))
    }

    @Test fun cmakeUsesMatchingPresetsInsteadOfDefaultBuildDirectory() {
        dir.resolve("CMakeLists.txt").toFile().writeText("project(sample)")
        dir.resolve("CMakePresets.json").toFile().writeText("""
            {"version":3,"configurePresets":[{"name":"dev","generator":"Ninja","binaryDir":"out/dev"}],
             "buildPresets":[{"name":"build-dev","configurePreset":"dev"}],
             "testPresets":[{"name":"test-dev","configurePreset":"dev"}]}
        """.trimIndent())
        val tree = LocalTree(dir)
        val check = ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK)!!
        assertEquals(listOf("cmake", "--preset", "dev", "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON"), check.steps[0].command)
        assertEquals(listOf("cmake", "--build", "--preset", "build-dev"), check.steps[1].command)
        assertEquals(listOf("ctest", "--preset", "test-dev", "--output-on-failure", "--no-tests=error"), check.steps[2].command)
        assertTrue(check.valid)
        assertEquals(check.steps.take(2), ProjectProfileDefaults.default(tree, ManualProfileKind.BUILD)!!.steps)
    }

    @Test fun cmakeRefusesAmbiguousOrUnsupportedPresetDocuments() {
        dir.resolve("CMakeLists.txt").toFile().writeText("project(sample)")
        val presets = dir.resolve("CMakePresets.json").toFile()
        val tree = LocalTree(dir)
        val inputs = listOf(
            """{"version":3,"configurePresets":[{"name":"one"},{"name":"two"}],"buildPresets":[{"name":"b","configurePreset":"one"}]}""",
            """{"version":3,"configurePresets":[{"name":"one"}],"buildPresets":[{"name":"b","configurePreset":"other"}]}""",
            """{"version":3,"configurePresets":[{"name":"--help"}],"buildPresets":[{"name":"b","configurePreset":"--help"}]}""",
            """{"version":4,"include":["other.json"],"configurePresets":[{"name":"one"}],"buildPresets":[{"name":"b","configurePreset":"one"}]}""",
            """{"version":3,"configurePresets":[{"name":"one","condition":true}],"buildPresets":[{"name":"b","configurePreset":"one"}]}""",
            "{invalid",
        )
        for (input in inputs) {
            presets.writeText(input)
            assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.BUILD), input)
        }
    }

    @Test fun cmakeWithoutTestPresetDoesNotOfferCheckAndUserPresetsRequireExplicitProfile() {
        dir.resolve("CMakeLists.txt").toFile().writeText("project(sample)")
        dir.resolve("CMakePresets.json").toFile().writeText("""
            {"version":3,"configurePresets":[{"name":"one"}],"buildPresets":[{"name":"b","configurePreset":"one"}]}
        """.trimIndent())
        val tree = LocalTree(dir)
        assertTrue(ProjectProfileDefaults.default(tree, ManualProfileKind.BUILD)!!.valid)
        assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK))
        dir.resolve("CMakeUserPresets.json").toFile().writeText("{}")
        assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.BUILD))
    }

    @Test fun makeUsesItsActualFileAndPriority() {
        dir.resolve("Makefile").toFile().writeText("test:")
        dir.resolve("makefile").toFile().writeText("check:")
        dir.resolve("GNUmakefile").toFile().writeText("all:")
        val tree = LocalTree(dir)
        assertEquals(listOf("make", "-f", "GNUmakefile"), ProjectProfileDefaults.default(tree, ManualProfileKind.BUILD)!!.steps.single().command)
        assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK))
        dir.resolve("GNUmakefile").toFile().delete()
        assertEquals(listOf("make", "-f", "makefile", "check"), ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK)!!.steps.single().command)
    }

    @Test fun pythonSupportsTomlConfigAndBothConventionalTestFolders() {
        val config = dir.resolve("pytest.toml").toFile()
        config.writeText("[pytest]")
        val tree = LocalTree(dir)
        assertEquals(listOf("python3", "-m", "pytest", "-q"), ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK)!!.resolve(emptyMap()).valueOrNull()!!.steps.single().command)
        config.delete()
        dir.resolve("sample.py").toFile().writeText("pass")
        dir.resolve("test").toFile().mkdir()
        dir.resolve("tests").toFile().mkdir()
        val check = ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK)!!.steps.single().command
        assertEquals(listOf("tests", "test"), check.takeLast(2))
    }

    @Test fun pythonBuildSkipsGeneratedAndVirtualEnvironmentFiles() {
        dir.resolve("sample.py").toFile().writeText("pass")
        val cmd = ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.BUILD)!!.steps.single().command
        val exclude = Regex(cmd[cmd.indexOf("-x") + 1])
        assertTrue(exclude.containsMatchIn(".venv/lib/broken.py"))
        assertTrue(exclude.containsMatchIn("build/broken.py"))
        assertTrue(exclude.containsMatchIn("project\\venv\\broken.py"))
        assertFalse(exclude.containsMatchIn("src/venue.py"))
        assertFalse(exclude.containsMatchIn("src/build_tools.py"))
    }

    @Test fun gradleFindsNestedModulesButIgnoresGeneratedManifests() {
        dir.resolve("gradlew").toFile().writeText("#!/bin/sh")
        val generated = dir.resolve("build/generated/src/main/AndroidManifest.xml").toFile()
        generated.parentFile.mkdirs()
        generated.writeText("<manifest/>")
        val tree = LocalTree(dir)
        assertEquals(emptySet(), ProjectProfileDefaults.default(tree, ManualProfileKind.BUILD)!!.needs)
        val manifest = dir.resolve("modules/mobile/src/main/AndroidManifest.xml").toFile()
        manifest.parentFile.mkdirs()
        manifest.writeText("<manifest/>")
        assertEquals(setOf(ManualNeed.ANDROID_SDK), ProjectProfileDefaults.default(tree, ManualProfileKind.BUILD)!!.needs)
    }

    @Test fun pythonOffersExplicitInterpreterChoiceForBothPlatforms() {
        dir.resolve("pyproject.toml").toFile().writeText("[tool.pytest.ini_options]")
        for (name in listOf(".venv", "venv")) {
            dir.resolve(name).toFile().mkdir()
            dir.resolve("$name/pyvenv.cfg").toFile().writeText("version = 3.12")
        }
        val tree = LocalTree(dir)
        for (kind in listOf(ManualProfileKind.BUILD, ManualProfileKind.CHECK)) {
            for (platform in TargetPlatform.entries) {
                val profile = ProjectProfileDefaults.default(tree, kind, platform)!!
                val system = if (platform == TargetPlatform.WINDOWS) "python" else "python3"
                val suffix = if (platform == TargetPlatform.WINDOWS) "Scripts/python.exe" else "bin/python"
                val choices = listOf(system, "./.venv/$suffix", "./venv/$suffix")
                assertTrue(profile.valid)
                assertEquals(emptySet(), profile.unknownNames)
                assertEquals(choices, profile.params.single().choices)
                assertEquals(system, profile.resolve(emptyMap()).valueOrNull()!!.steps.single().command.first())
                assertEquals(choices[1], profile.resolve(mapOf("PYTHON" to choices[1])).valueOrNull()!!.steps.single().command.first())
                assertEquals(system, profile.resolve(mapOf("PYTHON" to "unknown")).valueOrNull()!!.steps.single().command.first())
                val roundTrip = ManualProfile.read(profile.toJson())
                assertEquals(profile, roundTrip)
            }
        }
    }

    @Test fun pythonChoicesDoNotRevealWhetherAnEnvironmentExists() {
        dir.resolve("sample.py").toFile().writeText("pass")
        dir.resolve(".venv").toFile().mkdir()
        dir.resolve("venv/pyvenv.cfg").toFile().mkdirs()
        val profile = ProjectProfileDefaults.default(LocalTree(dir), ManualProfileKind.CHECK)!!
        val hidden = LocalTree(dir) { ApiProjectFiles.hidden(it) }
        assertEquals(profile, ProjectProfileDefaults.default(hidden, ManualProfileKind.CHECK))
        assertEquals("python3", profile.resolve(emptyMap()).valueOrNull()!!.steps.single().command.first())
    }

    @Test fun pythonEnvironmentChoiceIsAdvertisedWithoutReadingEnvironmentMetadata() {
        dir.resolve("pytest.ini").toFile().writeText("[pytest]")
        dir.resolve(".venv").toFile().mkdir()
        val tree = LocalTree(dir)
        fun definition(): com.dpsmpx.dpai.automation.AutomationDefinition {
            val profile = ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK)
            return ManualAutomations.describe(mapOf(ManualProfileKind.CHECK to profile), null, "/project", TargetPlatform.POSIX).first()
        }
        val before = definition()
        dir.resolve(".venv/pyvenv.cfg").toFile().writeText("version = 3.12")
        val after = definition()
        assertEquals(before.revision, after.revision)
        assertEquals(listOf("python3", "./.venv/bin/python", "./venv/bin/python"), after.parameters.single().choices)
        assertEquals("python3", after.parameters.single().defaultValue)
    }

    @Test fun explicitLanguageAdapterProvidesProfilesWithoutChangingTheExecutor() {
        dir.resolve("language.project").toFile().writeText("fixture")
        val adapter = object : ProjectProfileDefaults.Adapter {
            override fun matches(rootFiles: Set<String>) = "language.project" in rootFiles
            override fun profile(tree: com.dpsmpx.dpai.files.FileTree, kind: ManualProfileKind, platform: TargetPlatform): ManualProfile {
                val command = if (platform == TargetPlatform.WINDOWS) "example.exe" else "example"
                return ManualProfile(kind, listOf(ManualStep("Проверка", listOf(command, kind.name.lowercase()), 60)))
            }
        }
        val tree = LocalTree(dir)
        assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK))
        val profile = ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK, TargetPlatform.WINDOWS, listOf(adapter))!!
        assertEquals(listOf("example.exe", "check"), profile.steps.single().command)
        assertTrue(profile.valid)
        assertEquals(profile, ManualProfile.read(profile.toJson()))
        assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK, adapters = listOf(adapter, adapter)))
    }

    @Test fun matchedAdapterCannotSilentlyFallBackOrReturnInvalidProfiles() {
        dir.resolve("sample.py").toFile().writeText("pass")
        val tree = LocalTree(dir)
        fun adapter(result: ManualProfile?) = object : ProjectProfileDefaults.Adapter {
            override fun matches(rootFiles: Set<String>) = "sample.py" in rootFiles
            override fun profile(tree: com.dpsmpx.dpai.files.FileTree, kind: ManualProfileKind, platform: TargetPlatform) = result
        }
        val badProfiles = listOf(
            null,
            ManualProfile(ManualProfileKind.BUILD, listOf(ManualStep("Сборка", listOf("example"), 60))),
            ManualProfile(ManualProfileKind.CHECK, emptyList()),
            ManualProfile(ManualProfileKind.CHECK, listOf(ManualStep("Проверка", listOf("\${UNDECLARED}"), 60))),
        )
        for (invalid in badProfiles) {
            assertEquals(null, ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK, adapters = listOf(adapter(invalid))))
        }
        assertTrue(ProjectProfileDefaults.default(tree, ManualProfileKind.CHECK)!!.valid)
    }

    @Test fun changingASavedParameterChoiceChangesTheAdvertisedDefaultAndRevision() {
        val a = ManualAutomations.describe(mapOf(ManualProfileKind.CHECK to profile), null, "/project", TargetPlatform.POSIX).first()
        val b = ManualAutomations.describe(mapOf(ManualProfileKind.CHECK to profile), null, "/project", TargetPlatform.POSIX,
            mapOf(ManualProfileKind.CHECK to mapOf("MODE" to "full"))).first()
        assertEquals("full", b.parameters.single().defaultValue)
        assertNotEquals(a.revision, b.revision)
    }
}

package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.execution.target.TargetPlatform

/** Один подбор начального профиля для API и каталога (D-215); сохранённый профиль имеет приоритет. */
object ProjectProfileDefaults {
    fun default(tree: FileTree, kind: ManualProfileKind, platform: TargetPlatform = TargetPlatform.POSIX): ManualProfile? {
        if (kind !in setOf(ManualProfileKind.CHECK, ManualProfileKind.BUILD)) return null
        val entries = tree.list("").valueOrNull() ?: return null
        val root = entries.filterNot { it.dir }.map { it.name }.toSet()
        if ("CMakeLists.txt" in root) {
            val steps = listOf(ManualStep("Конфигурация CMake", listOf("cmake", "-S", ".", "-B", "build", "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON"), 600),
                ManualStep("Сборка CMake", listOf("cmake", "--build", "build"), 1800)) +
                if (kind == ManualProfileKind.CHECK) listOf(ManualStep("Тесты CTest", listOf("ctest", "--test-dir", "build", "--output-on-failure", "--no-tests=error"), 1800)) else emptyList()
            return ManualProfile(kind, steps)
        }
        if ("Makefile" in root) {
            val make = tree.read("Makefile", 256 * 1024).valueOrNull()?.toString(Charsets.UTF_8).orEmpty()
            val test = Regex("(?m)^(check|test)\\s*:").find(make)?.groupValues?.get(1)
            if (kind == ManualProfileKind.CHECK && test == null) return null
            return ManualProfile(kind, listOf(ManualStep("Make", listOfNotNull("make", if (kind == ManualProfileKind.CHECK) test else null), 1800)))
        }
        val argv = when {
            platform == TargetPlatform.WINDOWS && "gradlew.bat" in root -> listOf("cmd.exe", "/c", "gradlew.bat", if (kind == ManualProfileKind.CHECK) "check" else "assemble")
            platform == TargetPlatform.POSIX && "gradlew" in root -> listOf("sh", "gradlew", if (kind == ManualProfileKind.CHECK) "check" else "assemble")
            "gradlew" in root || "gradlew.bat" in root -> return null
            PYTHON_MARKERS.any { it in root } || root.any { it.endsWith(".py") } || pytestConfigured(tree, root) -> {
                val python = if (platform == TargetPlatform.WINDOWS) "python" else "python3"
                val tests = if (entries.any { it.dir && it.name == "tests" }) "tests" else "."
                when {
                    kind == ManualProfileKind.BUILD -> listOf(python, "-m", "compileall", "-q", ".")
                    pytestConfigured(tree, root) -> listOf(python, "-m", "pytest", "-q")
                    else -> listOf(python, "-c", UNITTEST, tests)
                }
            }
            else -> return null
        }
        // An Android project can have the same `gradlew` wrapper as a JVM-only
        // project; the AndroidManifest is the distinguishing marker. The saved
        // profile remains authoritative when the author has customized it.
        val android = ("gradlew" in root || "gradlew.bat" in root) &&
            (listOf("src/main") + entries.filter { it.dir && !it.name.startsWith(".") }.take(64).map { "${it.name}/src/main" }).any { dir ->
                tree.list(dir).valueOrNull()?.any { it.name == "AndroidManifest.xml" && !it.dir } == true
            }
        return ManualProfile(kind, listOf(ManualStep(if (kind == ManualProfileKind.CHECK) "Проверка проекта" else "Сборка проекта", argv, 1800)),
            needs = if (android) setOf(ManualNeed.ANDROID_SDK) else emptySet())
    }

    private fun pytestConfigured(tree: FileTree, root: Set<String>): Boolean {
        if ("pytest.ini" in root || ".pytest.ini" in root) return true
        return PYTEST_SECTIONS.any { (file, marker) ->
            file in root && tree.read(file, 128 * 1024).valueOrNull()?.toString(Charsets.UTF_8)
                ?.lineSequence()?.any { marker.matches(it.trim()) } == true
        }
    }

    private val PYTEST_SECTIONS = mapOf(
        "pyproject.toml" to Regex("\\[tool\\.pytest(?:\\.ini_options)?]\\s*(?:#.*)?"),
        "setup.cfg" to Regex("\\[tool:pytest]\\s*(?:[;#].*)?"),
        "tox.ini" to Regex("\\[pytest]\\s*(?:[;#].*)?"),
    )
    private val PYTHON_MARKERS = setOf("pyproject.toml", "requirements.txt", "setup.py", "pytest.ini", ".pytest.ini")
    private val UNITTEST = """
        import sys, unittest
        tests = unittest.defaultTestLoader.discover(sys.argv[1])
        if not tests.countTestCases():
            sys.exit("No unittest tests found. Choose the project's test runner in its CHECK profile.")
        sys.exit(not unittest.TextTestRunner(verbosity=2).run(tests).wasSuccessful())
    """.trimIndent()
}

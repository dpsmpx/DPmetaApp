package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.execution.target.TargetPlatform

/** Один подбор начального профиля для API и каталога (D-215); сохранённый профиль имеет приоритет. */
object ProjectProfileDefaults {
    /** Адаптеры предоставляются приложением, не загружаются из рабочего дерева.
     * Они предлагают профиль, а не получают право запускать команды.
     * null при совпадении означает отказ от угадывания другого профиля.
     */
    interface Adapter {
        fun matches(rootFiles: Set<String>): Boolean
        fun profile(tree: FileTree, kind: ManualProfileKind, platform: TargetPlatform): ManualProfile?
    }

    fun default(tree: FileTree, kind: ManualProfileKind, platform: TargetPlatform = TargetPlatform.POSIX,
                adapters: List<Adapter> = emptyList()): ManualProfile? {
        if (kind !in setOf(ManualProfileKind.CHECK, ManualProfileKind.BUILD)) return null
        val entries = tree.list("").valueOrNull() ?: return null
        val root = entries.filterNot { it.dir }.map { it.name }.toSet()
        val matching = adapters.filter { it.matches(root) }
        if (matching.size > 1) return null
        if (matching.size == 1) return matching.single().profile(tree, kind, platform)
            ?.takeIf { it.kind == kind && it.valid && it.unknownNames.isEmpty() }
        if ("CMakeLists.txt" in root) {
            // Не подменять пользовательские настройки другим деревом сборки.
            if ("CMakeUserPresets.json" in root) return null
            if ("CMakePresets.json" in root) return cmakePresets(tree, kind)
            val steps = listOf(ManualStep("Конфигурация CMake", listOf("cmake", "-S", ".", "-B", "build", "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON"), 600),
                ManualStep("Сборка CMake", listOf("cmake", "--build", "build"), 1800)) +
                if (kind == ManualProfileKind.CHECK) listOf(ManualStep("Тесты CTest", listOf("ctest", "--test-dir", "build", "--output-on-failure", "--no-tests=error"), 1800)) else emptyList()
            return ManualProfile(kind, steps)
        }
        val makefile = listOf("GNUmakefile", "makefile", "Makefile").firstOrNull { it in root }
        if (makefile != null) {
            val make = tree.read(makefile, 256 * 1024).valueOrNull()?.toString(Charsets.UTF_8).orEmpty()
            val test = Regex("(?m)^(check|test)\\s*:").find(make)?.groupValues?.get(1)
            if (kind == ManualProfileKind.CHECK && test == null) return null
            return ManualProfile(kind, listOf(ManualStep("Make", listOfNotNull("make", "-f", makefile, if (kind == ManualProfileKind.CHECK) test else null), 1800)))
        }
        var params = emptyList<ManualParam>()
        val argv = when {
            platform == TargetPlatform.WINDOWS && "gradlew.bat" in root -> listOf("cmd.exe", "/c", "gradlew.bat", if (kind == ManualProfileKind.CHECK) "check" else "assemble")
            platform == TargetPlatform.POSIX && "gradlew" in root -> listOf("sh", "gradlew", if (kind == ManualProfileKind.CHECK) "check" else "assemble")
            "gradlew" in root || "gradlew.bat" in root -> return null
            PYTHON_MARKERS.any { it in root } || root.any { it.endsWith(".py") } || pytestConfigured(tree, root) -> {
                val systemPython = if (platform == TargetPlatform.WINDOWS) "python" else "python3"
                // Контекст ИИ скрывает окружения. Предлагаем только стандартные
                // пути как явные варианты, не читаем их и не обещаем их наличие.
                // Системный Python остаётся первым вариантом.
                val suffix = if (platform == TargetPlatform.WINDOWS) "Scripts/python.exe" else "bin/python"
                params = listOf(ManualParam("PYTHON", "Python (venv должен существовать)",
                    listOf(systemPython, "./.venv/$suffix", "./venv/$suffix")))
                val python = "\${PYTHON}"
                val testDirs = listOf("tests", "test").filter { name -> entries.any { it.dir && it.name == name } }
                val tests = testDirs.ifEmpty { listOf(".") }
                when {
                    kind == ManualProfileKind.BUILD -> listOf(python, "-m", "compileall", "-q", "-x", PYTHON_BUILD_EXCLUDES, ".")
                    pytestConfigured(tree, root) -> listOf(python, "-m", "pytest", "-q")
                    else -> listOf(python, "-c", UNITTEST) + tests
                }
            }
            else -> return null
        }
        // Манифест отличает Android от обычного JVM Gradle; сохранённый профиль приоритетнее.
        val android = ("gradlew" in root || "gradlew.bat" in root) && hasAndroidManifest(tree, entries.filter { it.dir }.map { it.name })
        return ManualProfile(kind, listOf(ManualStep(if (kind == ManualProfileKind.CHECK) "Проверка проекта" else "Сборка проекта", argv, 1800)),
            params = params, needs = if (android) setOf(ManualNeed.ANDROID_SDK) else emptySet())
    }

    // Ограниченный обход только каталогов проекта; не заходим в кеши и исходники.
    private fun hasAndroidManifest(tree: FileTree, roots: List<String>): Boolean {
        fun manifest(path: String): Boolean = tree.list(if (path.isEmpty()) "src/main" else "$path/src/main")
            .valueOrNull()?.any { !it.dir && it.name == "AndroidManifest.xml" } == true
        if (manifest("")) return true
        val queue = ArrayDeque(roots.filter(::moduleDirectory).sorted().take(64).map { it to 1 })
        repeat(64) {
            val (path, depth) = queue.removeFirstOrNull() ?: return false
            if (manifest(path)) return true
            if (depth < 2) {
                tree.list(path).valueOrNull().orEmpty().filter { it.dir && moduleDirectory(it.name) }
                    .map { it.name }.sorted().take(64).forEach { queue.addLast("$path/$it" to depth + 1) }
            }
        }
        return false
    }

    private fun moduleDirectory(name: String): Boolean =
        !name.startsWith(".") && name !in setOf("build", "src", "gradle", "out", "node_modules", "venv", "vendor")

    // Только однозначная связка configure/build/test. Условные, наследуемые и
    // импортированные пресеты остаются для явно настроенного профиля.
    private fun cmakePresets(tree: FileTree, kind: ManualProfileKind): ManualProfile? {
        val raw = tree.read("CMakePresets.json", 256 * 1024).valueOrNull() ?: return null
        val doc = JsonParser(JsonParser.Limits(256 * 1024, 32)).parse(raw.toString(Charsets.UTF_8))
            .valueOrNull() as? JsonObject ?: return null
        val version = (doc["version"] as? JsonNumber)?.toLongExact() ?: return null
        if (version !in 2L..10L || doc["include"] != null) return null
        fun JsonObject.text(key: String): String? = (this[key] as? JsonString)?.value
        fun unique(key: String): JsonObject? {
            val items = (doc[key] as? JsonArray)?.items ?: return null
            val objects = items.map { it as? JsonObject ?: return null }
            val visible = objects.filter { (it["hidden"] as? JsonBool)?.value != true }
            val preset = visible.singleOrNull() ?: return null
            if (preset["condition"] != null || preset["inherits"] != null) return null
            return preset.takeIf { PRESET_NAME.matches(it.text("name").orEmpty()) }
        }
        val configure = unique("configurePresets")?.text("name") ?: return null
        val build = unique("buildPresets") ?: return null
        if (build.text("configurePreset") != configure) return null
        val buildName = build.text("name") ?: return null
        val steps = mutableListOf(
            ManualStep("Конфигурация CMake", listOf("cmake", "--preset", configure, "-DCMAKE_EXPORT_COMPILE_COMMANDS=ON"), 600),
            ManualStep("Сборка CMake", listOf("cmake", "--build", "--preset", buildName), 1800),
        )
        if (kind == ManualProfileKind.CHECK) {
            val test = unique("testPresets") ?: return null
            if (test.text("configurePreset") != configure) return null
            steps += ManualStep("Тесты CTest", listOf("ctest", "--preset", test.text("name") ?: return null, "--output-on-failure", "--no-tests=error"), 1800)
        }
        return ManualProfile(kind, steps)
    }

    private val PRESET_NAME = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,79}")
    private val PYTHON_BUILD_EXCLUDES = """(^|[/\\])(\.git|\.venv|venv|\.tox|\.nox|build|dist|__pycache__)([/\\]|$)"""

    private fun pytestConfigured(tree: FileTree, root: Set<String>): Boolean {
        if ("pytest.ini" in root || ".pytest.ini" in root || "pytest.toml" in root || ".pytest.toml" in root) return true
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
    private val PYTHON_MARKERS = setOf("pyproject.toml", "requirements.txt", "setup.py", "pytest.ini", ".pytest.ini", "pytest.toml", ".pytest.toml")
    private val UNITTEST = """
        import sys, unittest
        tests = unittest.TestSuite()
        for directory in sys.argv[1:]:
            tests.addTests(unittest.TestLoader().discover(directory))
        if not tests.countTestCases():
            sys.exit("No unittest tests found. Choose the project's test runner in its CHECK profile.")
        sys.exit(not unittest.TextTestRunner(verbosity=2).run(tests).wasSuccessful())
    """.trimIndent()
}

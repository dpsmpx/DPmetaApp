package com.dpsmpx.dpai.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Образцы вывода — синтетические, в формате инструментов; не копии чужих журналов. */
class BuildProblemsTest {
    private fun p(path: String, line: Int, col: Int?, sev: ProblemSeverity, msg: String) = BuildProblem(path, line, col, sev, msg)

    @Test
    fun clangAndGccWithColorsNotesAndLinkerNoise() {
        val esc = "\u001b"
        val out = """
            In file included from src/main.cpp:2:
            $esc[1minclude/shape.hpp:7:12: $esc[0;1;31merror: $esc[0munknown type name 'Vec3'$esc[0m
                7 |     Vec3 center;
                  |     ^
            src/main.cpp:14:5: warning: unused variable 'total' [-Wunused-variable]
            src/main.cpp: In function 'int main()':
            /root/projects/local/galdhold/src/world.cpp:30: error: expected ';' before '}' token
            /usr/include/c++/14/bits/stl_vector.h:1120:7: note: candidate: 'void push_back(const value_type&)'
            /usr/bin/ld: main.o: in function `main':
            main.cpp:(.text+0x1a): undefined reference to `foo()'
            ld.lld: error: undefined symbol: foo()
            clang++: error: linker command failed with exit code 1 (use -v to see invocation)
            collect2: error: ld returned 1 exit status
            make: *** [Makefile:12: all] Error 1
            g++: fatal error: no input files
            src/main.cpp:1:10: fatal error: 'missing.h' file not found
        """.trimIndent().replace("\n", "\r\n")
        val r = BuildProblems.parse(out)
        assertEquals(
            listOf(
                p("include/shape.hpp", 7, 12, ProblemSeverity.ERROR, "unknown type name 'Vec3'"),
                p("src/main.cpp", 14, 5, ProblemSeverity.WARNING, "unused variable 'total' [-Wunused-variable]"),
                p("/root/projects/local/galdhold/src/world.cpp", 30, null, ProblemSeverity.ERROR, "expected ';' before '}' token"),
                p("/usr/include/c++/14/bits/stl_vector.h", 1120, 7, ProblemSeverity.NOTE, "candidate: 'void push_back(const value_type&)'"),
                p("src/main.cpp", 1, 10, ProblemSeverity.ERROR, "'missing.h' file not found"),
            ),
            r.items,
        )
        assertEquals("ошибок: 3 · предупреждений: 1", r.summary())
    }

    @Test
    fun kotlinGradleAndJava() {
        val out = """
            e: file:///root/projects/me/app/src/main/kotlin/My%20App.kt:12:5 Unresolved reference 'foo'.
            w: file:///root/projects/me/app/build.gradle.kts:3:1 'kotlinOptions' is deprecated.
            e: /p/Old.kt: (4, 9): Type mismatch: inferred type is String but Int was expected
            main.kt:3:13: error: unresolved reference 'prinln'.
            src/Main.java:5: error: cannot find symbol
            > Task :app:compileKotlin FAILED
            FAILURE: Build failed with an exception.
        """.trimIndent()
        assertEquals(
            listOf(
                p("/root/projects/me/app/src/main/kotlin/My App.kt", 12, 5, ProblemSeverity.ERROR, "Unresolved reference 'foo'."),
                p("/root/projects/me/app/build.gradle.kts", 3, 1, ProblemSeverity.WARNING, "'kotlinOptions' is deprecated."),
                p("/p/Old.kt", 4, 9, ProblemSeverity.ERROR, "Type mismatch: inferred type is String but Int was expected"),
                p("main.kt", 3, 13, ProblemSeverity.ERROR, "unresolved reference 'prinln'."),
                p("src/Main.java", 5, null, ProblemSeverity.ERROR, "cannot find symbol"),
            ),
            BuildProblems.parse(out).items,
        )
    }

    @Test
    fun pythonTracebacksLintersAndPytest() {
        val out = """
            Traceback (most recent call last):
              File "/root/projects/me/tool/run.py", line 40, in <module>
                main()
              File "<frozen runpy>", line 88, in _run_code
              File "/root/projects/me/tool/core.py", line 12, in main
                value = parse(text)
                        ^^^^^^^^^^^
              File "/root/projects/me/tool/.venv/lib/python3.12/site-packages/lib.py", line 7, in parse
                raise ValueError("bad")
            ValueError: bad input
              File "/root/projects/me/tool/broken.py", line 3
                print(
                     ^
            SyntaxError: '(' was never closed
            core.py:12: error: Incompatible types in assignment  [assignment]
            core.py:1:8: F401 [*] `os` imported but unused
            ./core.py:2:1: E302 expected 2 blank lines, found 1
            tests/test_core.py:21: AssertionError
            core.py:5:1: just a line that is not a finding
        """.trimIndent()
        val r = BuildProblems.parse(out).items
        assertEquals(
            listOf(
                p("/root/projects/me/tool/.venv/lib/python3.12/site-packages/lib.py", 7, null, ProblemSeverity.ERROR, "ValueError: bad input"),
                p("/root/projects/me/tool/core.py", 12, null, ProblemSeverity.NOTE, "вызвано отсюда: ValueError: bad input"),
                p("/root/projects/me/tool/run.py", 40, null, ProblemSeverity.NOTE, "вызвано отсюда: ValueError: bad input"),
                p("/root/projects/me/tool/broken.py", 3, null, ProblemSeverity.ERROR, "SyntaxError: '(' was never closed"),
                p("core.py", 12, null, ProblemSeverity.ERROR, "Incompatible types in assignment  [assignment]"),
                p("core.py", 1, 8, ProblemSeverity.WARNING, "F401 [*] `os` imported but unused"),
                p("./core.py", 2, 1, ProblemSeverity.WARNING, "E302 expected 2 blank lines, found 1"),
                p("tests/test_core.py", 21, null, ProblemSeverity.ERROR, "AssertionError"),
            ),
            r,
        )
    }

    @Test
    fun msvcCmakeAndRust() {
        val out = """
            C:\Users\me\src\game\main.cpp(42,17): error C2065: 'player': undeclared identifier
            src\render.cpp(7): warning C4244: conversion from 'double' to 'float'
            CMake Error at CMakeLists.txt:12 (add_executable):
              Cannot find source file:
            CMake Warning (dev) at cmake/deps.cmake:3 (find_package):
            error[E0425]: cannot find value `x` in this scope
             --> src/main.rs:2:5
            warning: unused variable: `y`
              --> src/lib.rs:10:9
            error: aborting due to 1 previous error
        """.trimIndent()
        assertEquals(
            listOf(
                p("C:\\Users\\me\\src\\game\\main.cpp", 42, 17, ProblemSeverity.ERROR, "C2065: 'player': undeclared identifier"),
                p("src\\render.cpp", 7, null, ProblemSeverity.WARNING, "C4244: conversion from 'double' to 'float'"),
                p("CMakeLists.txt", 12, null, ProblemSeverity.ERROR, "add_executable: Cannot find source file:"),
                p("cmake/deps.cmake", 3, null, ProblemSeverity.WARNING, "find_package:"),
                p("src/main.rs", 2, 5, ProblemSeverity.ERROR, "cannot find value `x` in this scope"),
                p("src/lib.rs", 10, 9, ProblemSeverity.WARNING, "unused variable: `y`"),
            ),
            BuildProblems.parse(out).items,
        )
    }

    @Test
    fun externalCompilerRuleCodesRemainInDiagnostics() {
        val out = """
            src/main.dpm:3:7: error[E0101]: unknown name
            src/lib.dpm:8:2: warning[W0001]: example
            src/lib.dpm:9:2: note: declared here
        """.trimIndent()
        assertEquals(listOf(
            p("src/main.dpm", 3, 7, ProblemSeverity.ERROR, "[E0101] unknown name"),
            p("src/lib.dpm", 8, 2, ProblemSeverity.WARNING, "[W0001] example"),
            p("src/lib.dpm", 9, 2, ProblemSeverity.NOTE, "declared here"),
        ), BuildProblems.parse(out).items)
    }

    @Test
    fun androidLintAndUndefinedBehaviorDiagnostics() {
        val out = """
            app/src/main/AndroidManifest.xml:12: Error: Exported component [ExportedReceiver]
            app/src/main/res/layout/main.xml:8: Warning: Missing content description [ContentDescription]
            src/math.cpp:17:8: runtime error: signed integer overflow
            src/main.cpp:5:4: warning: use nullptr [modernize-use-nullptr]
        """.trimIndent()
        assertEquals(listOf(
            p("app/src/main/AndroidManifest.xml", 12, null, ProblemSeverity.ERROR, "Exported component [ExportedReceiver]"),
            p("app/src/main/res/layout/main.xml", 8, null, ProblemSeverity.WARNING, "Missing content description [ContentDescription]"),
            p("src/math.cpp", 17, 8, ProblemSeverity.ERROR, "signed integer overflow"),
            p("src/main.cpp", 5, 4, ProblemSeverity.WARNING, "use nullptr [modernize-use-nullptr]"),
        ), BuildProblems.parse(out).items)
    }

    @Test
    fun unrepresentableLineNumbersDoNotAbortOtherFindings() {
        val out = """
            src/math.cpp:999999999999999999999:8: runtime error: invalid
            app/src/main/AndroidManifest.xml:99999999999999999: Error: invalid
            CMake Error at CMakeLists.txt:99999999999999999 (test):
              invalid
            src/main.cpp:4:2: error: valid
        """.trimIndent()
        assertEquals(listOf(p("src/main.cpp", 4, 2, ProblemSeverity.ERROR, "valid")), BuildProblems.parse(out).items)
    }

    @Test
    fun noiseIsNotAFinding() {
        val out = """
            12:30:45 INFO started
            https://example.com/docs.html:80: see the guide
            Version 1.2.3 build ok
            [Код выхода: 1]
            Error: something failed
            ERROR in ./src/app.ts
        """.trimIndent()
        assertEquals(emptyList(), BuildProblems.parse(out).items)
        assertEquals("", BuildProblems.parse("").summary())
    }

    @Test
    fun duplicatesCollapseAndLimitIsReported() {
        val line = "a.cpp:1:1: error: x"
        assertEquals(1, BuildProblems.parse("$line\n$line\n").items.size)
        val many = (1..20).joinToString("\n") { "a.cpp:$it:1: error: x" }
        val r = BuildProblems.parse(many, limit = 5)
        assertEquals(5, r.items.size)
        assertTrue(r.limited)
        assertEquals("ошибок: 5 · показаны первые 5", r.summary())
    }

    @Test
    fun relativePathsResolveInsideRootOnly() {
        val root = "/root/projects/me/galdhold"
        assertEquals("src/main.cpp", BuildProblems.relative("/root/projects/me/galdhold/src/main.cpp", root))
        assertEquals("src/main.cpp", BuildProblems.relative("src/main.cpp", root))
        assertEquals("src/main.cpp", BuildProblems.relative("./src/../src/./main.cpp", root))
        assertEquals("include/a.h", BuildProblems.relative("../include/a.h", root, cwd = "$root/build"))
        assertEquals("My App.kt", BuildProblems.relative("file:///root/projects/me/galdhold/My%20App.kt", root))
        assertEquals("main.cpp", BuildProblems.relative("main.cpp", "$root/"))
        assertNull(BuildProblems.relative("/usr/include/stdio.h", root))
        assertNull(BuildProblems.relative("/root/projects/me/galdhold-old/a.cpp", root), "соседняя папка с общим началом имени — не внутри")
        assertNull(BuildProblems.relative("../../etc/passwd", root))
        assertNull(BuildProblems.relative(root, root))
        // Windows: обе косые черты, регистр диска и папок не важен.
        assertEquals("src/main.cpp", BuildProblems.relative("c:\\users\\me\\game\\src\\main.cpp", "C:\\Users\\Me\\Game"))
        assertEquals("src/render.cpp", BuildProblems.relative("src\\render.cpp", "C:/Users/Me/Game"))
    }

    @Test
    fun kotlinRelativeAndWindowsFileUri() {
        val out = """
            e: src/main.kt:3:7 Unresolved reference
            w: file:///C:/Work/My%20Project/build.gradle.kts:9:2 Deprecated API
        """.trimIndent()
        assertEquals(listOf(
            p("src/main.kt", 3, 7, ProblemSeverity.ERROR, "Unresolved reference"),
            p("C:/Work/My Project/build.gradle.kts", 9, 2, ProblemSeverity.WARNING, "Deprecated API"),
        ), BuildProblems.parse(out).items)
    }

    @Test
    fun kotlinRawWindowsAndUnixPathsRemainReadable() {
        val out = """
            e: C:\Work\Main.kt:2:4 bad
            w: /work/Name With Space.kt:5:6 warning
        """.trimIndent()
        assertEquals(listOf(
            p("C:\\Work\\Main.kt", 2, 4, ProblemSeverity.ERROR, "bad"),
            p("/work/Name With Space.kt", 5, 6, ProblemSeverity.WARNING, "warning"),
        ), BuildProblems.parse(out).items)
    }

    @Test
    fun unicodeAndPlusInFileUriArePreserved() {
        assertEquals("тест+😀.kt", BuildProblems.relative("file:///p/%D1%82%D0%B5%D1%81%D1%82+%F0%9F%98%80.kt", "/p"))
        assertEquals("тест+😀.kt", BuildProblems.relative("file:///p/тест+😀.kt", "/p"))
    }

    @Test
    fun encodedPercentIsNotDecodedTwice() {
        assertEquals("a%20b.kt", BuildProblems.relative("file:///p/a%2520b.kt", "/p"))
        val issue = BuildProblems.parse("e: file:///p/a%2520b.kt:1:2 bad").items.single()
        assertEquals("/p/a%20b.kt", issue.path)
        assertEquals("a%20b.kt", BuildProblems.relative(issue.path, "/p"))
    }

    @Test
    fun windowsUriResolvesInsideCaseInsensitiveRoot() {
        assertEquals("src/a.kt", BuildProblems.relative("file:///c:/WORK/src/a.kt", "C:/Work"))
        assertNull(BuildProblems.relative("file:///d:/WORK/src/a.kt", "C:/Work"))
    }

    @Test
    fun filesystemRootsAreHandledWithoutCrossingVolumes() {
        assertEquals("a.kt", BuildProblems.relative("/a.kt", "/"))
        assertEquals("a.kt", BuildProblems.relative("c:/a.kt", "C:/"))
        assertNull(BuildProblems.relative("D:/a.kt", "C:/"))
        assertNull(BuildProblems.relative("C:/a.kt", "/"))
    }

    @Test
    fun invalidRemoteOrMalformedUriDoesNotBecomeLocalFinding() {
        for (uri in listOf("file://host/p/a.kt", "https://host/p/a.kt", "file:///p/a%ZZ.kt",
            "file:///p/%FF.kt", "file:///p/a.kt?x=1", "file:///p/a.kt#fragment")) {
            assertNull(BuildProblems.relative(uri, "/p"))
        }
        assertEquals(emptyList(), BuildProblems.parse("e: file://host/p/a.kt:1:2 bad").items)
        assertEquals(emptyList(), BuildProblems.parse("e: file:///p/%FF.kt:1:2 bad").items)
    }

    @Test
    fun encodedTraversalAndControlCharactersAreRejected() {
        assertNull(BuildProblems.relative("file:///p/%2e%2e/a.kt", "/p"))
        assertNull(BuildProblems.relative("file:///p/a%00.kt", "/p"))
        assertNull(BuildProblems.relative("file:///p/a%0A.kt", "/p"))
    }

    @Test
    fun unknownRootAndBlankPathAreNotLocations() {
        assertNull(BuildProblems.relative("a.kt", ""))
        assertNull(BuildProblems.relative("a.kt", "relative"))
        assertNull(BuildProblems.relative("", "/p", "/p/src"))
    }

    @Test
    fun invalidColumnDoesNotCreateNavigableFinding() {
        val out = """
            src/a.cpp:1:999999999999999999: error: invalid
            src/a.cpp:1:0: error: invalid
            src/a.cpp(1,0): error C1000: invalid
            e: src/a.kt:1:0 invalid
            src/a.cpp:2: error: valid
        """.trimIndent()
        assertEquals(listOf(p("src/a.cpp", 2, null, ProblemSeverity.ERROR, "valid")), BuildProblems.parse(out).items)
    }

    @Test
    fun barePythonExceptionAndValidFrameAreRecognized() {
        val out = """
              File "app.py", line 7, in main
                raise Exception("oops")
            Exception: oops
        """.trimIndent()
        assertEquals(listOf(p("app.py", 7, null, ProblemSeverity.ERROR, "Exception: oops")), BuildProblems.parse(out).items)
    }

    @Test
    fun pythonTracebackKeepsOnlyLastTenValidFrames() {
        val out = (1..25).joinToString("\n") { "  File \"app.py\", line $it, in main" } +
            "\n  File \"bad.py\", line 99999999999999999999, in main\nException: failed"
        val findings = BuildProblems.parse(out).items
        assertEquals((25 downTo 16).toList(), findings.map { it.line })
        assertEquals(ProblemSeverity.ERROR, findings.first().severity)
        assertTrue(findings.drop(1).all { it.severity == ProblemSeverity.NOTE })
    }

    @Test
    fun staleRustHeaderIsNotAttachedToUnrelatedLocation() {
        val out = """
            error: older
            other build output
             --> src/other.rs:3:5
            warning: current
             --> src/main.rs:4:2
        """.trimIndent()
        assertEquals(listOf(p("src/main.rs", 4, 2, ProblemSeverity.WARNING, "current")), BuildProblems.parse(out).items)
    }
}

package com.dpsmpx.dpmeta.app

import com.dpsmpx.dpmeta.app.data.Licenses
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** «О программе» (F-50, A-12): лицензии компонентов — строки документов происхождения, как в APK. */
class LicensesTest {
    @Test
    fun tablesWithLicenseColumnExceptIdeas() {
        val md = """
            # Происхождение
            ## Зависимости
            | Компонент | Версия | Лицензия | Зачем |
            |---|---|---|---|
            | RE2/J (`com.google.re2j:re2j`) | 1.8 | BSD-3-Clause | поиск |
            | [JSch](https://github.com/mwiede/jsch) | 2.27.3 | **BSD-3-Clause** | SSH |
            ## Двоичные файлы
            | Файл | SHA-256 | Лицензия |
            |:---|---|---:|
            | proot | abc | GPL-2.0 |
            ## Идеи
            | Идея | Откуда | Лицензия, дата | Где здесь |
            |---|---|---|---|
            | очередь | DP-Verify | свой код | здесь |
            Обычный текст | с чертой
        """.trimIndent()
        val rows = Licenses.parse("AI", md)
        assertEquals(
            listOf(
                Licenses.Row("AI · Зависимости", "RE2/J (com.google.re2j:re2j)", "1.8", "BSD-3-Clause"),
                Licenses.Row("AI · Зависимости", "JSch", "2.27.3", "BSD-3-Clause"),
                Licenses.Row("AI · Двоичные файлы", "proot", null, "GPL-2.0"),
            ),
            rows,
        )
    }

    @Test fun runtimeGraphListsTransitivesAndFlagsUnknownWithoutInventingLicense() {
        val document = "Repository: https://github.com/example/project\n\n| Компонент | Версия | Лицензия |\n|---|---|---|\n| X | 1 | MIT |"
        val report = Licenses.load { path ->
            when {
                path.endsWith("runtime-components.txt") -> "androidx.lifecycle:lifecycle-runtime:2.9.4\norg.slf4j:slf4j-api:1.7.30\nunknown:lib:1\nunknown:lib:1\ninvalid\n"
                path.endsWith("THIRD_PARTY_RUNTIME.tsv") -> "androidx.lifecycle:lifecycle-runtime:2.9.4\tApache-2.0\thttps://example.org/a\norg.slf4j:slf4j-api:1.7.30\tMIT\thttps://example.org/b\n"
                else -> document
            }
        }
        val graph = report.rows.filter { it.section == "Gradle runtime graph" }
        assertEquals(3, graph.size)
        assertEquals(listOf("Apache-2.0", "MIT", ""), graph.map { it.license })
        assertEquals(listOf("unknown:lib:1", "invalid"), report.warnings)
        assertEquals("https://github.com/example/project", report.repository)
    }

    @Test fun repositoryLinkComesOnlyFromTrustedBundledNoticeAndRejectsOtherSchemes() {
        val document = "| Компонент | Лицензия |\n|---|---|\n| X | MIT |"
        for (invalid in listOf("javascript:alert(1)", "https://github.com.example.org/a/b", "https://github.com/a/..",
            "https://github.com/a/b?token=value", "https://github.com/a/b\nRepository: https://github.com/c/d")) {
            val report = Licenses.load { path ->
                when {
                    path.endsWith("runtime-components.txt") -> "androidx.core:core:1"
                    path.endsWith("THIRD_PARTY.md") -> "Repository: $invalid\n\n$document"
                    else -> document
                }
            }
            assertEquals(null, report.repository)
            assertTrue("about/THIRD_PARTY.md" in report.warnings)
        }
    }

    @Test fun missingAssetIsVisibleRatherThanAnEmptySuccessfulInventory() {
        val report = Licenses.load { null }
        assertEquals(5, report.warnings.size)
        assertTrue(report.rows.isEmpty())
    }

    @Test fun exactCatalogRejectsVersionChangeAndDuplicateEntries() {
        val catalog = "androidx.core:core:1\tApache-2.0\thttps://example.org/source\n"
        assertEquals(mapOf("androidx.core:core:1" to "Apache-2.0"), Licenses.runtimeCatalog(catalog))
        assertEquals(null, Licenses.runtimeCatalog(catalog + catalog))
        assertEquals(null, Licenses.runtimeCatalog("androidx.core:core:1\t\thttps://example.org"))
        val report = Licenses.load { path ->
            when {
                path.endsWith("runtime-components.txt") -> "androidx.core:core:2"
                path.endsWith("THIRD_PARTY_RUNTIME.tsv") -> catalog
                else -> "Repository: https://github.com/example/project\n| Компонент | Лицензия |\n|---|---|\n| X | MIT |"
            }
        }
        assertTrue("androidx.core:core:2" in report.warnings)
        assertEquals("", report.rows.single { it.section == "Gradle runtime graph" }.license)
    }

    @Test fun extraNoticesCoverActualAlpineRootfsAndEmbeddedLibraries() {
        val root = File(System.getProperty("corpus.repo") ?: error("нет corpus.repo"))
        val rows = Licenses.parse("Notices", File(root, "docs/THIRD_PARTY.md").readText())
        assertEquals(16, rows.count { it.section.endsWith("Alpine rootfs 3.24.3") })
        assertTrue(rows.all { it.license.isNotBlank() })
        assertTrue(rows.any { it.component == "JZlib" } && rows.any { it.component == "jBCrypt" })
        assertTrue(rows.any { it.component == "Eclipse JDT annotations" })
        assertTrue(rows.any { it.component == "Kaldi" } && rows.any { it.component == "OpenFST" })
        assertEquals(112, Licenses.runtimeCatalog(File(root, "docs/THIRD_PARTY_RUNTIME.tsv").readText())?.size)
    }

    /** A-12: документы репозитория (они же — в APK) дают лицензию каждой строке. */
    @Test
    fun repositoryProvenanceHasLicenseForEveryRow() {
        val root = File(System.getProperty("corpus.repo") ?: error("нет corpus.repo"))
        val rows = listOf("docs/PROVENANCE.md" to "DPmetaApp", "dpai/docs/PROVENANCE.md" to "AI").flatMap { (path, name) -> Licenses.parse(name, File(root, path).readText()) }
        assertTrue(rows.size > 30, "строк лицензий: ${rows.size}")
        assertEquals(emptyList(), rows.filter { it.license.isBlank() }, "у каждой строки — лицензия")
        assertTrue(rows.any { "JGit" in it.component } && rows.any { "Sora" in it.component || "sora" in it.component.lowercase() }, rows.map { it.component }.toString())
    }
}

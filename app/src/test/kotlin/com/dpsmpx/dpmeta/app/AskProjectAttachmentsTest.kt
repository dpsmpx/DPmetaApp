package com.dpsmpx.dpmeta.app

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.app.screens.AskActions.AttachedDocument
import com.dpsmpx.dpmeta.app.ui.ProjectAttachment
import com.dpsmpx.dpmeta.app.ui.attachmentEntries
import com.dpsmpx.dpmeta.app.ui.readProjectAttachments
import com.dpsmpx.dpmeta.github.GitHub
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AskProjectAttachmentsTest {
    @Test
    fun folderOnlyOffersValidChildrenAndTextCandidates() {
        val folder = GitHub.Entry("sources", "docs/sources", true)
        val note = GitHub.Entry("notes.md", "docs/notes.md", false)
        val listed = listOf(
            note, note, folder,
            GitHub.Entry("other.md", "elsewhere/other.md", false),
            GitHub.Entry("..", "docs/..", true),
            GitHub.Entry("child/file.md", "docs/child/file.md", false),
            GitHub.Entry(".env", "docs/.env", false),
            GitHub.Entry("figure.png", "docs/figure.png", false),
        )
        assertEquals(listOf(folder, note), attachmentEntries("docs", listed))
    }

    @Test
    fun aFailedFileDoesNotDiscardTheOtherSelectedSnapshots() = runBlocking {
        val readme = ProjectAttachment("Alpha", "README.md")
        val missing = ProjectAttachment("Alpha", "docs/missing.md")
        val binary = ProjectAttachment("Beta", "data.dat")
        val source = ProjectAttachment("Beta", "src/main.kt")
        val paths = listOf(readme, missing, binary, source)
        val reads = mutableListOf<ProjectAttachment>()
        val (files, errors) = readProjectAttachments(paths) { ref ->
            reads += ref
            when (ref) {
                readme -> Outcome.success("# Readme")
                binary -> Outcome.success("bytes\u0000")
                source -> Outcome.success("val answer = 42")
                else -> Outcome.failure(DiagCode.GITHUB_NOT_FOUND, "файла нет")
            }
        }
        assertEquals(paths, reads)
        assertEquals(listOf(
            AttachedDocument("Alpha:README.md", "README.md", "# Readme"),
            AttachedDocument("Beta:src/main.kt", "src/main.kt", "val answer = 42"),
        ), files)
        assertEquals("Alpha:docs/missing.md — файла нет", errors[0])
        assertTrue(errors[1].startsWith("Beta:data.dat"))
        assertEquals(2, errors.size)
    }

    @Test
    fun refusedGitHubLoginEndsTheBatchAndKeepsFilesAlreadyRead() = runBlocking {
        val local = ProjectAttachment("Alpha", "README.md")
        val remote = ProjectAttachment("Beta", "notes.md")
        val remaining = ProjectAttachment("Beta", "TODO.md")
        val (files, errors) = readProjectAttachments(listOf(local, remote, remaining)) { ref ->
            when (ref) {
                local -> Outcome.success("local")
                remote -> Outcome.failure(DiagCode.GITHUB_AUTH_EXPIRED, "нет входа")
                else -> error("no repeated authentication request")
            }
        }
        assertEquals(listOf(AttachedDocument("Alpha:README.md", "README.md", "local")), files)
        assertEquals(listOf("Beta:notes.md — нет входа", "Осталось прочитать файлов: 1"), errors)
    }
}

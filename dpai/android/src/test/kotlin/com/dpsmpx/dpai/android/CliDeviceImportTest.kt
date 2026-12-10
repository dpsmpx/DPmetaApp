package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.chatui.ChatDocument
import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.target.TargetPlatform
import com.dpsmpx.dpai.files.FileEntry
import com.dpsmpx.dpai.files.FileMeta
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.WorkspaceLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CliDeviceImportTest {
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(52))
    private val target = TargetEntry(ids.next(IdKinds.TARGET), "Linux", "localhost", 22, "user",
        TargetPlatform.POSIX, "dpai", inApp = true)
    private val project = ProjectEntry(ids.next(IdKinds.PROJECT), ids.next(IdKinds.REPOSITORY), target.id,
        "/root/project", "/root/trees", "main", emptyList())
    private val location = WorkspaceLocation(project.project, project.repository, target.id, ids.next(IdKinds.TASK),
        ids.next(IdKinds.WORKTREE), "/root/trees/task", "task")
    private val place = ChatProjectFiles(project, target, location, ContextProfile())
    private val folder = cliDeviceImportFolder(RandomSource.seeded(53))
    private val document = ChatDocument("data.bin", byteArrayOf(0, -1, 42))

    private class ImportTree : FileTree {
        var listed: Outcome<List<FileEntry>> = Outcome.success(emptyList())
        var writeError: Outcome.Failure? = null
        var readError: Outcome.Failure? = null
        var reportedSize: Long? = null
        var readBack: ByteArray? = null
        var stored: ByteArray? = null
        val calls = mutableListOf<String>()
        override fun list(dir: String): Outcome<List<FileEntry>> {
            calls += "list:$dir"
            return listed
        }
        override fun write(path: String, bytes: ByteArray): Outcome<FileMeta> {
            calls += "write:$path"
            writeError?.let { return it }
            stored = bytes.copyOf()
            return Outcome.success(FileMeta(reportedSize ?: bytes.size.toLong(), 1))
        }
        override fun read(path: String, maxBytes: Long): Outcome<ByteArray> {
            calls += "read:$path:$maxBytes"
            readError?.let { return it }
            return Outcome.success((readBack ?: checkNotNull(stored)).copyOf())
        }
        override fun delete(path: String): Outcome<Unit> = error("импорт не удаляет файлы")
    }

    private fun copy(tree: ImportTree, input: ChatDocument = document,
                     selected: ChatProjectFiles = place, entries: List<ChatFileAttachments.Entry> = emptyList()) =
        copyCliDeviceFile(selected, tree, input, folder, entries)

    private fun code(result: Outcome<*>) = assertIs<Outcome.Failure>(result).errors.single().code

    @Test
    fun exactBinaryCopyProducesBoundReferenceAfterReadBack() {
        val tree = ImportTree()
        val entry = copy(tree).valueOrNull()!!
        val path = "$folder/data.bin"
        assertEquals(listOf("list:", "write:$path", "read:$path:3"), tree.calls)
        assertEquals(path, entry.name)
        assertEquals(place.revision, entry.projectRevision)
        assertTrue(entry.reference)
        assertTrue(tree.stored!!.contentEquals(document.bytes))
    }

    @Test
    fun emptyFileIsVerifiedWithZeroByteLimit() {
        val tree = ImportTree()
        assertTrue(copy(tree, document.copy(bytes = byteArrayOf())).isSuccess)
        assertEquals("read:$folder/data.bin:0", tree.calls.last())
    }

    @Test
    fun identicalSizeDifferentBytesDoesNotProduceReference() {
        val tree = ImportTree().apply { readBack = byteArrayOf(0, -1, 43) }
        assertEquals(DiagCode.STORAGE_IO_FAILED, code(copy(tree)))
        assertTrue(tree.stored!!.contentEquals(document.bytes))
    }

    @Test
    fun truncatedOrUnexpectedExtraBytesAreRejected() {
        for (bytes in listOf(byteArrayOf(0, -1), byteArrayOf(0, -1, 42, 0))) {
            val tree = ImportTree().apply { readBack = bytes }
            assertEquals(DiagCode.STORAGE_IO_FAILED, code(copy(tree)))
        }
    }

    @Test
    fun incorrectReportedSizeStopsBeforeReadBack() {
        val tree = ImportTree().apply { reportedSize = 2 }
        assertEquals(DiagCode.STORAGE_IO_FAILED, code(copy(tree)))
        assertEquals(2, tree.calls.size)
    }

    @Test
    fun readBackFailurePreservesCopyAndDiagnostic() {
        val failure = Outcome.failure(DiagCode.SSH_CONNECTION_FAILED, "связь прервана")
        val tree = ImportTree().apply { readError = failure }
        assertEquals(failure, copy(tree))
        assertTrue(tree.stored!!.contentEquals(document.bytes))
    }

    @Test
    fun writeFailureDoesNotReadOrDelete() {
        val failure = Outcome.failure(DiagCode.STORAGE_IO_FAILED, "запись не удалась")
        val tree = ImportTree().apply { writeError = failure }
        assertEquals(failure, copy(tree))
        assertEquals(2, tree.calls.size)
        assertEquals(null, tree.stored)
    }

    @Test
    fun listFailureDoesNotWrite() {
        val failure = Outcome.failure(DiagCode.SSH_CONNECTION_FAILED, "список не получен")
        val tree = ImportTree().apply { listed = failure }
        assertEquals(failure, copy(tree))
        assertEquals(listOf("list:"), tree.calls)
    }

    @Test
    fun caseInsensitiveCollisionDoesNotReplaceExistingEntry() {
        val tree = ImportTree().apply {
            listed = Outcome.success(listOf(FileEntry(folder.uppercase(), false, 1, 1)))
        }
        assertEquals(DiagCode.STATE_CONFLICT, code(copy(tree)))
        assertEquals(listOf("list:"), tree.calls)
    }

    @Test
    fun staleBindingDoesNotTouchTree() {
        val tree = ImportTree()
        val old = ChatFileAttachments.Entry("old.txt", "old", "old-revision")
        assertEquals(DiagCode.STATE_CONFLICT, code(copy(tree, entries = listOf(old))))
        assertTrue(tree.calls.isEmpty())
    }

    @Test
    fun restrictedContextDoesNotTouchTree() {
        val tree = ImportTree()
        val scoped = place.copy(profile = ContextProfile(mode = ContextMode.SCOPED, roots = listOf("src")))
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, code(copy(tree, selected = scoped)))
        assertTrue(tree.calls.isEmpty())
    }
}

package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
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
import java.io.InputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    private val original = byteArrayOf(0, -1, 42)
    private val document = document(original)

    private fun document(bytes: ByteArray) = CliImportFile("data.bin", bytes.size.toLong(), Hashing.sha256(bytes), bytes::inputStream)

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
        override fun write(path: String, bytes: ByteArray): Outcome<FileMeta> = error("импорт пишет потоком")
        override fun writeFrom(path: String, input: InputStream): Outcome<FileMeta> {
            calls += "write:$path"
            writeError?.let { return it }
            val bytes = input.readBytes()
            stored = bytes
            return Outcome.success(FileMeta(reportedSize ?: bytes.size.toLong(), 1))
        }
        override fun read(path: String, maxBytes: Long): Outcome<ByteArray> = error("импорт читает потоком")
        override fun copy(path: String, maxBytes: Long, cancelled: () -> Boolean, sink: (ByteArray, Int) -> Unit): Outcome<Long> {
            calls += "read:$path:$maxBytes"
            readError?.let { return it }
            val bytes = readBack ?: checkNotNull(stored)
            for (byte in bytes) sink(byteArrayOf(byte), 1)
            return Outcome.success(bytes.size.toLong())
        }
        override fun delete(path: String): Outcome<Unit> = error("импорт не удаляет файлы")
    }

    private fun copy(tree: ImportTree, input: CliImportFile = document,
                     selected: ChatProjectFiles = place, entries: List<ChatFileAttachments.Entry> = emptyList(),
                     cancelled: () -> Boolean = { false }) =
        copyCliDeviceFile(selected, tree, input, folder, entries, cancelled)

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
        assertTrue(tree.stored!!.contentEquals(original))
    }

    @Test
    fun emptyFileIsVerifiedWithZeroByteLimit() {
        val tree = ImportTree()
        assertTrue(copy(tree, document(byteArrayOf())).isSuccess)
        assertEquals("read:$folder/data.bin:0", tree.calls.last())
    }

    @Test
    fun identicalSizeDifferentBytesDoesNotProduceReference() {
        val tree = ImportTree().apply { readBack = byteArrayOf(0, -1, 43) }
        assertEquals(DiagCode.STORAGE_IO_FAILED, code(copy(tree)))
        assertTrue(tree.stored!!.contentEquals(original))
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
        assertTrue(tree.stored!!.contentEquals(original))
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

    @Test
    fun cancelledImportDoesNotTouchTree() {
        val tree = ImportTree()
        assertEquals(DiagCode.CANCELLED_BY_USER, code(copy(tree, cancelled = { true })))
        assertTrue(tree.calls.isEmpty())
    }

    @Test
    fun selectedFileLargerThanPreviousLimitIsStagedInChunksAndCleanedUp() {
        val cache = Files.createTempDirectory("cli-import-test").toFile()
        try {
            val size = 9L * 1024 * 1024
            val read = stageCliDeviceFile(cache, document.name, generated(size), { false }) { file ->
                assertEquals(size, file.size)
                assertEquals(1, cache.listFiles()!!.size)
                val local = com.dpsmpx.dpai.files.LocalTree(cache.toPath())
                val result = copyCliDeviceFile(place, local, file, folder, emptyList()) { false }
                assertTrue(result.isSuccess)
                assertEquals(size, cache.resolve("$folder/${file.name}").length())
                result
            }
            assertTrue(read.isSuccess)
            assertEquals(listOf(folder), cache.list()!!.toList())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun oversizeAndCancellationDiscardTheSnapshotWithoutOpeningTheWorkspace() {
        val cache = Files.createTempDirectory("cli-import-test").toFile()
        try {
            var entered = false
            val oversized = stageCliDeviceFile(cache, document.name, generated(CLI_DEVICE_IMPORT_BYTES + 1), { false }) {
                entered = true
                Outcome.success(Unit)
            }
            val stopped = stageCliDeviceFile(cache, document.name, generated(3), { true }) {
                entered = true
                Outcome.success(Unit)
            }
            assertEquals(DiagCode.VALUE_INVALID, code(oversized))
            assertEquals(DiagCode.CANCELLED_BY_USER, code(stopped))
            assertFalse(entered)
            assertTrue(cache.listFiles()!!.isEmpty())
        } finally {
            cache.deleteRecursively()
        }
    }

    private fun generated(size: Long): InputStream = object : InputStream() {
        private var left = size
        override fun read(): Int = error("ожидается чтение буфером")
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            assertTrue(length in 1..64 * 1024)
            if (left == 0L) return -1
            val n = minOf(left, length.toLong()).toInt()
            bytes.fill(42, offset, offset + n)
            left -= n
            return n
        }
    }
}

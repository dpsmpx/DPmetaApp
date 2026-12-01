package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.FileEntry
import com.dpsmpx.dpai.files.FileMeta
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.storage.vfs.Vfs
import java.io.IOException
import java.nio.file.Path
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class WorkspaceChangesTest {
    @TempDir lateinit var dir: Path
    private val cipher = object : DraftCipher {
        private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun seal(record: String, bytes: ByteArray): Outcome<ByteArray> {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key); updateAAD(record.toByteArray()) }
            return Outcome.success(c.iv + c.doFinal(bytes))
        }
        override fun open(record: String, bytes: ByteArray): Outcome<ByteArray> = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12)); updateAAD(record.toByteArray()) }
            Outcome.success(c.doFinal(bytes, 12, bytes.size - 12))
        } catch (_: GeneralSecurityException) { Outcome.failure(DiagCode.STORAGE_CORRUPTED, "копия недоступна") }
    }
    private fun store(vfs: Vfs = NioVfs(dir)) = WorkspaceChangeStore(vfs, cipher)
    private fun files() = listOf(WorkspaceBytes("a.kt", "foo".toByteArray(), "bar".toByteArray()), WorkspaceBytes("b.kt", "foo".toByteArray(), "bar".toByteArray()))
    private fun plan() = WorkspaceEditPlan(files().map { WorkspaceTextChange(it.path, "file:///p/${it.path}", "foo", "bar", emptyList()) })

    @Test fun apiTaskRuntimeWritesOnlyItsOwnedWorktreeAndDeclaredFile() {
        val ids = com.dpsmpx.dpai.core.ids.IdGenerator(com.dpsmpx.dpai.core.clock.ManualClock(), com.dpsmpx.dpai.core.clock.RandomSource.seeded(226))
        val kinds = com.dpsmpx.dpai.core.ids.IdKinds
        val target = TargetEntry(ids.next(kinds.TARGET), "Linux", "", 22, "", com.dpsmpx.dpai.execution.target.TargetPlatform.POSIX, "dpai", inApp = true)
        val project = ProjectEntry(ids.next(kinds.PROJECT), ids.next(kinds.REPOSITORY), target.id, "/root/project", "/root/trees", "main", emptyList())
        val task = ids.next(kinds.TASK)
        val session = ids.next(kinds.SESSION)
        val worktree = com.dpsmpx.dpai.git.Worktree(ids.next(kinds.WORKTREE), project.repository, "/root/trees/task", "task/feature", session)
        val location = WorkspaceLocation.task(project, task, worktree)
        val p = com.dpsmpx.dpai.contexts.ContextProfile()
        val declared = setOf("a.kt")
        val binding = ApiTaskBinding(project, target, location, session, p, declared)
        val row = WorkspaceTask(task, "task", "RUNNING", session, location, session, false, null)
        var view = ProjectWorkspaceView(project, target, true, listOf(row))
        var scope = declared
        var profile = p
        var cancelled = false
        val main = dir.resolve("main").toFile().apply { mkdirs() }
        val isolated = dir.resolve("isolated").toFile().apply { mkdirs() }
        main.resolve("a.kt").writeText("main")
        isolated.resolve("a.kt").writeText("old")
        isolated.resolve("b.kt").writeText("outside scope")
        isolated.resolve(".env").writeText("secret")
        val lock = java.util.concurrent.locks.ReentrantLock()
        var opened = 0
        val runtime = ApiTaskFileRuntime(lock, binding, { view }, { Outcome.success(profile) }, { scope }, { selected ->
            assertEquals(location, selected)
            assertTrue(lock.isHeldByCurrentThread)
            opened++
            Outcome.success(com.dpsmpx.dpai.files.LocalTree(isolated.toPath()))
        }, WorkspaceChanges(store()), { cancelled })
        fun input(path: String, text: String = "new", digest: String = com.dpsmpx.dpai.core.hashing.Hashing.sha256("old").hex) =
            com.dpsmpx.dpai.core.serialization.JsonObject.of("path" to com.dpsmpx.dpai.core.serialization.JsonString(path),
                "content" to com.dpsmpx.dpai.core.serialization.JsonString(text), "sha256" to com.dpsmpx.dpai.core.serialization.JsonString(digest))
        assertIs<Outcome.Success<*>>(runtime.run("write_file", input("a.kt")))
        assertEquals("new", isolated.resolve("a.kt").readText())
        assertEquals("main", main.resolve("a.kt").readText())
        assertIs<Outcome.Failure>(runtime.run("write_file", input("a.kt", "stale")))
        assertIs<Outcome.Failure>(runtime.run("write_file", input("b.kt")))
        assertIs<Outcome.Failure>(runtime.run("read_file", input(".env")))
        assertIs<Outcome.Failure>(runtime.run("read_file", input("../main/a.kt")))
        assertIs<Outcome.Failure>(runtime.run("run_profile", input("a.kt")))
        assertEquals("outside scope", isolated.resolve("b.kt").readText())
        val before = opened
        for (invalid in listOf(view.copy(paused = true), view.copy(pendingEdit = true),
            view.copy(tasks = listOf(row.copy(owner = ids.next(kinds.SESSION)))),
            view.copy(tasks = listOf(row.copy(location = view.main))), view.copy(tasks = listOf(row.copy(state = "READY"))))) {
            view = invalid
            assertIs<Outcome.Failure>(runtime.run("read_file", input("a.kt")))
        }
        view = ProjectWorkspaceView(project, target, true, listOf(row))
        scope = setOf("b.kt")
        assertIs<Outcome.Failure>(runtime.run("read_file", input("a.kt")))
        scope = declared
        profile = com.dpsmpx.dpai.contexts.ContextProfile(com.dpsmpx.dpai.contexts.ContextMode.MINIMAL, listOf("b.kt"))
        assertIs<Outcome.Failure>(runtime.run("read_file", input("a.kt")))
        profile = p
        cancelled = true
        assertIs<Outcome.Failure>(runtime.run("read_file", input("a.kt")))
        assertEquals(before, opened, "устаревший допуск не открывает дерево")
    }

    @Test fun previousV1CopyCanRecoverAndThenUndoUsingTheNewWriter() {
        val raw = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(raw).use { d ->
            d.writeUTF("p"); d.writeUTF("root"); d.writeInt(1); d.writeUTF("a.kt")
            for (text in listOf("foo", "bar")) { val b = text.toByteArray(); d.writeInt(b.size); d.write(b) }
        }
        val sealed = cipher.seal("dpai.workspace-change.v1:p", raw.toByteArray()).valueOrNull()!!
        val hash = com.dpsmpx.dpai.core.hashing.Hashing.sha256(sealed).hex
        val project = com.dpsmpx.dpai.core.hashing.Hashing.sha256("p").hex
        val vfs = NioVfs(dir)
        fun str(s: String) = com.dpsmpx.dpai.core.serialization.JsonString(s)
        val copy = com.dpsmpx.dpai.core.serialization.JsonObject.of("format" to str("dpai.workspace-change"), "version" to com.dpsmpx.dpai.core.serialization.JsonNumber.of(1), "sealed" to str(java.util.Base64.getEncoder().encodeToString(sealed)))
        val guard = com.dpsmpx.dpai.core.serialization.JsonObject.of("format" to str("dpai.workspace-change"), "version" to com.dpsmpx.dpai.core.serialization.JsonNumber.of(1),
            "current" to str(hash), "previous" to str(""), "pending" to com.dpsmpx.dpai.core.serialization.JsonBool(true), "applied" to com.dpsmpx.dpai.core.serialization.JsonBool(false))
        assertIs<Outcome.Success<*>>(com.dpsmpx.dpai.storage.document.DocumentStore(vfs, "workspace-copies/$project").write(hash, copy))
        assertIs<Outcome.Success<*>>(com.dpsmpx.dpai.storage.document.DocumentStore(vfs, "workspace-guards").write(project, guard))
        val root = dir.resolve("sources").toFile().apply { mkdirs() }
        root.resolve("a.kt").writeText("foo")
        val tree = com.dpsmpx.dpai.files.LocalTree(root.toPath())
        val changes = WorkspaceChanges(store())
        assertIs<Outcome.Success<*>>(changes.recover("p", "root", tree, after = true))
        assertEquals("bar", root.resolve("a.kt").readText())
        assertIs<Outcome.Success<*>>(changes.undo("p", "root", tree))
        assertEquals("foo", root.resolve("a.kt").readText())
    }

    @Test fun apiCreatesAFileWithCopyAndUndoRemovesOnlyThatFile() {
        val root = dir.resolve("sources").toFile().apply { mkdirs() }
        val tree = com.dpsmpx.dpai.files.LocalTree(root.toPath())
        val copies = store()
        val changes = WorkspaceChanges(copies)
        assertIs<Outcome.Success<*>>(changes.write("p", "root", tree, "src/new.kt", null, "fun answer() = 42\n"))
        assertEquals("fun answer() = 42\n", root.resolve("src/new.kt").readText())
        val saved = copies.load("p").valueOrNull()!!
        assertFalse(saved.files.single().beforeExists)
        assertTrue(saved.files.single().afterExists)
        assertIs<Outcome.Success<*>>(changes.undo("p", "root", tree))
        assertFalse(root.resolve("src/new.kt").exists())
        assertIs<Outcome.Success<*>>(changes.undo("p", "root", tree))
        assertTrue(root.resolve("src/new.kt").exists())
    }

    @Test fun apiCannotOverwriteAnExistingOrExternallyEditedFileWithoutItsHash() {
        val root = dir.resolve("sources").toFile().apply { mkdirs() }
        val file = root.resolve("a.kt").apply { writeText("before") }
        val tree = com.dpsmpx.dpai.files.LocalTree(root.toPath())
        val changes = WorkspaceChanges(store())
        assertIs<Outcome.Failure>(changes.write("p", "root", tree, "a.kt", null, "after"))
        val hash = com.dpsmpx.dpai.core.hashing.Hashing.sha256(file.readBytes()).hex
        file.writeText("external")
        assertIs<Outcome.Failure>(changes.write("p", "root", tree, "a.kt", hash, "after"))
        assertEquals("external", file.readText())
    }

    @Test fun apiDeleteHasUndoAndUnknownReplacementPreventsUndo() {
        val root = dir.resolve("sources").toFile().apply { mkdirs() }
        val file = root.resolve("a.kt").apply { writeText("original") }
        val tree = com.dpsmpx.dpai.files.LocalTree(root.toPath())
        val changes = WorkspaceChanges(store())
        val hash = com.dpsmpx.dpai.core.hashing.Hashing.sha256(file.readBytes()).hex
        assertIs<Outcome.Success<*>>(changes.delete("p", "root", tree, "a.kt", hash))
        assertFalse(file.exists())
        file.writeText("external")
        assertIs<Outcome.Failure>(changes.undo("p", "root", tree))
        assertEquals("external", file.readText())
        file.delete()
        assertIs<Outcome.Success<*>>(changes.undo("p", "root", tree))
        assertEquals("original", file.readText())
    }

    @Test fun interruptedCreationCanBeRolledBackOrCompletedAfterRestart() {
        val root = dir.resolve("sources").toFile().apply { mkdirs() }
        val tree = com.dpsmpx.dpai.files.LocalTree(root.toPath())
        val bytes = WorkspaceBytes("new.kt", byteArrayOf(), "new".toByteArray(), beforeExists = false)
        assertIs<Outcome.Success<*>>(store().begin("p", "root", listOf(bytes)))
        assertTrue(store().blocked("p"))
        assertIs<Outcome.Success<*>>(WorkspaceChanges(store()).recover("p", "root", tree, after = true))
        assertEquals("new", root.resolve("new.kt").readText())
        assertIs<Outcome.Success<*>>(WorkspaceChanges(store()).undo("p", "root", tree))
        assertFalse(root.resolve("new.kt").exists())
    }
    @Test fun revokedIndexCannotWriteSourceOrBeginADurableCopy() {
        val index = com.dpsmpx.dpai.lsp.ProjectIndex()
        index.requested(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID)
        index.progress(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID, "end")
        val lease = (index.lease() as Outcome.Success).value
        val tree = Tree()
        val copies = store()
        index.progress(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID, "begin")
        assertIs<Outcome.Failure>(WorkspaceChanges(copies).apply("p", "root", tree, plan().copy(index = lease)))
        assertEquals(0, tree.writes)
        assertEquals(null, copies.load("p").valueOrNull())
    }

    @Test fun indexRestartingDuringPreflightDoesNotStartSourceWrites() {
        val index = com.dpsmpx.dpai.lsp.ProjectIndex()
        index.requested(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID)
        index.progress(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID, "end")
        val lease = (index.lease() as Outcome.Success).value
        val source = Tree()
        val tree = object : FileTree by source {
            override fun read(path: String, maxBytes: Long): Outcome<ByteArray> {
                index.progress(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID, "begin")
                return source.read(path, maxBytes)
            }
        }
        val copies = store()
        assertIs<Outcome.Failure>(WorkspaceChanges(copies).apply("p", "root", tree, plan().copy(index = lease)))
        assertEquals(0, source.writes)
        assertEquals(null, copies.load("p").valueOrNull())
    }

    @Test fun indexRevokedWhileEncryptingTheCopyCannotWriteSourceOrLeaveAnUnneededPause() {
        val index = com.dpsmpx.dpai.lsp.ProjectIndex()
        index.requested(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID)
        index.progress(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID, "end")
        val lease = (index.lease() as Outcome.Success).value
        val stoppingCipher = object : DraftCipher by cipher {
            override fun seal(record: String, bytes: ByteArray): Outcome<ByteArray> {
                index.progress(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID, "begin")
                return cipher.seal(record, bytes)
            }
        }
        val copies = WorkspaceChangeStore(NioVfs(dir), stoppingCipher)
        val tree = Tree()
        assertIs<Outcome.Failure>(WorkspaceChanges(copies).apply("p", "root", tree, plan().copy(index = lease)))
        assertEquals(0, tree.writes)
        assertFalse(copies.blocked("p"))
    }

    @Test fun aCurrentIndexLeaseAllowsTheWholeConfirmedChange() {
        val index = com.dpsmpx.dpai.lsp.ProjectIndex()
        index.requested(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID)
        index.progress(com.dpsmpx.dpai.lsp.ProjectIndex.PROGRESS_ID, "end")
        val lease = (index.lease() as Outcome.Success).value
        val tree = Tree()
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).apply("p", "root", tree, plan().copy(index = lease)))
        assertEquals(2, tree.writes)
        assertEquals("bar", tree.files.getValue("a.kt").toString(Charsets.UTF_8))
    }

    private class Tree : FileTree {
        val files = linkedMapOf("a.kt" to "foo".toByteArray(), "b.kt" to "foo".toByteArray())
        var writes = 0
        var fail: String? = null
        var tear = false
        override fun list(dir: String): Outcome<List<FileEntry>> = Outcome.success(emptyList())
        override fun read(path: String, maxBytes: Long): Outcome<ByteArray> = files[path]?.let { Outcome.success(it.copyOf()) } ?: Outcome.failure(DiagCode.STORAGE_IO_FAILED, "нет файла")
        override fun write(path: String, bytes: ByteArray): Outcome<FileMeta> {
            writes++
            if (fail == path) {
                fail = null
                if (tear) files[path] = "partial".toByteArray()
                return Outcome.failure(DiagCode.STORAGE_IO_FAILED, "отказ записи")
            }
            files[path] = bytes.copyOf()
            return Outcome.success(FileMeta(bytes.size.toLong(), 0))
        }
        override fun delete(path: String) = Outcome.success(Unit)
    }

    @Test fun savesAllFilesPreservesBomAndUndoSurvivesRestart() {
        val tree = Tree()
        tree.files["a.kt"] = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "foo".toByteArray()
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).apply("p", "tree", tree, plan()))
        assertEquals("bar", tree.files.getValue("a.kt").toString(Charsets.UTF_8).removePrefix("\uFEFF"))
        assertFalse(store().blocked("p"))
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).undo("p", "tree", tree))
        assertEquals("\uFEFFfoo", tree.files.getValue("a.kt").toString(Charsets.UTF_8))
        assertEquals("foo", tree.files.getValue("b.kt").toString(Charsets.UTF_8))
    }

    @Test fun stalePreviewRefusesTheWholeChangeBeforeBackupOrWrites() {
        val tree = Tree(); tree.files["b.kt"] = "external".toByteArray()
        assertIs<Outcome.Failure>(WorkspaceChanges(store()).apply("p", "tree", tree, plan()))
        assertEquals(0, tree.writes)
        assertEquals(null, store().load("p").valueOrNull())
    }

    @Test fun failedWriteRollsBackKnownFilesAndUnpauses() {
        val tree = Tree(); tree.fail = "b.kt"
        assertIs<Outcome.Failure>(WorkspaceChanges(store()).apply("p", "tree", tree, plan()))
        assertTrue(tree.files.values.all { it.toString(Charsets.UTF_8) == "foo" })
        assertFalse(store().blocked("p"))
    }

    @Test fun tornWriteLeavesDurablePauseAndNeverOverwritesUnknownText() {
        val tree = Tree(); tree.fail = "b.kt"; tree.tear = true
        assertIs<Outcome.Failure>(WorkspaceChanges(store()).apply("p", "tree", tree, plan()))
        assertTrue(store().blocked("p"))
        val writes = tree.writes
        assertIs<Outcome.Failure>(WorkspaceChanges(store()).recover("p", "tree", tree, false))
        assertEquals(writes, tree.writes)
        assertEquals("partial", tree.files.getValue("b.kt").toString(Charsets.UTF_8))
    }

    @Test fun restartCanRestoreOrCompleteKnownPartialChangeButNotDifferentTree() {
        val tree = Tree()
        assertIs<Outcome.Success<Unit>>(store().begin("p", "tree", files()))
        tree.files["a.kt"] = "bar".toByteArray()
        assertTrue(store().blocked("p"))
        assertIs<Outcome.Failure>(WorkspaceChanges(store()).recover("p", "other tree", tree, true))
        assertEquals(0, tree.writes)
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).recover("p", "tree", tree, true))
        assertTrue(tree.files.values.all { it.toString(Charsets.UTF_8) == "bar" })
        assertFalse(store().blocked("p"))
    }

    @Test fun backupFailureNeverWritesSources() {
        val io = object : Vfs by NioVfs(dir) { override fun fsync(path: String) { throw IOException("диск занят") } }
        val tree = Tree()
        assertIs<Outcome.Failure>(WorkspaceChanges(store(io)).apply("p", "tree", tree, plan()))
        assertEquals(0, tree.writes)
    }

    @Test fun pendingGuardFailureNeverWritesSourcesAndRemainsRecoverable() {
        val io = object : Vfs by NioVfs(dir) {
            override fun fsync(path: String) { if (path.startsWith("workspace-guards/")) throw IOException("отказ guard") else NioVfs(dir).fsync(path) }
        }
        val tree = Tree()
        assertIs<Outcome.Failure>(WorkspaceChanges(store(io)).apply("p", "tree", tree, plan()))
        assertEquals(0, tree.writes)
        assertTrue(store().blocked("p"))
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).recover("p", "tree", tree, false))
        assertFalse(store().blocked("p"))
    }

    @Test fun lostCurrentGuardUsesPreviousOnlyAsPendingAndCanBeRecovered() {
        val tree = Tree()
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).apply("p", "tree", tree, plan()))
        val guard = java.nio.file.Files.list(dir.resolve("workspace-guards")).use { stream -> stream.filter { !it.fileName.toString().contains('.') }.findFirst().orElseThrow() }
        java.nio.file.Files.write(guard, "corrupt".toByteArray())
        assertTrue(store().blocked("p"))
        assertTrue(store().load("p").valueOrNull()!!.pending)
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).recover("p", "tree", tree, false))
        assertTrue(tree.files.values.all { it.toString(Charsets.UTF_8) == "foo" })
        assertFalse(store().blocked("p"))
    }

    @Test fun completionFailureKeepsPauseEvenAfterAllSourcesWereWritten() {
        var guardWrites = 0
        val base = NioVfs(dir)
        val io = object : Vfs by base {
            override fun fsync(path: String) {
                if (path.startsWith("workspace-guards/") && ++guardWrites > 2) throw IOException("отказ завершения")
                base.fsync(path)
            }
        }
        val tree = Tree()
        assertIs<Outcome.Failure>(WorkspaceChanges(store(io)).apply("p", "tree", tree, plan()))
        assertTrue(tree.files.values.all { it.toString(Charsets.UTF_8) == "bar" })
        assertTrue(store().blocked("p"))
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).recover("p", "tree", tree, true))
        assertFalse(store().blocked("p"))
    }

    @Test fun pendingBlocksAnotherTransactionAndUndoRefusesExternalEdits() {
        val tree = Tree()
        assertIs<Outcome.Success<Unit>>(store().begin("p", "tree", files()))
        assertIs<Outcome.Failure>(store().begin("p", "tree", files()))
        assertIs<Outcome.Success<Unit>>(WorkspaceChanges(store()).recover("p", "tree", tree, true))
        tree.files["b.kt"] = "external".toByteArray()
        val writes = tree.writes
        assertIs<Outcome.Failure>(WorkspaceChanges(store()).undo("p", "tree", tree))
        assertEquals(writes, tree.writes)
    }

    @Test fun copiesAreEncryptedIsolatedByProjectAndOnlyTwoGenerationsRemain() {
        val tree = Tree(); val changes = WorkspaceChanges(store())
        assertIs<Outcome.Success<Unit>>(changes.apply("p", "private tree marker", tree, plan()))
        repeat(3) { assertIs<Outcome.Success<Unit>>(changes.undo("p", "private tree marker", tree)) }
        assertEquals(null, store().load("other project").valueOrNull())
        val paths = java.nio.file.Files.walk(dir).use { it.filter(java.nio.file.Files::isRegularFile).toList() }
        assertTrue(paths.all { !it.toFile().readText().contains("private tree marker") })
        val snapshots = paths.filter { it.toString().contains("workspace-copies") && !it.fileName.toString().contains('.') }
        assertEquals(2, snapshots.size)
    }
}

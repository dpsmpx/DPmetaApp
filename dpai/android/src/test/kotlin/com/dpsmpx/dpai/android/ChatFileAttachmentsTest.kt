package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.target.TargetPlatform
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.WorkspaceLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChatFileAttachmentsTest {
    @Test fun changedTreeOrContextRefusesOnlyTheStaleProjectAttachment() {
        val ids = IdGenerator(ManualClock(), RandomSource.seeded(55))
        val target = TargetEntry(ids.next(IdKinds.TARGET), "Linux", "localhost", 22, "user", TargetPlatform.POSIX, "dpai", inApp = true)
        val project = ProjectEntry(ids.next(IdKinds.PROJECT), ids.next(IdKinds.REPOSITORY), target.id, "/root/project", "/root/trees", "main", emptyList())
        val location = WorkspaceLocation(project.project, project.repository, target.id, ids.next(IdKinds.TASK), ids.next(IdKinds.WORKTREE), "/root/trees/task", "task")
        val place = ChatProjectFiles(project, target, location, ContextProfile())
        val conversation = ids.next(IdKinds.CORRELATION)
        val binding = place.binding(EnvironmentApprovalBroker.chat(conversation.value))
        val artifacts = ChatArtifactFiles.Api(project.project, conversation, binding.revision)
        assertTrue(artifacts.matches(place))
        assertTrue(artifacts.copy(scope = binding.evidenceRevision(true)).matches(place))
        assertFalse(artifacts.copy(conversation = ids.next(IdKinds.CORRELATION)).matches(place))
        val ssh = place.copy(target = target.copy(inApp = false, host = "first.example.org"))
        val sshArtifacts = artifacts.copy(scope = ssh.binding(EnvironmentApprovalBroker.chat(conversation.value)).revision)
        assertTrue(sshArtifacts.matches(ssh))
        assertFalse(sshArtifacts.matches(ssh.copy(target = ssh.target.copy(host = "other.example.org"))))
        assertFalse(artifacts.matches(ssh))
        assertFalse(artifacts.matches(place.copy(profile = ContextProfile(mode = ContextMode.MINIMAL, roots = listOf("src")))))
        // Ссылка на большой файл использует только список метаданных, не читает содержимое.
        val source = object : com.dpsmpx.dpai.files.FileTree {
            override fun list(dir: String): Outcome<List<com.dpsmpx.dpai.files.FileEntry>> =
                Outcome.success(if (dir == "src") listOf(
                    com.dpsmpx.dpai.files.FileEntry("large.txt", false, 50_000_000L, 1),
                    com.dpsmpx.dpai.files.FileEntry("folder", true, 0, 1),
                    com.dpsmpx.dpai.files.FileEntry(".env", false, 20, 1),
                ) else emptyList())
            override fun read(path: String, maxBytes: Long): Outcome<ByteArray> = error("reference must not read bytes")
            override fun write(path: String, bytes: ByteArray): Outcome<com.dpsmpx.dpai.files.FileMeta> = error("read only")
            override fun delete(path: String): Outcome<Unit> = error("read only")
        }
        val scoped = place.copy(profile = ContextProfile(mode = ContextMode.SCOPED, roots = listOf("src")))
        val tree = com.dpsmpx.dpai.ui.ContextTree(source, scoped.profile)
        val large = projectFileReference(scoped, tree, "src/large.txt").valueOrNull()!!
        assertTrue(large.reference)
        assertEquals(scoped.revision, large.projectRevision)
        assertTrue("50000000" in large.text)
        assertTrue("src/large.txt" in large.text)
        assertTrue(large.text.length < 2000)
        for (invalid in listOf("src/folder", "src/missing", "src/.env", "../src/large.txt", "/src/large.txt", "other/large.txt")) {
            assertIs<Outcome.Failure>(projectFileReference(scoped, tree, invalid))
        }
        // Импорт создаёт отдельную копию только в разрешённой области.
        val imported = linkedMapOf<String, ByteArray>()
        val destination = object : com.dpsmpx.dpai.files.FileTree {
            override fun list(dir: String): Outcome<List<com.dpsmpx.dpai.files.FileEntry>> =
                Outcome.success(imported.keys.map { it.substringBefore('/') }.distinct().map {
                    com.dpsmpx.dpai.files.FileEntry(it, true, 0, 1)
                })
            override fun read(path: String, maxBytes: Long): Outcome<ByteArray> = error("импорт не читает старый файл")
            override fun write(path: String, bytes: ByteArray): Outcome<com.dpsmpx.dpai.files.FileMeta> {
                imported[path] = bytes.copyOf()
                return Outcome.success(com.dpsmpx.dpai.files.FileMeta(bytes.size.toLong(), 1))
            }
            override fun delete(path: String): Outcome<Unit> = error("импорт не удаляет файлы")
        }
        val binary = com.dpsmpx.dpai.chatui.ChatDocument("data.bin", byteArrayOf(0, 1, -1))
        val folder = "dpai-chat-import-test"
        val copied = copyCliDeviceFile(place, destination, binary, folder, emptyList()).valueOrNull()!!
        assertEquals("$folder/data.bin", copied.name)
        assertTrue(copied.reference)
        assertEquals(place.revision, copied.projectRevision)
        assertTrue(imported.getValue(copied.name).contentEquals(binary.bytes))
        assertIs<Outcome.Failure>(copyCliDeviceFile(place, destination, binary, folder, emptyList()))
        assertIs<Outcome.Failure>(copyCliDeviceFile(scoped, destination, binary, "dpai-chat-import-other", emptyList()))
        for (invalid in listOf("../bad", ".env", "private.key", "a/b")) {
            assertIs<Outcome.Failure>(copyCliDeviceFile(place, destination, binary.copy(name = invalid), "dpai-chat-import-other", emptyList()))
        }
        assertIs<Outcome.Failure>(copyCliDeviceFile(place, destination, binary.copy(bytes = ByteArray(CLI_DEVICE_IMPORT_BYTES.toInt() + 1)), "dpai-chat-import-other", emptyList()))
        assertIs<Outcome.Failure>(copyCliDeviceFile(place, destination, binary, "dpai-chat-import-other",
            listOf(ChatFileAttachments.Entry("old.txt", "a".repeat(2000)))))
        assertEquals(1, imported.size)

        val staged = ChatFileAttachments(2000)
        val fromProject = ChatFileAttachments.Entry("a.kt", "val a = 1", place.revision)
        staged.add(Outcome.success(fromProject))
        staged.add(Outcome.success(ChatFileAttachments.Entry("notes.txt", "заметка автора")))
        staged.resolve = { Outcome.success(place) }
        assertTrue("val a = 1" in staged.message("Проверь").valueOrNull().orEmpty())

        for (changed in listOf(place.copy(location = location.copy(tree = ids.next(IdKinds.WORKTREE))),
            place.copy(location = location.copy(path = "/root/trees/other")),
            place.copy(location = location.copy(branch = "other")),
            ssh,
            place.copy(profile = ContextProfile(mode = ContextMode.SCOPED, roots = listOf("src"))))) {
            staged.resolve = { Outcome.success(changed) }
            val denied = assertIs<Outcome.Failure>(staged.message("Проверь"))
            assertEquals(DiagCode.STATE_CONFLICT, denied.errors.single().code)
            assertEquals(2, staged.files.size)
        }
        assertFalse(ssh.revision == ssh.copy(target = ssh.target.copy(host = "other.example.org")).revision)
        val waiting = Outcome.failure(DiagCode.WORKTREE_OWNED, "дерево занято")
        staged.resolve = { waiting }
        assertEquals(waiting, staged.message("Проверь"))
        staged.remove(fromProject)
        val remaining = staged.message("Проверь").valueOrNull().orEmpty()
        assertFalse("val a = 1" in remaining)
        assertTrue("заметка автора" in remaining)

        val reference = ChatFileAttachments.Entry("large.log", "живой путь к большому файлу", place.revision, reference = true)
        staged.add(Outcome.success(reference))
        staged.resolve = { Outcome.success(place) }
        val verify: (ChatProjectFiles, List<ChatFileAttachments.Entry>) -> Outcome<Unit> = { selected, files ->
            assertEquals(place, selected)
            assertEquals(listOf(reference), files)
            Outcome.success(Unit)
        }
        assertIs<Outcome.Failure>(staged.message("Проверь"))
        assertIs<Outcome.Failure>(staged.cliMessage("Проверь", queued = true, fresh = false, verify = verify))
        assertIs<Outcome.Failure>(staged.cliMessage("Проверь", queued = false, fresh = true, verify = verify))
        val message = staged.cliMessage("Проверь", queued = false, fresh = false, verify = verify).valueOrNull().orEmpty()
        assertTrue("Ссылка на large.log" in message)
        assertTrue("живой путь к большому файлу" in message)
        assertTrue(message.length <= 2000)
        val missing = Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "файл удалён")
        assertEquals(missing, staged.cliMessage("Проверь", queued = false, fresh = false) { _, _ -> missing })
        staged.resolve = { Outcome.success(ssh) }
        assertEquals(DiagCode.STATE_CONFLICT, assertIs<Outcome.Failure>(
            staged.cliMessage("Проверь", queued = false, fresh = false, verify = verify)).errors.single().code)
        assertTrue(reference in staged.files)
    }
}

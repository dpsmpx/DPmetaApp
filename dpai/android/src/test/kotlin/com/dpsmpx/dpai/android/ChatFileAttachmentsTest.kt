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
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.WorkspaceLocation
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChatFileAttachmentsTest {
    @Test fun pngConversionHonoursTheImageLimitAcrossWrites() {
        val output = ChatPngBuffer()
        val size = com.dpsmpx.dpai.providers.ChatImage.MAX_BYTES
        output.write(ByteArray(size - 1))
        output.write(42)
        assertEquals(size, output.result()!!.size)
        output.write(byteArrayOf(1, 2))
        assertEquals(null, output.result())
    }

    @Test fun cliImportFolderUsesSharedRandomSourceAndSafeSegments() {
        val random = RandomSource.seeded(123)
        val first = cliDeviceImportFolder(random)
        val second = cliDeviceImportFolder(random)
        assertEquals(first, cliDeviceImportFolder(RandomSource.seeded(123)))
        assertFalse(first == second)
        for (name in listOf(first, second)) {
            assertTrue(name.matches(Regex("dpai-chat-import-[0-9a-f]{64}")))
            assertTrue(com.dpsmpx.dpai.files.FileNames.segmentValid(name))
        }
    }


    @Test fun binaryDraftAcceptsMultipleFilesAndRetainsThemOnLimitFailure() {
        val state = ChatFileAttachments(2000)
        fun image(name: String) = com.dpsmpx.dpai.providers.ChatImage.fromBytes(name, "image/jpeg", 16, 32,
            byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1)).valueOrNull()!!
        fun pdf(name: String, pages: Int) = com.dpsmpx.dpai.providers.ChatPdf.fromBytes(name, pages,
            "%PDF-1.7".toByteArray()).valueOrNull()!!
        val first = image("first.jpg")
        val second = image("second.jpg")
        val report = pdf("report.pdf", 10)
        state.addImage(Outcome.success(first))
        state.addImage(Outcome.success(second))
        state.addPdf(Outcome.success(report))
        state.addPdf(Outcome.success(pdf("too-many-pages.pdf", 7)))
        assertTrue(state.error != null)
        assertEquals(listOf(report), state.pdfs)
        val appendix = pdf("appendix.pdf", 6)
        state.addPdf(Outcome.success(appendix))
        assertEquals(null, state.error)
        state.addImage(Outcome.success(image("overflow.jpg")))
        assertTrue(state.error != null)
        assertEquals(listOf(first, second), state.images)
        assertEquals(listOf(report, appendix), state.pdfs)
        assertEquals("Опиши приложенные файлы.", state.message("").valueOrNull())
        state.removeImage(first)
        state.removePdf(appendix)
        assertEquals(listOf(second), state.images)
        assertEquals(listOf(report), state.pdfs)
        state.restore(emptyList(), listOf(first, second), listOf(report, appendix))
        assertEquals(2, state.images.size)
        assertEquals(2, state.pdfs.size)
        state.clear()
        assertTrue(state.images.isEmpty() && state.pdfs.isEmpty())
    }

    @Test fun changedTreeOrContextRefusesOnlyTheStaleProjectAttachment() {
        val ids = IdGenerator(ManualClock(), RandomSource.seeded(55))
        val target = TargetEntry(ids.next(IdKinds.TARGET), "Linux", "localhost", 22, "user", TargetPlatform.POSIX, "dpai", inApp = true)
        val project = ProjectEntry(ids.next(IdKinds.PROJECT), ids.next(IdKinds.REPOSITORY), target.id, "/root/project", "/root/trees", "main", emptyList())
        val location = WorkspaceLocation(project.project, project.repository, target.id, ids.next(IdKinds.TASK), ids.next(IdKinds.WORKTREE), "/root/trees/task", "task")
        val place = ChatProjectFiles(project, target, location, ContextProfile())
        val draft = ChatFileAttachments(2000)
        val pdf = com.dpsmpx.dpai.providers.ChatPdf.fromBytes("report.pdf", 1, "%PDF-1.7".toByteArray()).valueOrNull()!!
        draft.addPdf(Outcome.success(pdf.fromProject(place.revision)))
        assertTrue(draft.hasProjectFiles)
        val snapshot = ChatFileAttachments(2000)
        snapshot.snapshotOnly = true
        snapshot.resolve = { Outcome.success(place) }
        snapshot.add(Outcome.success(ChatFileAttachments.Entry("readme", "текст", place.revision)))
        val snapshotSubmission = snapshot.cliSubmission("прочитай") { _, _ -> error("нет ссылок") }.valueOrNull()!!
        assertEquals(null, snapshotSubmission.binding)
        assertTrue(snapshotSubmission.text.contains("текст"))
        snapshot.add(Outcome.success(cliFileReference(place, "app.kt", 30)))
        assertIs<Outcome.Failure>(snapshot.cliSubmission("тест") { _, _ -> error("запрещено") })
        assertIs<Outcome.Success<*>>(draft.message("") { Outcome.success(place) })
        assertIs<Outcome.Failure>(draft.message("") { Outcome.success(place.copy(location = location.copy(path = "/root/other"))) })
        val restricted = place.copy(profile = ContextProfile(mode = ContextMode.MINIMAL, roots = listOf("src")))
        assertIs<Outcome.Failure>(draft.message("") { Outcome.success(restricted) })
        val agent = ChatFileAttachments(2000)
        val chosen = com.dpsmpx.dpai.ui.AgentBook(goal = "Проверить сборку", notes = mapOf("SDK" to "API 30"))
            .packet(place.profile, com.dpsmpx.dpai.ui.AgentSelection(notes = setOf("SDK"))).valueOrNull()!!
        val entry = ChatFileAttachments.Entry("Контекст агента", chosen, place.revision)
        agent.add(Outcome.success(entry))
        agent.resolve = { Outcome.success(place) }
        val api = agent.message("Проверь").valueOrNull()!!
        assertTrue("API 30" in api)
        assertEquals(api, agent.cliSubmission("Проверь") { _, _ -> error("no references") }.valueOrNull()!!.text)
        assertIs<Outcome.Failure>(agent.checkAddition(entry.copy(text = "x".repeat(2001))))
        assertEquals(listOf(entry), agent.files)
        agent.resolve = { Outcome.success(restricted) }
        assertIs<Outcome.Failure>(agent.message(""))
        assertIs<Outcome.Failure>(agent.cliSubmission("") { _, _ -> error("no references") })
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
            override fun read(path: String, maxBytes: Long): Outcome<ByteArray> = error("импорт читает потоком")
            override fun copy(path: String, maxBytes: Long, cancelled: () -> Boolean, sink: (ByteArray, Int) -> Unit): Outcome<Long> {
                val bytes = imported.getValue(path)
                assertEquals(bytes.size.toLong(), maxBytes)
                sink(bytes, bytes.size)
                return Outcome.success(bytes.size.toLong())
            }
            override fun write(path: String, bytes: ByteArray): Outcome<com.dpsmpx.dpai.files.FileMeta> = error("импорт пишет потоком")
            override fun writeFrom(path: String, input: InputStream): Outcome<com.dpsmpx.dpai.files.FileMeta> {
                val bytes = input.readBytes()
                imported[path] = bytes
                return Outcome.success(com.dpsmpx.dpai.files.FileMeta(bytes.size.toLong(), 1))
            }
            override fun delete(path: String): Outcome<Unit> = error("импорт не удаляет файлы")
        }
        val bytes = byteArrayOf(0, 1, -1)
        val binary = CliImportFile("data.bin", bytes.size.toLong(), Hashing.sha256(bytes), bytes::inputStream)
        val folder = "dpai-chat-import-test"
        val copied = copyCliDeviceFile(place, destination, binary, folder, emptyList()).valueOrNull()!!
        assertEquals("$folder/data.bin", copied.name)
        assertTrue(copied.reference)
        assertEquals(place.revision, copied.projectRevision)
        assertTrue(imported.getValue(copied.name).contentEquals(bytes))
        assertIs<Outcome.Failure>(copyCliDeviceFile(place, destination, binary, folder, emptyList()))
        assertIs<Outcome.Failure>(copyCliDeviceFile(scoped, destination, binary, "dpai-chat-import-other", emptyList()))
        for (invalid in listOf("../bad", ".env", "private.key", "a/b")) {
            assertIs<Outcome.Failure>(copyCliDeviceFile(place, destination, binary.copy(name = invalid), "dpai-chat-import-other", emptyList()))
        }
        assertIs<Outcome.Failure>(copyCliDeviceFile(place, destination, binary.copy(size = CLI_DEVICE_IMPORT_BYTES + 1), "dpai-chat-import-other", emptyList()))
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
        val submission = staged.cliSubmission("Проверь", verify).valueOrNull()!!
        assertEquals(listOf("large.log"), submission.binding?.paths)
        assertEquals(place.revision, submission.binding?.revision)
        assertFalse("живой путь к большому файлу" in submission.text)
        assertFalse("large.log" in submission.text)
        assertTrue(submission.text.length <= 2000)
        val missing = Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "файл удалён")
        assertEquals(missing, staged.cliSubmission("Проверь") { _, _ -> missing })
        staged.resolve = { Outcome.success(ssh) }
        assertEquals(DiagCode.STATE_CONFLICT, assertIs<Outcome.Failure>(
            staged.cliSubmission("Проверь", verify = verify)).errors.single().code)
        assertTrue(reference in staged.files)
    }
}

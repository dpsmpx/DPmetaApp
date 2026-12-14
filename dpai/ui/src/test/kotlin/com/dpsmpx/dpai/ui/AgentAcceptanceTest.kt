package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.LocalTree
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class AgentAcceptanceTest {
    @TempDir lateinit var dir: Path
    private val profile = ContextProfile(ContextMode.SCOPED, listOf("src"))
    private val revision = "a".repeat(64)
    private val cipher = EditorDraftStoreTest.TestCipher()
    private val path = "src/Main.kt"
    private val source = "class Main { fun start() = 1 }"
    private val plan = AgentBook("Выпуск", "code | Реализация | src |\ntest | Проверка | src | code",
        checks = mapOf("code" to "$path | class Main\n$path | fun start"))
    private val done = plan.complete("code", "Готово")
    private val tree by lazy { ContextTree(LocalTree(dir.resolve("project")), profile) }
    private fun store(key: String = revision, access: ContextProfile = profile) =
        AgentBookStore(DocumentStore(NioVfs(dir), "books"), cipher, key, access)

    private fun write(text: String = source) {
        assertTrue(tree.write(path, text.toByteArray()).isSuccess)
    }

    private fun check(book: AgentBook = done, id: String = "code") =
        AgentAcceptance.check(book, id, revision, profile, tree::read).valueOrNull()!!

    @Test fun changingUnmatchedBytesBlocksSaveAndHandoffUntilExplicitRecheck() {
        write()
        assertTrue(store().save(plan, null).isSuccess)
        val saved = store().load().valueOrNull()!!
        val proofs = mapOf("code" to check())
        write(source.replace("1", "2"))
        var deliveries = 0
        val selection = AgentSelection(step = "test")
        val attempted = store().save(done, saved.hash, proofs, tree::read).then {
            deliveries++
            done.handoff(profile, selection)
        }
        assertEquals(DiagCode.STATE_CONFLICT, attempted.errors.single().code)
        assertEquals(0, deliveries)
        assertEquals(saved, store().load().valueOrNull())
        val confirmed = store().save(done, saved.hash, mapOf("code" to check()), tree::read).then {
            done.handoff(profile, selection)
        }.valueOrNull()!!
        assertEquals(setOf("src"), confirmed.scope)
        assertTrue("Готово" in confirmed.text)
        assertFalse("fun start" in confirmed.text || Hashing.sha256(source).hex in confirmed.text)
        assertEquals(done, store().load().valueOrNull()!!.book)
    }

    @Test fun fileChecksCannotBeBypassedOrReusedForDifferentResultsOrAccess() {
        write()
        val proofs = mapOf("code" to check())
        val neverRead = { _: String, _: Long -> error("не должно быть чтения") }
        assertIs<Outcome.Failure>(store().save(done, null))
        assertIs<Outcome.Failure>(store().save(done, null, proofs))
        assertIs<Outcome.Failure>(store().save(done.complete("code", "другой итог"), null, proofs, neverRead))
        assertIs<Outcome.Failure>(store().save(done.copy(checks = mapOf("code" to "$path | Main")), null, proofs, neverRead))
        assertIs<Outcome.Failure>(store("b".repeat(64)).save(done, null, proofs, neverRead))
        assertIs<Outcome.Failure>(store(access = profile.copy(maxTokens = 8000)).save(done, null, proofs, neverRead))
        var switched = false
        assertIs<Outcome.Failure>(store().save(done, null, proofs, { name, limit ->
            tree.read(name, limit).also { switched = true }
        }) {
            if (switched) Outcome.failure(DiagCode.STATE_CONFLICT, "проект сменился во время чтения")
            else Outcome.success(Unit)
        })
        assertTrue(switched)
        assertEquals(AgentBook(), store().load().valueOrNull()!!.book)
    }

    @Test fun revokingAccessBetweenFilesStopsBothInitialCheckAndSave() {
        write()
        val second = "src/Other.kt"
        assertTrue(tree.write(second, "object Other".toByteArray()).isSuccess)
        val candidate = done.copy(checks = mapOf("code" to "$path | class Main\n$second | object Other"))
        val reads = mutableListOf<String>()
        fun read(name: String, limit: Long): Outcome<ByteArray> {
            reads += name
            return tree.read(name, limit)
        }
        fun allowed() = if (reads.isEmpty()) Outcome.success(Unit)
            else Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "доступ отозван")
        val initial = AgentAcceptance.check(candidate, "code", revision, profile, ::read, ::allowed)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, initial.errors.single().code)
        assertEquals(listOf(path), reads)
        reads.clear()
        val save = store().save(candidate, null, mapOf("code" to check(candidate)), ::read, ::allowed)
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, save.errors.single().code)
        assertEquals(listOf(path), reads)
        assertEquals(AgentBook(), store().load().valueOrNull()!!.book)
    }

    @Test fun sharedFileIsReadOnceAndDifferentAcceptedVersionsCannotBeCombined() {
        write()
        val both = done.copy(checks = done.checks + ("test" to "$path | start")).complete("test", "OK")
        val first = check(both)
        write("$source\n")
        val second = check(both, "test")
        assertIs<Outcome.Failure>(store().save(both, null, mapOf("code" to first, "test" to second), tree::read))
        var reads = 0
        val refreshed = mapOf("code" to check(both), "test" to second)
        assertTrue(store().save(both, null, refreshed, { name, limit ->
            assertEquals(AgentChecks.MAX_BYTES, limit)
            reads++
            tree.read(name, limit)
        }).isSuccess)
        assertEquals(1, reads)
        assertEquals(both, store().load().valueOrNull()!!.book)
    }

    @Test fun failedRecheckKeepsSavedResultsAndDoesNotBlockUnrelatedNotes() {
        write()
        val proofs = mapOf("code" to check())
        assertTrue(store().save(done, null, proofs, tree::read).isSuccess)
        val saved = store().load().valueOrNull()!!
        Files.delete(dir.resolve("project/$path"))
        assertIs<Outcome.Failure>(AgentAcceptance.check(done, "code", revision, profile, tree::read))
        assertIs<Outcome.Failure>(store().save(done, saved.hash, proofs, tree::read))
        assertEquals(saved, store().load().valueOrNull())
        val edited = done.copy(notes = mapOf("заметка" to "из другого чата"))
        assertTrue(store().save(edited, saved.hash).isSuccess)
        assertEquals(edited, store().load().valueOrNull()!!.book)
    }

    @Test fun anotherEditorChangingThePlanWhileFilesAreReadWinsTheConflict() {
        write()
        val other = plan.copy(notes = mapOf("сосед" to "не потерять"))
        val attempted = store().save(done, null, mapOf("code" to check()), { name, limit ->
            assertTrue(store().save(other, null).isSuccess)
            tree.read(name, limit)
        })
        assertEquals(DiagCode.STATE_CONFLICT, attempted.errors.single().code)
        assertEquals(other, store().load().valueOrNull()!!.book)
    }
}

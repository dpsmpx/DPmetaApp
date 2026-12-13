package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class AgentBookTest {
    @TempDir lateinit var dir: Path
    private val profile = ContextProfile()
    private val goal = "Обновить экран\nПроверить документацию"
    private val skill = AgentSkill("review-ui", "После правки UI", "Проверить контраст и доступность")
    private val book = AgentBook(goal, AgentBook.decompose(goal).valueOrNull()!!,
        notes = mapOf("SDK" to "Минимум 30", "private" to "hidden note"), skills = mapOf(skill.name to skill))

    @Test fun splitAndReopenRespectIndependentStepsAndDependencies() {
        val steps = book.checked(profile).valueOrNull()!!
        assertEquals(listOf("s1", "s2"), steps.filter(book::available).map { it.slug })
        val next = AgentSelection(includeGoal = false, step = "verify")
        assertIs<Outcome.Failure>(book.packet(profile, next))
        val ready = book.copy(results = mapOf("s1" to "Собрано", "s2" to "Сверено"))
        val packet = ready.packet(profile, next).valueOrNull()!!
        assertTrue("Собрано" in packet && "Сверено" in packet)
        val complete = ready.copy(results = ready.results + ("verify" to "OK"))
        assertIs<Outcome.Failure>(complete.packet(profile, next))
        assertEquals(mapOf("s2" to "Сверено"), complete.reopen("s1").results)
        assertIs<Outcome.Failure>(book.copy(results = mapOf("verify" to "OK")).checked(profile))
    }

    @Test fun resumeOnlySelectedStepAndInvalidateDependentCheckpoints() {
        val point = AgentCheckpoint("built", "run tests")
        val paused = book.copy(checkpoints = mapOf("s1" to point))
        val selected = AgentSelection(false, "s1")
        val packet = paused.packet(profile, selected).valueOrNull()!!
        assertTrue("built" in packet && "run tests" in packet)
        assertFalse("built" in paused.packet(profile, selected.copy(step = "s2")).valueOrNull()!!)
        assertFalse("built" in paused.packet(profile, AgentSelection()).valueOrNull()!!)
        assertTrue(paused.complete("s1", "OK").checkpoints.isEmpty())
        val ready = paused.complete("s1", "OK").complete("s2", "OK").copy(checkpoints = mapOf("verify" to point))
        assertTrue(ready.reopen("s1").checkpoints.isEmpty())
        for (id in listOf("missing", "verify")) assertIs<Outcome.Failure>(book.copy(checkpoints = mapOf(id to point)).checked(profile))
        for (bad in listOf(point.copy(progress = " "), point.copy(next = "a".repeat(1001))))
            assertIs<Outcome.Failure>(book.copy(checkpoints = mapOf("s1" to bad)).checked(profile))
    }

    @Test fun transferUsesExactlyThePreviewAndStepScope() {
        val task = book.copy(plan = "a|Build|src/Main.kt|\nb|Verify||a")
        val selection = AgentSelection(false, "a", setOf("SDK"))
        val handoff = task.handoff(profile, selection).valueOrNull()!!
        assertEquals(setOf("src/Main.kt"), handoff.scope)
        assertEquals(task.packet(profile, selection).valueOrNull(), handoff.text)
        assertFalse("hidden note" in handoff.text || skill.body in handoff.text || goal in handoff.text)
        assertIs<Outcome.Failure>(task.handoff(profile, AgentSelection()))
        assertIs<Outcome.Failure>(task.complete("a", "OK").handoff(profile, selection))
    }

    @Test fun checksRemainLocalAndCannotTargetAnUnknownStep() {
        val rules = "src/file|private criteria"
        val checked = book.copy(checks = mapOf("s1" to rules))
        assertFalse("private criteria" in checked.packet(profile, AgentSelection(step = "s1")).valueOrNull()!!)
        assertEquals(checked.checks, checked.complete("s1", "OK").reopen("s1").checks)
        assertIs<Outcome.Failure>(book.copy(checks = mapOf("missing" to rules)).checked(profile))
    }

    @Test fun singleGoalCycleAndScope() {
        val one = AgentBook("Fix", AgentBook.decompose("Fix").valueOrNull()!!)
        assertEquals(listOf("inspect", "implement", "verify"), one.steps().valueOrNull()!!.map { it.slug })
        assertIs<Outcome.Failure>(AgentBook.decompose("x | y"))
        assertIs<Outcome.Failure>(AgentBook.decompose("step\n".repeat(12)))
        assertEquals(DiagCode.DEPENDENCY_CYCLE, book.copy(plan = "a|A||b\nb|B||a").checked(profile).errors.single().code)
        val scoped = ContextProfile(mode = ContextMode.SCOPED, roots = listOf("src"))
        for (path in listOf("test/file", "src/.env"))
            assertIs<Outcome.Failure>(book.copy(plan = "a|A|$path|\nb|B||a").checked(scoped))
    }

    @Test fun onlySelectedEntriesReachThePacketAndBudgetIsEnforced() {
        val selection = AgentSelection(false, notes = setOf("SDK"), skills = setOf(skill.name))
        val packet = book.packet(profile, selection).valueOrNull()!!
        assertTrue(skill.body in packet && "Минимум 30" in packet)
        assertFalse(goal in packet || "hidden note" in packet || skill.description in packet)
        assertFalse(skill.body in book.packet(profile, AgentSelection()).valueOrNull()!!)
        assertIs<Outcome.Failure>(book.copy(skills = emptyMap()).packet(profile, selection))
        val large = book.copy(notes = mapOf("SDK" to "x".repeat(3000)))
        assertEquals(DiagCode.CONTEXT_BUDGET_EXCEEDED, large.packet(profile.copy(maxTokens = 500), selection).errors.single().code)
    }

    @Test fun skillImportAcceptsOnlyTheDocumentedTextSubset() {
        val text = "---\nname: ${skill.name}\ndescription: ${skill.description}\n---\n${skill.body}"
        assertEquals(skill, AgentSkill.parse(text.replace("\n", "\r\n")).valueOrNull())
        for (bad in listOf(text.replace(skill.name, "../run"), text.replace(skill.name, "bad--id"),
            text.replace("description:", "allowed-tools:"), text.replace("name:", "license: MIT\nname:"),
            text.replace(skill.body, ""), text + "x".repeat(8000)))
            assertIs<Outcome.Failure>(AgentSkill.parse(bad))
    }

    @Test fun storeIsEncryptedBoundToWorkspaceAndRejectsLostUpdates() {
        val cipher = EditorDraftStoreTest.TestCipher()
        val key = "a".repeat(64)
        val other = "b".repeat(64)
        fun documents() = DocumentStore(NioVfs(dir), "books")
        fun store(id: String = key) = AgentBookStore(documents(), cipher, id, profile)
        assertIs<Outcome.Success<Unit>>(store().save(book, null))
        assertFalse("hidden note" in dir.resolve("books/$key").toFile().readText())
        val saved = store().load().valueOrNull()!!
        assertEquals(book, saved.book)
        assertEquals(AgentBook(), store(other).load().valueOrNull()!!.book)
        assertEquals(DiagCode.STATE_CONFLICT, store().save(AgentBook(), null).errors.single().code)
        documents().write(other, documents().read(key).valueOrNull()!!.content)
        assertIs<Outcome.Failure>(store(other).load())
        assertIs<Outcome.Failure>(store(other).save(book, null))
        val paused = book.copy(checks = mapOf("s1" to "src/file|expected"), checkpoints = mapOf("s1" to AgentCheckpoint("checkpoint secret", "verify")))
        assertIs<Outcome.Success<Unit>>(store().save(paused, saved.hash))
        assertFalse("checkpoint secret" in dir.resolve("books/$key").toFile().readText())
        val restored = store().load().valueOrNull()!!
        assertEquals(paused, restored.book)
        assertIs<Outcome.Failure>(store().save(AgentBook(), saved.hash))
        assertIs<Outcome.Success<Unit>>(store().save(AgentBook(), restored.hash))
        assertEquals(AgentBook(), store().load().valueOrNull()!!.book)
    }
}

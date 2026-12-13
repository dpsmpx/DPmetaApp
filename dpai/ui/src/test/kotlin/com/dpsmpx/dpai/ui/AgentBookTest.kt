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
        assertIs<Outcome.Success<Unit>>(store().save(AgentBook(), saved.hash))
        assertEquals(AgentBook(), store().load().valueOrNull()!!.book)
    }
}

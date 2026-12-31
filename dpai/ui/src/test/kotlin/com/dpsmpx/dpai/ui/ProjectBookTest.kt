package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.verification.VerifyStage
import com.dpsmpx.dpai.verification.VerifyStep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/** Рабочие проекты (D-179): список, выбранный проект, каталог журнала и чтение прежнего одиночного документа. */
class ProjectBookTest {
    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(77))
    private val target = ids.next(IdKinds.TARGET)
    private fun project(name: String) = ProjectEntry(ids.next(IdKinds.PROJECT), ids.next(IdKinds.REPOSITORY), target, "/root/$name", "/root/trees-$name", "main", emptyList())

    @Test
    fun legacySingleProjectBecomesFirstWithLiveJournal() {
        val old = project("galdhold")
        val read = assertIs<Outcome.Success<Projects>>(Projects.fromJson(ProjectBook.toJson(old))).value
        assertEquals(listOf(old), read.projects)
        assertEquals(old, read.current)
        assertEquals("live", read.journalDir(old.project), "прежний контур — на прежнем месте журнала")
    }

    @Test
    fun preservesStagesAndReadsOldChecks() {
        val checks = listOf(VerifyStep("формат", listOf("./check", "'\""), timeout = 20.seconds, stage = VerifyStage.MECHANICAL),
            VerifyStep("устройство", listOf("./device"), required = false, stage = VerifyStage.SPECIALIZED))
        val p = project("pipeline").copy(checks = checks)
        val saved = ProjectBook.toJson(p)
        assertEquals(p, ProjectBook.fromJson(saved).valueOrNull())
        assertEquals(checks, VerifyStepDraft.validate(checks.map(VerifyStepDraft::of)).valueOrNull())
        val oldChecks = JsonArray(checks.map { JsonObject.of("name" to JsonString(it.name), "command" to JsonArray(it.command.map(::JsonString))) })
        val old = JsonObject(saved.fields + mapOf("version" to JsonNumber.of(2), "checks" to oldChecks))
        assertEquals(checks.map { VerifyStep(it.name, it.command) }, ProjectBook.fromJson(old).valueOrNull()?.checks)
    }

    @Test
    fun listKeepsSelectionAndJournalPlaces() {
        val a = project("a")
        val b = project("b")
        val c = project("c")
        var p = assertIs<Outcome.Success<Projects>>(Projects.EMPTY.put(a)).value
        assertEquals(a.project, p.liveProject, "первый проект без прежнего журнала получает live/")
        p = assertIs<Outcome.Success<Projects>>(p.put(b)).value
        assertEquals(b, p.current, "добавленный — выбран")
        assertEquals("live-projects/${b.project.value}", p.journalDir(b.project))
        p = assertIs<Outcome.Success<Projects>>(p.select(a.project)).value
        assertEquals(a, p.current)
        // Убранный проект с live/ этот каталог не освобождает: новый проект пишет в свой.
        p = p.remove(a.project)
        assertEquals(b, p.current)
        p = assertIs<Outcome.Success<Projects>>(p.put(c)).value
        assertEquals("live-projects/${c.project.value}", p.journalDir(c.project))
        assertEquals(a.project, p.liveProject)
        val back = assertIs<Outcome.Success<Projects>>(Projects.fromJson(Projects.toJson(p))).value
        assertEquals(p, back)
        // Замена по id не добавляет второй; тот же репозиторий вторым проектом — отказ.
        val edited = b.copy(integrationBranch = "develop")
        assertEquals(listOf(edited, c), assertIs<Outcome.Success<Projects>>(p.put(edited)).value.projects)
        assertIs<Outcome.Failure>(p.put(project("x").copy(repository = c.repository)))
        assertIs<Outcome.Failure>(p.put(project("x").copy(root = c.root + "/")), "тот же каталог на том же target — дубликат, хотя id новые")
        assertIs<Outcome.Failure>(p.select(ids.next(IdKinds.PROJECT)))
        assertNull(Projects.EMPTY.current)
    }

    @Test
    fun brokenDocumentsAreRefused() {
        val a = project("a")
        val twice = JsonObject(Projects.toJson(Projects(listOf(a, a))).fields)
        assertIs<Outcome.Failure>(Projects.fromJson(twice), "проект дважды")
        assertIs<Outcome.Failure>(Projects.fromJson(JsonObject(Projects.toJson(Projects(listOf(a))).fields + ("version" to JsonNumber.of(2)))))
        assertIs<Outcome.Failure>(Projects.fromJson(JsonObject(mapOf("format" to JsonString("dpai.other"), "version" to JsonNumber.of(1)))))
        var many = Projects.EMPTY
        repeat(Projects.MAX) { many = assertIs<Outcome.Success<Projects>>(many.put(project("p$it"))).value }
        assertIs<Outcome.Failure>(many.put(project("лишний")))
    }

    @Test
    fun persistsTaskEconomyWithOlderBudgetDefaults() {
        val original = project("economy")
        val economy = com.dpsmpx.dpai.tasks.TaskEconomy(com.dpsmpx.dpai.tasks.EconomyMode.QUALITY, taskCalls = 12, auditReserve = 2)
        val saved = ProjectBook.toJson(original.copy(economy = economy))
        assertEquals(JsonNumber.of(4), saved["version"])
        assertEquals(economy, ProjectBook.fromJson(saved).valueOrNull()?.economy)
        assertEquals(JsonNumber.of(3), ProjectBook.toJson(original)["version"])
        assertEquals(com.dpsmpx.dpai.tasks.TaskEconomy.DEFAULT, ProjectBook.fromJson(ProjectBook.toJson(original)).valueOrNull()?.economy)
    }

    @Test fun attachingNewProjectDoesNotMoveCurrentSelectionOrOverwriteSettings() {
        val a = project("a")
        val b = project("b")
        val initial = Projects(emptyList()).registerForChat(a).valueOrNull()!!
        assertEquals(a, initial.current)
        val both = initial.registerForChat(b).valueOrNull()!!
        assertEquals(a, both.current)
        assertEquals(a.project, both.liveProject)
        assertEquals(listOf(a, b), both.projects)
        assertEquals(both, both.registerForChat(b).valueOrNull())
        assertIs<Outcome.Failure>(both.registerForChat(b.copy(integrationBranch = "other")))
        assertIs<Outcome.Failure>(both.registerForChat(project("b")))
    }
}

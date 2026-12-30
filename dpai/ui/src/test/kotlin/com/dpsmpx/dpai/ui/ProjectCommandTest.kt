package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.automation.AutomationApi
import com.dpsmpx.dpai.automation.AutomationCatalog
import com.dpsmpx.dpai.automation.AutomationParameter
import com.dpsmpx.dpai.automation.VerificationAutomations
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.operation.Actor
import com.dpsmpx.dpai.core.operation.ActorKind
import com.dpsmpx.dpai.core.operation.OperationStatus
import com.dpsmpx.dpai.core.operation.Provenance
import com.dpsmpx.dpai.core.operations.ActionLevel
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ProjectCommandTest {
    private val clock = ManualClock()
    private val ids = IdGenerator(clock, RandomSource.seeded(224))
    private val target = TargetForm.inApp(ids.next(IdKinds.TARGET), "Linux", "/root/.claude").valueOrNull()!!
    private val project = ApiQuickStart.adopt(ids, ApiQuickStart.Clone("owner/game", "main"), listOf(target), emptyList()) { error("target") }.valueOrNull()!!
    private val root = project.root
    private val entries = ManualAutomations.describe(emptyMap(), null, root, target.platform) +
        VerificationAutomations.describe(null, root) + DependencyAutomations.describe(root, target.platform, true) +
        DevelopmentTools.describe(root, target.platform, true) + ContextTools.describe(root, target.platform) +
        EnvironmentAutomations.describe(true, true, root)

    @Test fun listAndGitHistoryWorkWithTheWholeProjectCatalog() {
        val catalog = assertIs<Outcome.Success<AutomationCatalog>>(AutomationContext.bind(entries, project, target)).value
        val listing = AutomationApi.list(catalog, JsonObject.of()).valueOrNull()!!
        assertTrue((listing["entries"] as JsonArray).items.isNotEmpty())
        val history = ContextTools.request("get_change_history", JsonObject.of()).valueOrNull()!!
        val entry = catalog.byId(history.first)!!
        assertEquals("context.history", entry.id)
        assertIs<Outcome.Success<*>>(AutomationApi.describe(catalog, JsonObject.of("id" to json(entry.id))))
        val result = catalog.invoke(entry.id, entry.revision, JsonObject.of(), Provenance(Actor(ActorKind.AGENT, "API")),
            ids, clock, { false }, { Outcome.success(Unit) }, { _, args ->
                assertTrue(args.isEmpty())
                Outcome.success(JsonObject.of())
            })
        assertEquals(OperationStatus.SUCCEEDED, result.status)
    }

    @Test fun onlyContextFieldsCanExceedTheOrdinaryLimit() {
        val task = entries.single { it.id == "context.task" }
        for ((key, size) in mapOf("paths" to 20_000, "objective" to 16_000, "acceptance" to 8000)) {
            val parameter = task.parameters.single { it.name == key }
            assertEquals(size, parameter.maxLength)
            fun request(n: Int) = AutomationApi.call(JsonObject.of("id" to json(task.id), "revision" to json(task.revision),
                "parameters" to JsonArray(listOf(JsonObject.of("name" to json(key), "value" to json("x".repeat(n)))))))
            assertIs<Outcome.Success<*>>(request(size))
            assertIs<Outcome.Failure>(request(size + 1))
        }
        val command = entries.single { it.id == ProjectCommand.ID }
        val bad = command.copy(parameters = listOf(AutomationParameter("argv", "argv", emptyList(), text = true, maxLength = 4097)))
        assertIs<Outcome.Failure>(AutomationCatalog.of(listOf(bad)))
    }

    @Test fun shellIsExplicitAndRunsThroughTheExistingDangerousPlan() {
        val entry = AutomationCatalog.of(entries).valueOrNull()!!.byId(ProjectCommand.ID)!!
        for (args in listOf(listOf("git", "status", "-sb"), listOf("/bin/sh", "-c", "pwd && git log -5 --oneline"))) {
            val input = JsonObject.of("argv" to JsonArray(args.map(::JsonString)), "timeoutSeconds" to json(25))
            val values = ProjectCommand.parameters(input).valueOrNull()!!
            val result = AutomationCatalog.of(entries).valueOrNull()!!.invoke(entry.id, entry.revision, values,
                Provenance(Actor(ActorKind.AGENT, "API")), ids, clock, { false }, { Outcome.success(Unit) }, { _, params ->
                    val plan = EnvironmentPlan.create(entry.id, params).valueOrNull()!!
                    assertEquals(ActionLevel.DANGEROUS, plan.level)
                    assertTrue(plan.snapshot)
                    assertEquals(args, plan.profile.steps.single().command)
                    assertEquals(25L, plan.profile.steps.single().timeoutSeconds)
                    Outcome.success(JsonObject.of())
                })
            assertEquals(OperationStatus.SUCCEEDED, result.status)
        }
    }

    @Test fun shellScriptIsExplicitAndArgvRemainsLiteral() {
        val script = "pwd && git status -sb"
        val command = ProjectCommand.parameters(JsonObject.of("script" to json(script))).valueOrNull()!!
        fun plan(raw: String) = EnvironmentPlan.create(ProjectCommand.ID, mapOf("argv" to raw))
        val resolved = plan((command["argv"] as JsonString).value).valueOrNull()!!
        assertEquals(listOf("/bin/sh", "-c", script), resolved.profile.steps.single().command)
        assertTrue(resolved.snapshot)
        assertEquals(ActionLevel.DANGEROUS, resolved.level)
        assertIs<Outcome.Failure>(plan("""["pwd","&&","git","status","-sb"]"""))
        assertIs<Outcome.Failure>(plan("""["pwd && git status -sb"]"""))
        assertEquals(listOf("echo", "a && b"), plan("""["echo","a && b"]""").valueOrNull()!!.profile.steps.single().command)
        for (invalid in listOf(JsonObject.of("script" to json(" ")), JsonObject.of("script" to json("x"), "argv" to JsonArray(listOf(json("y")))),
            JsonObject.of("script" to json("pwd"), "snapshot" to json("skip"))))
            assertIs<Outcome.Failure>(ProjectCommand.parameters(invalid))
    }

    @Test fun directToolCannotSupplyApprovalsOrSkipSnapshots() {
        val argv = JsonArray(listOf(json("git"), json("status")))
        for (input in listOf(JsonObject.of(), JsonObject.of("argv" to json("git status")),
            JsonObject.of("argv" to JsonArray(listOf(json(1)))), JsonObject.of("argv" to JsonArray(emptyList())),
            JsonObject.of("argv" to JsonArray(List(65) { json("x") })),
            JsonObject.of("argv" to argv, "timeoutSeconds" to json(3601)),
            JsonObject.of("argv" to argv, "approved" to json(true)), JsonObject.of("argv" to argv, "snapshot" to json("skip"))))
            assertIs<Outcome.Failure>(ProjectCommand.parameters(input))
    }
}

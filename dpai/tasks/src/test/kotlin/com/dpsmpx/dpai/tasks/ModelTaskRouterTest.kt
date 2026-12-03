package com.dpsmpx.dpai.tasks

import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfiles
import com.dpsmpx.dpai.accounts.ModelAvailability
import com.dpsmpx.dpai.accounts.ModelCapabilities
import com.dpsmpx.dpai.accounts.ModelRole
import com.dpsmpx.dpai.accounts.ModelVerification
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.measure.Measure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelTaskRouterTest {
    private fun profile(suffix: Char, model: String, cost: Long): ApiProfile {
        val id = IdKinds.ACCOUNT.trusted("acc_01J9ZQ3K8M7N6P5R4S3T2V1W0$suffix")
        val p = ApiProfiles.form(id, "API", ProviderKind.ANTHROPIC, "", model, null, false).valueOrNull()!!
        return p.copy(capabilities = ModelCapabilities(ModelCapabilities.binding(p),
            roles = setOf(ModelRole.IMPLEMENTER, ModelRole.REVIEWER, ModelRole.AUDITOR),
            tools = Measure.observed(setOf("read_file")),
            contextTokens = Measure.estimated(32000L),
            code = Measure.observed(true), reasoning = Measure.observed(true),
            relativeCost = Measure.estimated(cost), remainingCalls = Measure.estimated(10L),
            maximumComplexity = Measure.estimated(4L), availability = Measure.observed(ModelAvailability.AVAILABLE)))
    }

    private val a = profile('X', "model-a", 5)
    private val b = profile('Y', "model-b", 2)
    private val c = profile('Z', "model-a", 1)
    private fun policy(vararg profiles: ApiProfile) =
        AiModePolicy(if (profiles.size == 1) AiMode.SINGLE else AiMode.MULTI_SEQUENTIAL, profiles.map { AiModelRef.api(it) })
    private val request = ModelRouteRequest(ModelRole.IMPLEMENTER,
        DifficultyAssessment(TaskDifficulty.COMPLEX, emptyList(), emptyList(), false, false),
        requiredTools = setOf("read_file"), minimumContextTokens = 1000, requiresCode = true)

    @Test fun evidencePrecedesPriceAndInputOrderDoesNotChangeSelection() {
        val verified = a.copy(capabilities = a.capabilities!!.record(ModelVerification("a".repeat(64), 4, true)))
        val p = policy(a, b)
        val first = ModelTaskRouter.select(listOf(b, verified), p, request)
        assertEquals(listOf(AiModelRef.api(a), AiModelRef.api(b)), first.candidates.map { it.ref })
        assertEquals(first, ModelTaskRouter.select(listOf(verified, b), p, request))
        assertTrue(first.candidates.first().verifiedAtRequiredDifficulty)
        assertFalse(first.candidates.last().verifiedAtRequiredDifficulty)
    }

    @Test fun balancesMeasuredCycleCostAndKeepsCustomPriority() {
        val ar = AiModelRef.api(a)
        val br = AiModelRef.api(b)
        val measured = mapOf(ar to RouteHistory(4, 4, 4_000), br to RouteHistory(4, 2, 8_000))
        val profiles = listOf(a, b)
        val ordered = policy(b, a)
        assertEquals(br, ModelTaskRouter.select(profiles, ordered, request).candidates.first().ref)
        assertEquals(ar, ModelTaskRouter.select(profiles, ordered, request.copy(history = measured)).candidates.first().ref)
        assertEquals(br, ModelTaskRouter.select(profiles, ordered, request.copy(history = measured, economy = EconomyMode.CUSTOM)).candidates.first().ref)
    }

    @Test fun policyAndManualRestrictionsCannotBeBypassed() {
        val result = ModelTaskRouter.select(listOf(a, b), policy(a), request)
        assertEquals(listOf(AiModelRef.api(a)), result.candidates.map { it.ref })
        assertEquals(ModelRouteRejection.NOT_ALLOWED, result.rejected[AiModelRef.api(b)])
        val denied = ModelTaskRouter.select(listOf(a, b), policy(a, b), request.copy(allowedProfiles = emptySet()))
        assertTrue(denied.candidates.isEmpty())
    }

    @Test fun unknownCapabilitiesAndStaleBindingDoNotPass() {
        val stale = a.copy(model = "model-changed")
        val unknown = b.copy(capabilities = b.capabilities!!.copy(tools = Measure.unknown("не проверены")))
        val result = ModelTaskRouter.select(listOf(stale, unknown), policy(stale, unknown), request)
        assertEquals(ModelRouteRejection.PROFILE_MISSING_OR_STALE, result.rejected[AiModelRef.api(stale)])
        assertEquals(ModelRouteRejection.TOOLS_UNSUPPORTED, result.rejected[AiModelRef.api(unknown)])
        assertTrue(result.candidates.isEmpty())
    }

    @Test fun reviewerMustHaveDifferentKnownModelAndProfile() {
        val review = request.copy(role = ModelRole.REVIEWER)
        val p = policy(a, b, c)
        assertEquals(ModelRouteRejection.INDEPENDENCE_UNPROVEN, ModelTaskRouter.select(listOf(a, b, c), p, review).blocked)
        val result = ModelTaskRouter.select(listOf(a, b, c), p, review.copy(previousExecutors = setOf(AiModelRef.api(a))))
        assertEquals(listOf(AiModelRef.api(b)), result.candidates.map { it.ref })
        assertEquals(ModelRouteRejection.INDEPENDENCE_UNPROVEN, result.rejected[AiModelRef.api(c)])
    }

    @Test fun explicitConfirmationDoesNotLowerDifficulty() {
        val assessment = TaskDifficultyClassifier.assess(TaskFacts(), TaskDifficulty.CRITICAL)
        val critical = request.copy(assessment = assessment)
        assertEquals(ModelRouteRejection.CONFIRMATION_REQUIRED, ModelTaskRouter.select(listOf(a), policy(a), critical).blocked)
        val result = ModelTaskRouter.select(listOf(a), policy(a), critical.copy(confirmedAssessment = true))
        assertEquals(ModelRouteRejection.DIFFICULTY_UNSUPPORTED, result.rejected[AiModelRef.api(a)])
    }

    @Test fun unavailableExhaustedAndFailedVerificationAreRejected() {
        val unavailable = a.copy(capabilities = a.capabilities!!.copy(availability = Measure.observed(ModelAvailability.RATE_LIMITED)))
        val exhausted = b.copy(capabilities = b.capabilities!!.copy(remainingCalls = Measure.observed(0L)))
        val failed = c.copy(capabilities = c.capabilities!!.record(ModelVerification("b".repeat(64), 4, false)))
        val result = ModelTaskRouter.select(listOf(unavailable, exhausted, failed), policy(a, b, c), request)
        assertEquals(ModelRouteRejection.UNAVAILABLE, result.rejected[AiModelRef.api(a)])
        assertEquals(ModelRouteRejection.QUOTA_EXHAUSTED, result.rejected[AiModelRef.api(b)])
        assertEquals(ModelRouteRejection.VERIFICATION_FAILED, result.rejected[AiModelRef.api(c)])
        assertTrue(result.candidates.isEmpty())
    }

    @Test fun apiQueueUsesReadyOrderingAndDoesNotConfirmUnknownFacts() {
        val clock = com.dpsmpx.dpai.core.clock.ManualClock()
        val ids = com.dpsmpx.dpai.core.ids.IdGenerator(clock, com.dpsmpx.dpai.core.clock.RandomSource.seeded(111))
        fun row(priority: Priority, held: Boolean = false) = TaskRecord(
            ids.next(IdKinds.TASK), "task", "objective", priority, emptySet(), emptySet(),
            TaskPolicy(), clock.now(), state = com.dpsmpx.dpai.core.state.TaskState.READY, held = held)
        val low = row(Priority.NORMAL)
        val high = row(Priority.HIGH)
        val held = row(Priority.HIGH, true)
        val state = TasksState(listOf(low, high, held).associateBy { it.id })
        val result = ApiQueueRouting.plan(Tasks(), state, clock.now(), listOf(a, b), policy(a, b))
        assertEquals(listOf(high.id, low.id), result.map { it.task })
        assertTrue(result.all { it.selection.blocked == ModelRouteRejection.CONFIRMATION_REQUIRED })
        assertEquals(com.dpsmpx.dpai.core.state.TaskState.READY, state.tasks.getValue(high.id).state)
    }

    @Test fun apiQueueKeepsManualModelAndReassessesFreshRisk() {
        val clock = com.dpsmpx.dpai.core.clock.ManualClock()
        val id = com.dpsmpx.dpai.core.ids.IdGenerator(clock, com.dpsmpx.dpai.core.clock.RandomSource.seeded(112)).next(IdKinds.TASK)
        val record = TaskRecord(id, "task", "objective", Priority.NORMAL, emptySet(), emptySet(),
            TaskPolicy(model = a.model), clock.now(), state = com.dpsmpx.dpai.core.state.TaskState.READY)
        val state = TasksState(mapOf(id to record))
        val fresh = TaskFacts(files = Measure.observed(1), modules = Measure.observed(1), changedLines = Measure.observed(10),
            dependencies = Measure.observed(0), architectural = Measure.observed(false), securitySensitive = Measure.observed(false),
            irreversible = Measure.observed(false), novelSolution = Measure.observed(false), checksAvailable = Measure.observed(true),
            specificationComplete = Measure.observed(true), regressionRisk = Measure.observed(false))
        val route = ApiQueueRouting.plan(Tasks(), state, clock.now(), listOf(a,b), policy(a,b), fresh = { fresh }).single()
        assertEquals(listOf(AiModelRef.api(a)), route.selection.candidates.map { it.ref })
        val critical = ApiQueueRouting.plan(Tasks(), state, clock.now(), listOf(a,b), policy(a,b),
            fresh = { fresh.copy(securitySensitive = Measure.observed(true)) }).single()
        assertEquals(TaskDifficulty.CRITICAL, critical.assessment.difficulty)
        assertEquals(ModelRouteRejection.CONFIRMATION_REQUIRED, critical.selection.blocked)
        assertTrue(ApiQueueRouting.plan(Tasks(), state, clock.now(), listOf(a,b), policy(a,b), eligible = { false }).isEmpty())
    }

    @Test fun unknownCostIsNotFreeAndUnknownQuotaIsNotZero() {
        val unknown = a.copy(capabilities = a.capabilities!!.copy(
            relativeCost = Measure.unknown("нет цены"), remainingCalls = Measure.unknown("нет остатка")))
        val result = ModelTaskRouter.select(listOf(unknown, b), policy(a, b), request)
        assertEquals(listOf(AiModelRef.api(b), AiModelRef.api(a)), result.candidates.map { it.ref })
        assertEquals(null, result.candidates.last().remainingCalls)
    }
}

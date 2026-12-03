package com.dpsmpx.dpai.tasks

import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ModelAvailability
import com.dpsmpx.dpai.accounts.ModelCapabilities
import com.dpsmpx.dpai.accounts.ModelRole

/** Отбор не резервирует исполнителя и не выдаёт разрешений на запуск или инструменты. */
data class ModelRouteRequest(
    val role: ModelRole,
    val assessment: DifficultyAssessment,
    val requiredTools: Set<String> = emptySet(),
    val minimumContextTokens: Long = 0,
    val requiresCode: Boolean = false,
    val requiresReasoning: Boolean = false,
    val allowedProfiles: Set<AiModelRef>? = null,
    val previousExecutors: Set<AiModelRef> = emptySet(),
    val confirmedAssessment: Boolean = false,
    val economy: EconomyMode = EconomyMode.BALANCED,
    val history: Map<AiModelRef, RouteHistory> = emptyMap(),
    val recoveringQuality: Boolean = false,
) {
    init { require(minimumContextTokens >= 0) }
}

enum class ModelRouteRejection {
    CONFIRMATION_REQUIRED, INDEPENDENCE_UNPROVEN, NOT_ALLOWED,
    PROFILE_MISSING_OR_STALE, ROLE_UNSUPPORTED, DIFFICULTY_UNSUPPORTED,
    UNAVAILABLE, QUOTA_EXHAUSTED, TOOLS_UNSUPPORTED, CONTEXT_INSUFFICIENT,
    CODE_UNSUPPORTED, REASONING_UNSUPPORTED, VERIFICATION_FAILED,
}

/** Наблюдаемые токены полного цикла сравнимых задач, включая его провалы. */
data class RouteHistory(val tasks: Int, val passes: Int, val tokens: Long) {
    val tokensPerPass: Long? get() = if (tasks >= 3 && passes > 0) tokens / passes else null
    val passRate: Int? get() = if (tasks >= 3) (100L * passes / tasks).toInt() else null
}

data class ModelRouteCandidate(
    val ref: AiModelRef,
    val verifiedAtRequiredDifficulty: Boolean,
    val relativeCost: Long?,
    val remainingCalls: Long?,
    val capacity: Long = 0,
)

data class ModelRouteSelection(
    val candidates: List<ModelRouteCandidate>,
    val rejected: Map<AiModelRef, ModelRouteRejection>,
    val blocked: ModelRouteRejection? = null,
)

/** Чистый, детерминированный отбор API-профилей по сведениям, а не по названию модели.
 * Неизвестная обязательная возможность не считается поддержанной.
 * Окончательный допуск и атомарный резерв остаются в AiAdmission.
 */
object ModelTaskRouter {
    fun select(
        profiles: List<ApiProfile>,
        policy: AiModePolicy,
        request: ModelRouteRequest,
    ): ModelRouteSelection {
        fun blocked(reason: ModelRouteRejection) = ModelRouteSelection(emptyList(), emptyMap(), reason)
        if (request.assessment.confirmation && !request.confirmedAssessment) {
            return blocked(ModelRouteRejection.CONFIRMATION_REQUIRED)
        }
        val independent = request.role == ModelRole.REVIEWER || request.role == ModelRole.AUDITOR
        if (independent && request.previousExecutors.isEmpty()) {
            return blocked(ModelRouteRejection.INDEPENDENCE_UNPROVEN)
        }
        val rank = request.assessment.difficulty.rank
        val rejected = linkedMapOf<AiModelRef, ModelRouteRejection>()
        val candidates = arrayListOf<ModelRouteCandidate>()
        for (profile in profiles.sortedBy { it.id.value }) {
            // Пустая модель допустима в старой форме, но не в автоматическом маршруте.
            if (profile.model.isBlank()) continue
            val ref = AiModelRef.api(profile)
            val caps = profile.capabilities?.takeIf { it.binding == ModelCapabilities.binding(profile) }
            val result = caps?.verified?.lastOrNull { it.complexity >= rank }
            val reason = when {
                ref !in policy.allowed || request.allowedProfiles?.contains(ref) == false -> ModelRouteRejection.NOT_ALLOWED
                independent && request.previousExecutors.any {
                    it.profile == ref.profile || it.model == null || it.model.equals(ref.model, ignoreCase = true)
                } -> ModelRouteRejection.INDEPENDENCE_UNPROVEN
                caps == null -> ModelRouteRejection.PROFILE_MISSING_OR_STALE
                request.role !in caps.roles -> ModelRouteRejection.ROLE_UNSUPPORTED
                (caps.maximumComplexity.orNull() ?: 0L) < rank -> ModelRouteRejection.DIFFICULTY_UNSUPPORTED
                caps.availability.orNull() != ModelAvailability.AVAILABLE -> ModelRouteRejection.UNAVAILABLE
                caps.remainingCalls.orNull() == 0L -> ModelRouteRejection.QUOTA_EXHAUSTED
                request.requiredTools.isNotEmpty() && caps.tools.orNull()?.containsAll(request.requiredTools) != true -> ModelRouteRejection.TOOLS_UNSUPPORTED
                request.minimumContextTokens > 0 && (caps.contextTokens.orNull() ?: 0L) < request.minimumContextTokens -> ModelRouteRejection.CONTEXT_INSUFFICIENT
                request.requiresCode && caps.code.orNull() != true -> ModelRouteRejection.CODE_UNSUPPORTED
                request.requiresReasoning && caps.reasoning.orNull() != true -> ModelRouteRejection.REASONING_UNSUPPORTED
                result?.passed == false -> ModelRouteRejection.VERIFICATION_FAILED
                else -> null
            }
            if (reason != null) {
                rejected[ref] = reason
            } else if (caps != null) {
                candidates += ModelRouteCandidate(ref, result?.passed == true, caps.relativeCost.orNull(), caps.remainingCalls.orNull(), caps.maximumComplexity.orNull() ?: 0L)
            }
        }
        val verified = compareByDescending<ModelRouteCandidate> { it.verifiedAtRequiredDifficulty }
        val nominal = compareBy<ModelRouteCandidate> { it.relativeCost == null }.thenBy { it.relativeCost }
        val comparable = candidates.count { request.history[it.ref]?.tokensPerPass != null } >= 2
        val cycleCost = if (comparable) {
            compareBy<ModelRouteCandidate> { request.history[it.ref]?.tokensPerPass == null }
                .thenBy { request.history[it.ref]?.tokensPerPass }
        } else nominal
        val order = when {
            request.recoveringQuality || request.economy == EconomyMode.QUALITY ->
                verified.thenByDescending { it.capacity }.thenByDescending { request.history[it.ref]?.passRate }.then(cycleCost)
            request.economy == EconomyMode.CUSTOM -> verified
            request.economy == EconomyMode.ECONOMY -> verified.then(cycleCost).then(nominal)
            else -> verified.then(cycleCost).thenByDescending { request.history[it.ref]?.passRate }.then(nominal)
        }
        val ranked = if (request.economy == EconomyMode.CUSTOM && !request.recoveringQuality) order
            else order.thenBy { it.remainingCalls == null }.thenByDescending { it.remainingCalls }
        val ordered = candidates.sortedWith(ranked.thenBy { policy.allowed.indexOf(it.ref) })
        return ModelRouteSelection(ordered, rejected)
    }
}

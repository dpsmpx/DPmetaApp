package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.execution.target.EnvironmentKind
import com.dpsmpx.dpai.execution.target.EnvironmentObservation

/** Отсутствие требований отличается от отсутствия сведений об обязательной политике. */
internal sealed interface EnvironmentRequirements {
    data object Legacy : EnvironmentRequirements
    data object Unavailable : EnvironmentRequirements
    data class Required(
        val revision: String,
        val kinds: Set<EnvironmentKind>,
        val capabilities: Set<String>,
    ) : EnvironmentRequirements
}

/** Привязка результата проверки, а не новый резерв или право на запуск. */
internal data class EnvironmentProof(
    val target: ExecutionTargetId,
    val requirements: EnvironmentRequirements.Required,
    val instance: String,
    val generation: String,
    val bindingRevision: String,
    val rulesRevision: String,
    val kind: EnvironmentKind,
) {
    /** Каноническая идентичность политики и среды: порядок Set не влияет.
     * Отпечаток не является свежим доказательством и не заменяет проверку дерева.
     */
    fun fingerprint(): String = Hashing.sha256(JsonObject.of(
        "schema" to JsonString("dpai.environment-proof.v1"), "target" to JsonString(target.value),
        "revision" to JsonString(requirements.revision),
        "kinds" to JsonArray(requirements.kinds.map { it.name }.sorted().map(::JsonString)),
        "capabilities" to JsonArray(requirements.capabilities.sorted().map(::JsonString)),
        "instance" to JsonString(instance), "generation" to JsonString(generation),
        "binding" to JsonString(bindingRevision), "rules" to JsonString(rulesRevision),
        "kind" to JsonString(kind.name),
    )).hex
}

/** Чистая проверка: не выбирает слот, не запускает процессы и не обращается к SSH. */
internal object EnvironmentAdmission {
    fun evaluate(
        requirements: EnvironmentRequirements,
        target: ExecutionTargetId,
        observed: EnvironmentObservation?,
        now: Timestamp,
    ): Outcome<EnvironmentProof?> {
        if (requirements == EnvironmentRequirements.Legacy) return Outcome.success(null)
        if (requirements !is EnvironmentRequirements.Required || requirements.revision.isBlank() || requirements.kinds.isEmpty())
            return denied("обязательные требования к среде недоступны")
        if (observed == null || !observed.trustedHost)
            return denied("нет подтверждения среды от доверенного хоста")
        if (observed.target != target || listOf(observed.instance, observed.generation, observed.bindingRevision, observed.rulesRevision).any(String::isBlank))
            return denied("среда не привязана к выбранному target")
        if (now < observed.observedAt || now >= observed.expiresAt)
            return denied("сведения о среде устарели или имеют неверное время")
        if (observed.kind !in requirements.kinds || !observed.confirmedCapabilities.containsAll(requirements.capabilities))
            return denied("среда не подтверждает обязательные свойства")
        return Outcome.success(EnvironmentProof(target, requirements.copy(kinds = requirements.kinds.toSet(), capabilities = requirements.capabilities.toSet()),
            observed.instance, observed.generation, observed.bindingRevision, observed.rulesRevision, observed.kind))
    }

    private fun denied(message: String): Outcome.Failure = Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, message)
}

/**
 * Источник — только локальный снимок сведений, полученных заранее.
 * Строгий профиль пока не подключён к настройкам: другие пути исполнения ещё не защищены.
 */
internal class CliEnvironmentAdmission(
    private val requirements: () -> EnvironmentRequirements = { EnvironmentRequirements.Legacy },
    private val observation: (ExecutionTargetId) -> EnvironmentObservation? = { null },
    private val now: () -> Timestamp = { Timestamp(0) },
    private val workspace: (com.dpsmpx.dpai.core.ids.WorktreeId) -> WorkspaceObservation? = { null },
) {
    internal fun workspaceBinding(proof: EnvironmentProof?, repository: com.dpsmpx.dpai.git.Repository?,
                                  remote: Boolean, tree: com.dpsmpx.dpai.git.Worktree?,
                                  owner: com.dpsmpx.dpai.core.ids.SessionId?): Outcome<CliWorkspaceBinding?> {
        if (proof == null) return Outcome.success(null)
        if (remote || repository == null || tree == null || repository.target != proof.target ||
            tree.repository != repository.id || tree.removed || tree.owner != owner)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "строгому маршруту нужно подтверждённое дерево в той же среде")
        val facts = workspace(tree.id)
        return CliWorkspaceBinding.bind(proof, tree, facts, workspace, now)
    }

    fun check(target: ExecutionTargetId): Outcome<EnvironmentProof?> {
        val required = requirements()
        if (required == EnvironmentRequirements.Legacy) return Outcome.success(null)
        return EnvironmentAdmission.evaluate(required, target, observation(target), now())
    }

    fun recheck(target: ExecutionTargetId, proof: EnvironmentProof?): Outcome<Unit> = when (val current = check(target)) {
        is Outcome.Failure -> current
        is Outcome.Success -> if (current.value == proof) Outcome.success(Unit)
            else Outcome.failure(DiagCode.STATE_CONFLICT, "привязка среды изменилась после допуска")
    }
}

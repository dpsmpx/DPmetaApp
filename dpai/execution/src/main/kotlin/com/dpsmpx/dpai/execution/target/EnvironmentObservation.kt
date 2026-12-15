package com.dpsmpx.dpai.execution.target

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.ids.ExecutionTargetId

/** Тип среды не выводится из способа подключения (например, SSH сам по себе не означает VM). */
enum class EnvironmentKind { HOST, PROOT, CONTAINER, VM }

/** Снимок подтверждённых свойств; не содержит ключей, аккаунтов или вывода команд. */
data class EnvironmentObservation(
    val target: ExecutionTargetId,
    val instance: String,
    val generation: String,
    val bindingRevision: String,
    val rulesRevision: String,
    val kind: EnvironmentKind,
    val confirmedCapabilities: Set<String>,
    val trustedHost: Boolean,
    val observedAt: Timestamp,
    val expiresAt: Timestamp,
)

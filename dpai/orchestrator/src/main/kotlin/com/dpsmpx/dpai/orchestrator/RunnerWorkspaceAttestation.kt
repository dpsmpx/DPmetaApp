package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome

/**
 * Граница доверия: источник принадлежит управляющей стороне, не агенту,
 * CLI-запросу или гостевой среде. Ошибка источника не считается Legacy.
 */
internal fun interface RunnerAttestationSource {
    fun read(session: SessionId, target: ExecutionTargetId, location: String): Outcome<RunnerWorkspaceAttestation?>
}

/** Подтверждение точного маршрута, ограниченное по времени и сессии. */
internal data class RunnerWorkspaceAttestation(
    val session: SessionId,
    val target: ExecutionTargetId,
    val location: String,
    val workDir: String,
    val fingerprint: String,
    val observedAt: Timestamp,
    val expiresAt: Timestamp,
)

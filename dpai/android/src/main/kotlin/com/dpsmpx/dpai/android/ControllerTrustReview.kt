package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.RunnerControllerTrust

/** Снимок ровно тех байтов, которые прошли проверку и показаны оператору. */
internal class ControllerTrustReview private constructor(
    private val trust: RunnerControllerTrust,
    private val bytes: ByteArray,
) {
    val endpoint: String get() = trust.controllerEndpoint
    val fingerprint: String get() = trust.publicKeyFingerprint
    val tlsServerFingerprint: String? get() = trust.tlsServerFingerprint
    val tlsClientFingerprint: String? get() = trust.tlsClientFingerprint

    fun save(
        vault: ControllerTrustVault, target: ExecutionTargetId, location: String, independentDigest: String,
    ): Outcome<Unit> = vault.storeVerified(target, location, bytes, independentDigest.trim().lowercase())

    companion object {
        const val MAX_CHARS = 4096
        private const val MAX_BYTES = 4096

        fun prepare(target: ExecutionTargetId, location: String, bytes: ByteArray): Outcome<ControllerTrustReview> {
            if (bytes.size !in 1..MAX_BYTES) {
                return Outcome.failure(DiagCode.VALUE_INVALID, "документ доверия должен занимать не больше 4 КиБ")
            }
            val snapshot = bytes.copyOf()
            return when (val parsed = RunnerControllerTrust.parse(snapshot)) {
                is Outcome.Failure -> parsed
                is Outcome.Success -> if (parsed.value.matchesRoute(target, location)) {
                    Outcome.success(ControllerTrustReview(parsed.value, snapshot))
                } else {
                    Outcome.failure(DiagCode.STATE_CONFLICT, "документ доверия предназначен для другого маршрута CLI")
                }
            }
        }
    }
}

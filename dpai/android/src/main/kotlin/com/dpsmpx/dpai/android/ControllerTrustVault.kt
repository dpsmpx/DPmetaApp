package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.RunnerControllerTrust
import com.dpsmpx.dpai.storage.vfs.NioVfs
import java.nio.file.Path
import javax.crypto.SecretKey

/** Хранилище только для доверенного контура приложения, вне его импорта и файлов гостя. */
internal class ControllerTrustVault(
    noBackupRoot: Path,
    private val key: (create: Boolean) -> SecretKey?,
) {
    private val vfs = NioVfs(noBackupRoot)

    /** Нет файла, ключа или совпадения маршрута — отказ, а не Legacy. */
    @Synchronized
    fun load(target: ExecutionTargetId, location: String): Outcome<RunnerControllerTrust> {
        val name = name(target)
        val sealed = try {
            vfs.readRegularBounded(name, MAX_SEALED)
        } catch (_: Exception) {
            return corrupt()
        } ?: return Outcome.failure(DiagCode.ENTITY_NOT_FOUND, "документ доверия контроллеру CLI не установлен")
        val bytes = try {
            if (KeyEnvelope.isLegacy(sealed)) return corrupt()
            KeyEnvelope.open(key(false) ?: return corrupt(), ALIAS, name, sealed)
        } catch (_: Exception) {
            return corrupt()
        }
        return try {
            val trust = RunnerControllerTrust.parse(bytes).valueOrNull() ?: return corrupt()
            if (!trust.matchesRoute(target, location)) return routeMismatch()
            Outcome.success(trust)
        } finally {
            bytes.fill(0)
        }
    }

    /** Вызывающий заранее проверяет происхождение и получает подтверждение точного содержимого. */
    @Synchronized
    fun storeVerified(
        target: ExecutionTargetId,
        location: String,
        document: ByteArray,
        confirmedDigest: String,
    ): Outcome<Unit> {
        if (document.size !in 1..MAX_DOCUMENT) return invalid()
        val bytes = document.copyOf()
        return try {
            if (Hashing.sha256(bytes).hex != confirmedDigest) return invalid()
            val trust = RunnerControllerTrust.parse(bytes).valueOrNull() ?: return invalid()
            if (!trust.matchesRoute(target, location)) return routeMismatch()
            val name = name(target)
            val sealed = KeyEnvelope.seal(key(true) ?: return ioFailure(), ALIAS, name, bytes)
            vfs.replaceDurably(name, sealed)
            Outcome.success(Unit)
        } catch (_: Exception) {
            ioFailure()
        } finally {
            bytes.fill(0)
        }
    }

    private fun name(target: ExecutionTargetId) = "cli-controller-trust-${target.value}.sealed"
    private fun invalid() = Outcome.failure(DiagCode.VALUE_INVALID, "документ доверия CLI не совпал с подтверждённым")
    private fun routeMismatch() = Outcome.failure(DiagCode.STATE_CONFLICT, "документ доверия CLI закреплён за другим маршрутом")
    private fun corrupt() = Outcome.failure(DiagCode.STORAGE_CORRUPTED, "целостность документа доверия CLI не подтверждена")
    private fun ioFailure() = Outcome.failure(DiagCode.STORAGE_IO_FAILED, "хранилище доверия контроллеру CLI недоступно")

    companion object {
        const val ALIAS = "dpai-cli-controller-trust-v1"
        private const val MAX_DOCUMENT = 4096
        private const val MAX_SEALED = MAX_DOCUMENT + 128
    }
}

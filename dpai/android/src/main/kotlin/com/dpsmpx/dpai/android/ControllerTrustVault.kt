package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.orchestrator.RunnerControllerTrust
import com.dpsmpx.dpai.storage.vfs.NioVfs
import java.nio.file.Path
import javax.crypto.SecretKey

/** Снимок для системного диалога. Сохранять результат можно только при том же документе и маршруте. */
internal data class ControllerTlsSelection(
    val trust: RunnerControllerTrust,
    val documentRevision: String,
    val alias: String?,
) {
    override fun toString() = "ControllerTlsSelection"
}

/** Хранилище только для доверенного контура приложения, вне его импорта и файлов гостя. */
internal class ControllerTrustVault(
    noBackupRoot: Path,
    private val key: (create: Boolean) -> SecretKey?,
) {
    private val vfs = NioVfs(noBackupRoot)

    /** Нет файла, ключа или совпадения маршрута — отказ, а не Legacy. */
    @Synchronized
    fun load(target: ExecutionTargetId, location: String): Outcome<RunnerControllerTrust> =
        readDocument(target, location).map { it.trust }

    private data class VerifiedDocument(val trust: RunnerControllerTrust, val revision: String)

    private fun readDocument(target: ExecutionTargetId, location: String): Outcome<VerifiedDocument> {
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
            Outcome.success(VerifiedDocument(trust, Hashing.sha256(sealed).hex))
        } finally {
            bytes.fill(0)
        }
    }

    @Synchronized
    fun loadTlsSelection(target: ExecutionTargetId, location: String): Outcome<ControllerTlsSelection> =
        readDocument(target, location).then { checked ->
            if (checked.trust.tlsClientFingerprint == null) return@then noClientCertificate()
            selectedAlias(target, checked.revision).map { ControllerTlsSelection(checked.trust, checked.revision, it) }
        }

    @Synchronized
    fun saveTlsSelection(
        target: ExecutionTargetId, location: String, expected: ControllerTlsSelection, alias: String?,
    ): Outcome<Unit> =
        readDocument(target, location).then { checked ->
            if (checked.revision != expected.documentRevision || !expected.trust.matchesRoute(target, location))
                return@then selectionChanged()
            if (checked.trust.tlsClientFingerprint == null) return@then noClientCertificate()
            if (alias != null && !validAlias(alias)) return@then invalid()
            val current = selectedAlias(target, checked.revision)
            if (current is Outcome.Failure) return@then current
            if (expected.alias != current.valueOrNull()) return@then selectionChanged()
            val name = selectionName(target)
            val bytes = ("${checked.revision}\n" + alias.orEmpty()).toByteArray(Charsets.UTF_8)
            try {
                val sealed = KeyEnvelope.seal(key(false) ?: return@then ioFailure(), ALIAS, name, bytes)
                vfs.replaceDurably(name, sealed)
                Outcome.success(Unit)
            } catch (_: Exception) {
                ioFailure()
            } finally {
                bytes.fill(0)
            }
        }

    private fun selectedAlias(target: ExecutionTargetId, digest: String): Outcome<String?> {
        val name = selectionName(target)
        val bytes = try {
            val sealed = vfs.readRegularBounded(name, MAX_SELECTION + 128) ?: return Outcome.success(null)
            if (KeyEnvelope.isLegacy(sealed)) return corrupt()
            KeyEnvelope.open(key(false) ?: return corrupt(), ALIAS, name, sealed)
        } catch (_: Exception) {
            return corrupt()
        }
        try {
            val text = bytes.toString(Charsets.UTF_8)
            if (bytes.size > MAX_SELECTION || !text.toByteArray(Charsets.UTF_8).contentEquals(bytes) ||
                text.getOrNull(64) != '\n') return corrupt()
            if (text.take(64) != digest) return Outcome.success(null)
            val alias = text.substring(65)
            if (alias.isNotEmpty() && !validAlias(alias)) return corrupt()
            return Outcome.success(alias.ifEmpty { null })
        } finally {
            bytes.fill(0)
        }
    }

    private fun validAlias(alias: String) =
        alias.isNotBlank() && alias.none(Char::isISOControl) && alias.toByteArray(Charsets.UTF_8).size <= MAX_ALIAS_BYTES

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
            // Повторное утверждение документа тоже требует нового выбора сертификата.
            vfs.delete(selectionName(target))
            vfs.replaceDurably(name, sealed)
            Outcome.success(Unit)
        } catch (_: Exception) {
            ioFailure()
        } finally {
            bytes.fill(0)
        }
    }

    private fun name(target: ExecutionTargetId) = "cli-controller-trust-${target.value}.sealed"
    private fun selectionName(target: ExecutionTargetId) = "cli-controller-tls-${target.value}.sealed"
    private fun selectionChanged() =
        Outcome.failure(DiagCode.STATE_CONFLICT, "настройки сертификата изменились; откройте их заново")
    private fun noClientCertificate() =
        Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "для выбора сертификата подтвердите документ доверия v2")

    private fun invalid() = Outcome.failure(DiagCode.VALUE_INVALID, "документ доверия CLI не совпал с подтверждённым")
    private fun routeMismatch() = Outcome.failure(DiagCode.STATE_CONFLICT, "документ доверия CLI закреплён за другим маршрутом")
    private fun corrupt() = Outcome.failure(DiagCode.STORAGE_CORRUPTED, "целостность документа доверия CLI не подтверждена")
    private fun ioFailure() = Outcome.failure(DiagCode.STORAGE_IO_FAILED, "хранилище доверия контроллеру CLI недоступно")

    companion object {
        const val ALIAS = "dpai-cli-controller-trust-v1"
        private const val MAX_ALIAS_BYTES = 512
        private const val MAX_SELECTION = 65 + MAX_ALIAS_BYTES
        private const val MAX_DOCUMENT = 4096
        private const val MAX_SEALED = MAX_DOCUMENT + 128
    }
}

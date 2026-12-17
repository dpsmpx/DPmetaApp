package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.execution.target.EnvironmentObservation
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.git.Worktree
import java.security.GeneralSecurityException
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECKey
import java.util.Base64

internal const val MAX_CONTROLLER_REQUEST_BYTES = 2048

/** Только доверенная запись хоста, полученная после проверки допуска вызывающего. */
internal data class HostRunnerSnapshot(
    val session: SessionId,
    val location: String,
    val requirements: EnvironmentRequirements.Required,
    val environment: EnvironmentObservation,
    val workspace: WorkspaceObservation,
    val repository: Repository,
    val tree: Worktree,
    val remote: Boolean,
)

/**
 * Ядро контроллера без HTTP-сервера и без доступа к гостю.
 * Вызывающий HTTP-слой передаёт идентичность уже аутентифицированного клиента
 * вне JSON. Источник сверяет её с правом читать указанную сессию и отвечает
 * только актуальным снимком хоста; данные гостя для снимка непригодны.
 */
internal class HostRunnerAttestation(
    private val signingKey: PrivateKey,
    private val clock: Clock,
    private val authorizedSnapshot: (peerId: String, challenge: ControllerChallenge) -> HostRunnerSnapshot?,
) {
    fun answer(peerId: String?, payload: ByteArray): Outcome<ByteArray> {
        if (peerId.isNullOrBlank()) return denied()
        val request = parse(payload) ?: return Outcome.failure(DiagCode.VALUE_INVALID, "неверный запрос подтверждения CLI")
        val facts = try {
            authorizedSnapshot(peerId, request)
        } catch (_: Exception) {
            return denied()
        } ?: return denied()
        if (facts.session != request.session || facts.location != request.location || facts.remote ||
            facts.tree.removed || facts.tree.owner != request.session ||
            !facts.tree.path.startsWith('/') || facts.tree.path.length > 4096 ||
            facts.tree.path.any(Char::isISOControl)) return denied()
        val now = clock.now()
        val admission = CliEnvironmentAdmission({ facts.requirements }, { facts.environment }, { now }, { facts.workspace })
        val environment = admission.check(request.target).valueOrNull() ?: return denied()
        val binding = admission.workspaceBinding(environment, facts.repository, remote = false,
            tree = facts.tree, owner = request.session).valueOrNull() ?: return denied()
        if (binding.recheck(facts.tree, request.session, facts.tree.path) is Outcome.Failure) return denied()
        val deadline = try {
            Timestamp(Math.addExact(now.epochMillis, 30_000))
        } catch (_: ArithmeticException) {
            return denied()
        }
        val expires = minOf(deadline, facts.environment.expiresAt, facts.workspace.expiresAt)
        val proof = RunnerWorkspaceAttestation(
            request.session, request.target, request.location, facts.tree.path, binding.fingerprint, now, expires,
        )
        val reply = SignedControllerAttestation(proof, request.nonce, byteArrayOf())
        val signature = sign(reply.signingBytes()) ?: return Outcome.failure(
            DiagCode.OPERATION_NOT_ALLOWED, "контроллер не может подписать подтверждение CLI",
        )
        val finished = clock.now()
        if (finished < now || finished >= expires) return denied()
        return Outcome.success(reply.copy(signature = signature).wireBytes())
    }

    private fun sign(bytes: ByteArray): ByteArray? = try {
        val ec = signingKey as? ECKey
        if (ec == null || !isControllerP256Key(ec)) null else Signature.getInstance("SHA256withECDSA").run {
            initSign(signingKey)
            update(bytes)
            sign()
        }
    } catch (_: GeneralSecurityException) {
        null
    }

    private fun parse(payload: ByteArray): ControllerChallenge? {
        if (payload.size !in 1..MAX_CONTROLLER_REQUEST_BYTES) return null
        val text = payload.toString(Charsets.UTF_8)
        if (!text.toByteArray(Charsets.UTF_8).contentEquals(payload)) return null
        val json = (parser.parse(text).valueOrNull() as? JsonObject) ?: return null
        fun field(key: String) = (json[key] as? JsonString)?.value
        if (json.fields.keys != fields || field("schema") != CONTROLLER_CHALLENGE_SCHEMA) return null
        val session = IdKinds.SESSION.parse(field("session") ?: return null).valueOrNull() ?: return null
        val target = IdKinds.TARGET.parse(field("target") ?: return null).valueOrNull() ?: return null
        val location = field("location")?.takeIf(hash::matches) ?: return null
        val nonce = field("nonce")?.takeIf { it.length == 43 } ?: return null
        val bytes = try {
            Base64.getUrlDecoder().decode(nonce)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.size != 32 || Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) != nonce) return null
        return ControllerChallenge(session, target, location, nonce)
    }

    private fun denied() = Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "контроллер не подтвердил допуск к маршруту CLI")

    private companion object {
        val hash = Regex("[0-9a-f]{64}")
        val parser = JsonParser(JsonParser.Limits(maxChars = MAX_CONTROLLER_REQUEST_BYTES, maxDepth = 1))
        val fields = setOf("schema", "session", "target", "location", "nonce")
    }
}

package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.execution.agent.AgentClient
import com.dpsmpx.dpai.execution.claude.ClaudeRunner
import java.util.Base64

/**
 * Одна подтверждённая конфигурация на точный маршрут. Документ должен
 * поступить из доверенного контура приложения, не из проекта или гостя.
 * Сам разбор не доказывает происхождение документа.
 */
class RunnerControllerTrust private constructor(
    private val target: ExecutionTargetId,
    private val location: String,
    private val config: RunnerControllerConfig,
    val controllerEndpoint: String,
    val publicKeyFingerprint: String,
    private val tls: ControllerTlsPins?,
) {
    val tlsServerFingerprint: String? get() = tls?.serverLeaf
    val tlsClientFingerprint: String? get() = tls?.clientLeaf

    fun matchesRoute(target: ExecutionTargetId, location: String): Boolean =
        target == this.target && location == this.location

    /**
     * Для строгого маршрута. Ошибка привязки — отказ; нельзя повторять
     * запуск через старый конструктор AdmittedRunner без свидетельства.
     */
    fun bind(
        delegate: ClaudeRunner,
        agent: AgentClient,
        target: ExecutionTargetId,
        location: String,
        admission: AiAdmission,
        clock: Clock,
        clientIdentity: RunnerControllerClientIdentity? = null,
    ): Outcome<AdmittedRunner> {
        if (!matchesRoute(target, location)) {
            return Outcome.failure(DiagCode.STATE_CONFLICT, "конфигурация контроллера закреплена за другим маршрутом CLI")
        }
        val pins = tls ?: return if (clientIdentity == null) {
            Outcome.success(AdmittedRunner(delegate, agent, target, admission, location, config.source(clock), clock))
        } else {
            Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "документ доверия не закрепляет клиентский сертификат TLS")
        }
        return when (val factory = pins.socketFactory(clientIdentity)) {
            is Outcome.Failure -> factory
            is Outcome.Success -> Outcome.success(
                AdmittedRunner(delegate, agent, target, admission, location, config.source(clock, factory.value), clock),
            )
        }
    }

    companion object {
        private const val MAX_BYTES = 4096
        private const val SCHEMA_V1 = "dpai.runner-controller-trust.v1"
        private const val SCHEMA_V2 = "dpai.runner-controller-trust.v2"
        private val parser = JsonParser(JsonParser.Limits(maxChars = MAX_BYTES, maxDepth = 1))
        private val fields = setOf("schema", "target", "location", "endpoint", "publicKeySpki")
        private val routeHash = Regex("[0-9a-f]{64}")

        /** Строгий UTF-8 JSON. Ошибка не цитирует адрес, ключ либо исходный документ. */
        fun parse(bytes: ByteArray): Outcome<RunnerControllerTrust> {
            if (bytes.size !in 1..MAX_BYTES) return invalid()
            val text = bytes.toString(Charsets.UTF_8)
            if (!text.toByteArray(Charsets.UTF_8).contentEquals(bytes)) return invalid()
            val json = (parser.parse(text).valueOrNull() as? JsonObject) ?: return invalid()
            fun field(name: String) = (json[name] as? JsonString)?.value
            val tls = when (field("schema")) {
                SCHEMA_V1 -> {
                    if (json.fields.keys != fields) return invalid()
                    null
                }
                SCHEMA_V2 -> {
                    if (json.fields.keys != fields + setOf("tlsServerCertSha256", "tlsClientCertSha256")) return invalid()
                    val server = field("tlsServerCertSha256")?.takeIf(routeHash::matches) ?: return invalid()
                    val client = field("tlsClientCertSha256")?.takeIf(routeHash::matches) ?: return invalid()
                    if (server == client) return invalid()
                    ControllerTlsPins(server, client)
                }
                else -> return invalid()
            }
            val target = IdKinds.TARGET.parse(field("target") ?: return invalid()).valueOrNull() ?: return invalid()
            val location = field("location")?.takeIf(routeHash::matches) ?: return invalid()
            val endpoint = field("endpoint") ?: return invalid()
            val encoded = field("publicKeySpki")?.takeIf { it.length in 1..683 } ?: return invalid()
            val key = try {
                Base64.getUrlDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                return invalid()
            }
            if (Base64.getUrlEncoder().withoutPadding().encodeToString(key) != encoded) return invalid()
            val config = RunnerControllerConfig.parse(endpoint, key).valueOrNull() ?: return invalid()
            return Outcome.success(RunnerControllerTrust(target, location, config, endpoint, Hashing.sha256(key).hex, tls))
        }

        private fun invalid(): Outcome.Failure =
            Outcome.failure(DiagCode.VALUE_INVALID, "недопустимый документ доверия контроллеру CLI")
    }
}

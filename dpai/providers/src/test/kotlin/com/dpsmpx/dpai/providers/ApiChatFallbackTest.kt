package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.AiAdmission
import com.dpsmpx.dpai.accounts.AiMode
import com.dpsmpx.dpai.accounts.AiModePolicy
import com.dpsmpx.dpai.accounts.AiModelRef
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.result.Outcome
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ApiChatFallbackTest {
    private val request = ChatRequest("m", listOf(ChatMessage(ChatRole.USER, "Проверь проект")))
    private val key = Secret(sampleKey("sk-ant-api03"))
    private val account = profile(ProviderKind.ANTHROPIC)

    private fun reject(status: Int, body: String, hook: (Int, Cancel) -> Unit = { _, _ -> }): Outcome.Failure {
        val transport = FakeTransport { FakeReply(status, body, hook = hook) }
        return assertIs<Outcome.Failure>(Providers.of(account, key, transport, AiAdmission()).chat(request, Cancel()) {})
    }

    @Test fun modelRefusalCanTransferButTransportAndGatewayFailuresCannot() {
        val overload = """{"error":{"type":"overloaded_error"}}"""
        val modelMissing = """{"error":{"code":"model_not_found"}}"""
        for (result in listOf(reject(429, "{}"), reject(529, "{}"), reject(503, overload), reject(404, modelMissing))) {
            assertTrue(ApiChatFallback.canRetry(result, outputStarted = false, toolsStarted = false))
        }
        for (result in listOf(reject(502, overload), reject(504, overload), reject(503, "{}"), reject(404, "{}"), reject(401, modelMissing),
            reject(429, "{}") { _, _ -> throw IOException("связь оборвалась") }, Outcome.failure(DiagCode.NETWORK_UNREACHABLE, "нет сети"))) {
            assertFalse(ApiChatFallback.canRetry(result, outputStarted = false, toolsStarted = false))
        }
    }

    @Test fun evenExplicitOverloadCannotReplayAStartedTurn() {
        val error = """{"type":"error","error":{"type":"overloaded_error"}}"""
        val result = reject(200, sse("error" to error))
        assertTrue(ApiChatFallback.canRetry(result, outputStarted = false, toolsStarted = false))
        assertFalse(ApiChatFallback.canRetry(result, outputStarted = true, toolsStarted = false))
        assertFalse(ApiChatFallback.canRetry(result, outputStarted = false, toolsStarted = true))
    }

    @Test fun handoverVisitsOnlyOtherPermittedModelsInExistingOrder() {
        val a = AiModelRef.api(account, "a")
        val b = AiModelRef.api(account, "b")
        val c = AiModelRef.api(account, "c")
        val policy = AiModePolicy(AiMode.MULTI_SEQUENTIAL, listOf(a, b, c))
        assertEquals(listOf(c, a), policy.apiHandoverCandidates(b))
        assertTrue(policy.apiHandoverCandidates(AiModelRef.api(account, "other")).isEmpty())
        assertTrue(AiModePolicy(AiMode.SINGLE, listOf(b)).apiHandoverCandidates(b).isEmpty())
    }

    @Test fun cancelledRequestNeverReachesTransport() {
        for (kind in ProviderKind.entries) {
            val p = profile(kind, baseUrl = if (kind == ProviderKind.OPENAI_COMPATIBLE) "https://api.openai.com/v1" else "")
            val transport = FakeTransport { error("отменённый запрос ушёл в сеть") }
            val provider = Providers.of(p, key, transport, AiAdmission())
            val cancel = Cancel().also { it.cancel() }
            val result = assertIs<Outcome.Failure>(provider.chat(request, cancel) {})
            assertEquals(DiagCode.CANCELLED_BY_USER, result.errors.single().code)
            assertFalse(ApiChatFallback.canRetry(result, outputStarted = false, toolsStarted = false))
            assertTrue(transport.calls.isEmpty())
        }
    }

    @Test fun everyApiCanRefuseAChangedRouteBeforeSending() {
        for (kind in ProviderKind.entries) {
            val p = profile(kind, baseUrl = if (kind == ProviderKind.OPENAI_COMPATIBLE) "https://api.openai.com/v1" else "")
            val transport = FakeTransport { error("уход в сеть после отзыва маршрута") }
            val req = request.copy(beforeSend = { Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "маршрут изменён") })
            assertIs<Outcome.Failure>(Providers.of(p, key, transport, AiAdmission()).chat(req, Cancel()) {})
            assertTrue(transport.calls.isEmpty())
        }
    }
}

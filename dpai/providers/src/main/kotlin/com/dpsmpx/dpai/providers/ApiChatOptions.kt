package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfiles
import com.dpsmpx.dpai.accounts.ApiPresets
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome

/** Параметры запроса API-чата. Изменение модели здесь не меняет профиль. */
class ApiChatOptions private constructor(val model: String, val effort: String?) {
    companion object {
        private val lowToHigh = listOf("low", "medium", "high")
        private val throughXHigh = lowToHigh + "xhigh"
        private val throughMax = throughXHigh + "max"
        private val fromNone = listOf("none") + throughXHigh
        private val fromMinimal = listOf("minimal") + lowToHigh
        private val gemini25ProBudgets = mapOf("low" to 1024, "medium" to 4096, "high" to 16_384)
        private val gemini25FlashBudgets = mapOf("none" to 0) + gemini25ProBudgets
        private val datedSnapshot = Regex("-20[0-9]{2}-[0-9]{2}-[0-9]{2}$")
        // Claude API IDs из https://platform.claude.com/docs/en/about-claude/models/overview
        private val imageModels = setOf("claude-fable-5-2", "claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5")

        fun supportsImage(profile: ApiProfile, model: String): Boolean =
            profile.kind == ProviderKind.ANTHROPIC && profile.baseUrl == ProviderKind.ANTHROPIC.fixedBaseUrl && model in imageModels

        internal fun imageFailure(profile: ApiProfile, request: ChatRequest): Outcome.Failure? = when {
            request.image == null -> null
            !supportsImage(profile, request.model) ->
                Outcome.failure(DiagCode.UNSUPPORTED, "выбранная модель не поддерживает отправку изображений")
            request.messages.lastOrNull()?.role != ChatRole.USER ->
                Outcome.failure(DiagCode.VALUE_INVALID, "изображение должно относиться к последнему сообщению человека")
            else -> null
        }

        fun efforts(profile: ApiProfile, model: String, outputLimit: Int? = profile.maxOutputTokens): List<String> = when (profile.kind) {
            ProviderKind.ANTHROPIC -> EFFORT_LEVELS
            ProviderKind.GEMINI -> geminiEfforts(model.removePrefix("models/"), outputLimit)
            ProviderKind.OPENAI_COMPATIBLE -> when (profile.host) {
                OpenAiCompatibleProvider.OPENAI_HOST -> openAiEfforts(model.replace(datedSnapshot, ""))
                ApiPresets.XAI_HOST -> grokEfforts(model)
                else -> emptyList()
            }
        }

        // Идентификаторы из таблиц провайдеров. Суффиксы preview, pro, chat и image
        // могут означать отдельный контракт, поэтому наследования по префиксу нет.
        private fun openAiEfforts(model: String): List<String> = when (model) {
            "gpt-5" -> fromMinimal
            "gpt-5.2", "gpt-5.4", "gpt-5.4-mini", "gpt-5.4-nano", "gpt-5.5" -> fromNone
            "gpt-5.6", "gpt-6-sol", "gpt-6-luna" -> listOf("none") + throughMax
            "gpt-6-astra", "gpt-6.1-sol" -> throughMax
            "gpt-6.2-astra", "gpt-6.2-sol" -> lowToHigh
            else -> emptyList()
        }

        private fun grokEfforts(model: String): List<String> = when (model) {
            "grok-4.7", "grok-4.7-latest", "grok-4.6", "grok-4.6-latest" -> throughXHigh
            "grok-4.5", "grok-4.5-latest", "grok-build-latest" -> lowToHigh
            "grok-4.3", "grok-4.3-latest" -> listOf("none", "low", "medium")
            else -> emptyList()
        }

        private fun geminiEfforts(model: String, outputLimit: Int?): List<String> = when (model) {
            "gemini-3-pro-preview" -> listOf("low", "high")
            "gemini-3.1-pro-preview", "gemini-3.8-flash", "gemini-4-carbon", "gemini-4-argon" -> lowToHigh
            "gemini-3-flash-preview", "gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gemini-3.6-flash" -> fromMinimal
            "gemini-4-neon", "gemini-4-hydrogen" -> throughXHigh
            // Ограничение ответа Gemini 2.5 включает токены рассуждения.
            else -> geminiThinkingBudgets(model).filterValues { outputLimit == null || it < outputLimit }.keys.toList()
        }

        private fun geminiThinkingBudgets(model: String): Map<String, Int> = when (model) {
            "gemini-2.5-pro" -> gemini25ProBudgets
            "gemini-2.5-flash", "gemini-2.5-flash-lite" -> gemini25FlashBudgets
            else -> emptyMap()
        }

        internal fun geminiThinkingBudget(model: String, effort: String): Int? =
            geminiThinkingBudgets(model)[effort]

        internal fun effortFailure(profile: ApiProfile, model: String, effort: String?, outputLimit: Int? = profile.maxOutputTokens): Outcome.Failure? =
            if (effort != null && effort !in efforts(profile, model, outputLimit)) {
                Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "модель не поддерживает выбранное усилие")
            } else {
                null
            }

        fun select(profile: ApiProfile, model: String?, effort: String?): Outcome<ApiChatOptions> {
            val selected = model ?: profile.model
            if (selected.isBlank() || !ApiProfiles.validModel(selected)) {
                return Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "выберите допустимую модель ответа")
            }
            effortFailure(profile, selected, effort)?.let { return it }
            return Outcome.success(ApiChatOptions(selected, effort))
        }
    }
}

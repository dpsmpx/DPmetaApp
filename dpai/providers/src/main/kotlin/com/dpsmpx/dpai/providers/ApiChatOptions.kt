package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.accounts.ApiProfiles
import com.dpsmpx.dpai.accounts.ProviderKind
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome

/** Параметры запроса API-чата. Изменение модели здесь не меняет профиль. */
class ApiChatOptions private constructor(val model: String, val effort: String?) {
    companion object {
        fun efforts(kind: ProviderKind): List<String> = when (kind) {
            ProviderKind.ANTHROPIC -> EFFORT_LEVELS
            ProviderKind.OPENAI_COMPATIBLE, ProviderKind.GEMINI -> emptyList()
        }

        fun select(profile: ApiProfile, model: String?, effort: String?): Outcome<ApiChatOptions> {
            val selected = model ?: profile.model
            if (selected.isBlank() || !ApiProfiles.validModel(selected)) {
                return Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "выберите допустимую модель ответа")
            }
            if (effort != null && effort !in efforts(profile.kind)) {
                return Outcome.failure(DiagCode.PROVIDER_REQUEST_REJECTED, "провайдер не поддерживает выбранное усилие")
            }
            return Outcome.success(ApiChatOptions(selected, effort))
        }
    }
}

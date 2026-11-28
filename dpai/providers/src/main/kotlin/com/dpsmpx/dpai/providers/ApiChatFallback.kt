package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome

/** Причины прежней автопередачи у предела и запасной модели при перегрузке (D-100, D-40). */
object ApiChatFallback {
    /** Даже подтверждённый отказ нельзя повторять после получения текста или передачи управления инструменту. */
    fun canRetry(failure: Outcome.Failure, outputStarted: Boolean, toolsStarted: Boolean): Boolean =
        !outputStarted && !toolsStarted && failure.errors.all { error ->
            error.code == DiagCode.PROVIDER_RATE_LIMITED ||
                (error.code in setOf(DiagCode.PROVIDER_UNAVAILABLE, DiagCode.PROVIDER_REQUEST_REJECTED) &&
                    error.causes.any { it.code == DiagCode.PROVIDER_MODEL_UNAVAILABLE })
        }
}

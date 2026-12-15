package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.providers.ChatEntry
import com.dpsmpx.dpai.providers.ChatReply
import com.dpsmpx.dpai.providers.ChatRole
import com.dpsmpx.dpai.providers.EntryStatus
import com.dpsmpx.dpai.providers.StopKind

/** Преобразование результата хода в историю; не записывает документ и не запускает следующий ход. */
internal object ApiChatTurnResult {
    fun reply(model: String, r: ChatReply): ChatEntry {
        val (status, note) = when (r.stop) {
            StopKind.END -> EntryStatus.OK to null
            StopKind.LENGTH -> EntryStatus.LENGTH to "оборван по пределу длины ответа"
            StopKind.REFUSAL -> EntryStatus.REFUSED to "модель отказалась отвечать (${r.stopReason})"
            StopKind.OTHER -> EntryStatus.OK to "остановка: ${r.stopReason}"
        }
        return ChatEntry(
            ChatRole.ASSISTANT, r.text, model, status, note,
            (r.usage.input as? Measure.Known)?.value, (r.usage.output as? Measure.Known)?.value,
        )
    }

    fun failure(model: String, text: String, result: Outcome.Failure, cancelled: Boolean): ChatEntry {
        val error = result.errors.firstOrNull() ?: result.diagnostics.first()
        return if (cancelled || error.code == DiagCode.CANCELLED_BY_USER) {
            ChatEntry(ChatRole.ASSISTANT, text, model, EntryStatus.CANCELLED, "прервано")
        } else {
            ChatEntry(ChatRole.ASSISTANT, text, model, EntryStatus.FAILED, "${Words.reason(error.code.name)}: ${error.message}")
        }
    }
}

package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.measure.ChatTokens

object ChatUsageText {
    /** Целые части в краткой записи. Суммирование делается до сокращения. */
    fun tokens(usage: ChatTokens): String {
        val n = usage.known ?: return "?"
        val value = when {
            n >= 1_000_000_000 -> "${n / 1_000_000_000}b"
            n >= 1_000_000 -> "${n / 1_000_000}m"
            n >= 1_000 -> "${n / 1_000}k"
            else -> n.toString()
        }
        return if (usage.incomplete) "≥$value" else value
    }
}

package com.dpsmpx.dpai.core.measure

/** Только решения в диалогах разрешений. Не содержат команд, ответов, идентификаторов или полномочий. */
data class ChatDecisions(val approved: Int, val declined: Int, val unanswered: Int) {
    init { require(approved >= 0 && declined >= 0 && unanswered >= 0) }
}

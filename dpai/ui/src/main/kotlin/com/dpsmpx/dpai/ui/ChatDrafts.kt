package com.dpsmpx.dpai.ui

import java.util.concurrent.ConcurrentHashMap

/** Прежние текстовые черновики Drafts, общие для оболочек; только память процесса, без ключей и диска. */
object ChatDrafts {
    private val values = ConcurrentHashMap<String, String>()
    fun get(key: String): String? = values[key]
    fun set(key: String, text: String?) { if (text.isNullOrEmpty()) values.remove(key) else values[key] = text }
    fun append(key: String, text: String) {
        values.merge(key, text) { current, returned -> if (current.isBlank()) returned else "$current\n\n$returned" }
    }
}

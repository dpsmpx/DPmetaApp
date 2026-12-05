package com.dpsmpx.dpai.contexts

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString

/** Живые ссылки — относительные пути и привязка места; не снимки, не разрешения. */
data class CliFileBinding(val revision: String, val paths: List<String>) {
    init {
        require(revision.matches(Regex("[0-9a-f]{64}")))
        require(paths.size in 1..MAX_PATHS && paths.distinct().size == paths.size && paths.all { ContextProfile.path(it) })
    }

    fun json(): JsonObject = JsonObject.of("revision" to JsonString(revision), "paths" to JsonArray(paths.map(::JsonString)))

    companion object {
        const val MAX_MESSAGE_PATHS = 16
        const val MAX_PATHS = 320

        fun read(f: JsonFields): CliFileBinding? {
            val revision = f.string("revision")
            val items = f.array("paths")?.items
            f.finish()
            if (revision == null || items == null) return null
            val paths = items.mapNotNull { (it as? JsonString)?.value }
            if (paths.size != items.size) {
                f.diagnostics.error(DiagCode.FIELD_TYPE, "неполная привязка файлов", f.path)
                return null
            }
            return try {
                CliFileBinding(revision, paths)
            } catch (_: IllegalArgumentException) {
                f.diagnostics.error(DiagCode.VALUE_INVALID, "неверная привязка файлов", f.path)
                null
            }
        }

        /** Объединение сообщений не должно смешивать деревья или профили. */
        fun merge(bindings: List<CliFileBinding>): Outcome<CliFileBinding?> {
            if (bindings.isEmpty()) return Outcome.success(null)
            val revision = bindings.first().revision
            if (bindings.any { it.revision != revision })
                return Outcome.failure(DiagCode.STATE_CONFLICT, "ссылки относятся к разным рабочим деревьям или профилям")
            val paths = bindings.flatMap { it.paths }.distinct()
            if (paths.size > MAX_PATHS)
                return Outcome.failure(DiagCode.VALUE_INVALID, "слишком много ссылок на файлы")
            return Outcome.success(CliFileBinding(revision, paths))
        }
    }
}

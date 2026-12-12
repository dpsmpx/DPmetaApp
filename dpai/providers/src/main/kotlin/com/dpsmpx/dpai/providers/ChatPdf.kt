package com.dpsmpx.dpai.providers

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import java.util.Base64

/** Снимок явно выбранного PDF. Число страниц измеряется на устройстве. */
class ChatPdf private constructor(val name: String, val pages: Int, val base64: String,
                                  val projectRevision: String? = null) {
    fun fromProject(revision: String) = ChatPdf(name, pages, base64, revision)

    companion object {
        const val MEDIA_TYPE = "application/pdf"
        const val MAX_BYTES = ApiChatOptions.MAX_BINARY_BYTES.toInt()
        const val MAX_PAGES = 16
        private const val MAX_BASE64 = 4 * ((MAX_BYTES + 2) / 3)
        private val signature = "%PDF-".toByteArray(Charsets.US_ASCII)

        fun hasHeader(bytes: ByteArray): Boolean =
            bytes.size > signature.size && signature.indices.all { bytes[it] == signature[it] }

        fun fromBytes(name: String, pages: Int, bytes: ByteArray): Outcome<ChatPdf> {
            if (name.isBlank() || name.length > 255 || name.any(Char::isISOControl) || pages < 1 || !hasHeader(bytes)) {
                return invalid()
            }
            if (bytes.size > MAX_BYTES || pages > MAX_PAGES) {
                return Outcome.failure(DiagCode.VALUE_INVALID,
                    "PDF должен занимать до ${MAX_BYTES / (1024 * 1024)} МиБ и содержать до $MAX_PAGES страниц")
            }
            return Outcome.success(ChatPdf(name, pages, Base64.getEncoder().encodeToString(bytes)))
        }

        fun fromBase64(name: String, pages: Int, data: String): Outcome<ChatPdf> {
            if (data.length > MAX_BASE64) return invalid()
            val bytes = try { Base64.getDecoder().decode(data) } catch (_: IllegalArgumentException) { return invalid() }
            return fromBytes(name, pages, bytes)
        }

        private fun invalid() = Outcome.failure(DiagCode.VALUE_INVALID, "выберите читаемый PDF")
    }
}

package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.chatui.ChatDocument
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatPdf

internal sealed interface ChatSnapshot {
    data class Text(val value: ChatFileAttachments.Entry) : ChatSnapshot
    data class Image(val value: ChatImage) : ChatSnapshot
    data class Pdf(val value: ChatPdf) : ChatSnapshot
}

/** Одинаковые проверки для SAF и дерева. Имя файла не определяет формат. */
internal class ChatSnapshotReader(
    private val imageTypes: Set<String>,
    private val allowPdf: Boolean,
    private val imageNotSupported: String,
    private val pdfNotSupported: String,
    private val image: (ChatDocument, String) -> Outcome<ChatImage>,
    private val pdf: suspend (ChatDocument) -> Outcome<ChatPdf>,
) {
    val supportsMedia = allowPdf || imageTypes.isNotEmpty()
    val maxBytes = when {
        allowPdf -> ChatPdf.MAX_BYTES.toLong()
        imageTypes.isNotEmpty() -> ChatImage.MAX_BYTES.toLong()
        else -> ChatAttachments.MAX_BYTES
    }

    suspend fun readProject(tree: FileTree, path: String, revision: String): Outcome<ChatSnapshot> =
        tree.read(path, maxBytes).then { decode(ChatDocument(path, it), null, revision) }

    suspend fun decode(file: ChatDocument, declared: String?, revision: String? = null): Outcome<ChatSnapshot> =
        ChatAttachments.attachmentMediaType(declared, file.bytes).then { type ->
            // Относительный путь нужен текстовому вложению. Для медиа достаточно имени файла.
            val media = if (revision == null) file else file.copy(name = FileNames.name(file.name))
            when {
                type == ChatPdf.MEDIA_TYPE -> if (!allowPdf) Outcome.failure(DiagCode.UNSUPPORTED, pdfNotSupported)
                    else pdf(media).map { ChatSnapshot.Pdf(if (revision == null) it else it.fromProject(revision)) }
                type != null -> if (type !in imageTypes) Outcome.failure(DiagCode.UNSUPPORTED, imageNotSupported)
                    else image(media, type).map { ChatSnapshot.Image(if (revision == null) it else it.fromProject(revision)) }
                else -> ChatAttachments.decode(file.bytes).map {
                    ChatSnapshot.Text(ChatFileAttachments.Entry(file.name, it, revision))
                }
            }
        }
}

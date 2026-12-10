package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.chatui.ChatDocument
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpai.files.FileTree
import com.dpsmpx.dpai.notifications.UserRequest
import com.dpsmpx.dpai.ui.ApiProjectFiles
import com.dpsmpx.dpai.ui.ContextTree

internal const val CLI_DEVICE_IMPORT_BYTES = 8L * 1024 * 1024

/** Уникальное имя из общего источника случайности; совпадение проверяет copyCliDeviceFile. */
internal fun cliDeviceImportFolder(random: RandomSource = RandomSource.secure()): String =
    "dpai-chat-import-" + Hashing.sha256(random.nextBytes(16)).hex

/** Вызывать под блокировкой рабочего дерева; каждый импорт получает новый каталог. */
internal fun copyCliDeviceFile(place: ChatProjectFiles, raw: FileTree, file: ChatDocument, folder: String,
                               existing: List<ChatFileAttachments.Entry>): Outcome<ChatFileAttachments.Entry> {
    if (file.bytes.size > CLI_DEVICE_IMPORT_BYTES || !FileNames.segmentValid(file.name) ||
        ApiProjectFiles.hidden(file.name) || !FileNames.segmentValid(folder) || !folder.startsWith("dpai-chat-import-")) {
        return Outcome.failure(DiagCode.VALUE_INVALID, "неподдерживаемое имя или размер файла импорта")
    }
    val path = FileNames.join(folder, file.name)
    if (place.profile.restricted || !place.profile.allowed(path) || !place.profile.canRead(path))
        return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "каталог импорта вне профиля контекста")
    if (existing.any { it.projectRevision != null && it.projectRevision != place.revision })
        return Outcome.failure(DiagCode.STATE_CONFLICT, "вложения относятся к другому рабочему дереву")
    val reference = cliFileReference(place, path, file.bytes.size.toLong())
    val checked = ChatAttachments.checkedMessage("", (existing + reference).map(ChatFileAttachments.Entry::part), UserRequest.MAX_TEXT)
    if (checked is Outcome.Failure) return checked
    val tree = ContextTree(raw, place.profile)
    return raw.list("").then { roots ->
        if (roots.any { it.name.equals(folder, ignoreCase = true) })
            return@then Outcome.failure(DiagCode.STATE_CONFLICT, "каталог импорта уже существует")
        tree.write(path, file.bytes).then { meta ->
            if (meta.size != file.bytes.size.toLong())
                Outcome.failure(DiagCode.STORAGE_IO_FAILED, "размер записанной копии не совпадает; проверьте дерево", path)
            else tree.read(path, file.bytes.size.toLong()).then { stored ->
                if (!stored.contentEquals(file.bytes))
                    Outcome.failure(DiagCode.STORAGE_IO_FAILED, "содержимое записанной копии не совпадает; проверьте дерево", path)
                else Outcome.success(reference)
            }
        }
    }
}

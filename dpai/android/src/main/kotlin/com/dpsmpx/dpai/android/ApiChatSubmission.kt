package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.accounts.ApiProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.providers.Cancel
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatPdf
import com.dpsmpx.dpai.providers.EntryStatus

/** Данные сообщения до отправки и прямая привязка приложенных файлов к проекту. */
internal data class ApiChatSubmission(
    val question: String,
    val text: String,
    val attachments: List<ChatFileAttachments.Entry>,
    val profile: ApiProfile,
    val project: ProjectId?,
    val model: String?,
    val effort: String?,
    val handoverRevision: String?,
    val image: ChatImage? = null,
    val pdf: ChatPdf? = null,
    val additionalImages: List<ChatImage> = emptyList(),
    val additionalPdfs: List<ChatPdf> = emptyList(),
) {
    val images: List<ChatImage> get() = listOfNotNull(image) + additionalImages
    val pdfs: List<ChatPdf> get() = listOfNotNull(pdf) + additionalPdfs

    val mediaRevisions: List<String> get() =
        images.mapNotNull(ChatImage::projectRevision) + pdfs.mapNotNull(ChatPdf::projectRevision)

    fun checkProjectAttachments(resolve: (ProjectId) -> Outcome<ChatProjectFiles>): Outcome<Unit> {
        val revisions = mediaRevisions + attachments.mapNotNull(ChatFileAttachments.Entry::projectRevision)
        if (revisions.isEmpty()) return Outcome.success(Unit)
        val id = project ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "проект вложений недоступен")
        val current = when (val result = resolve(id)) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.revision
        }
        if (revisions.any { it != current }) return Outcome.failure(DiagCode.STATE_CONFLICT,
            "проект, дерево или профиль чтения изменились. Выберите вложения проекта заново")
        return Outcome.success(Unit)
    }
}

/** Только живой ход даёт право продолжить автоматически. После восстановления ждём человека. */
internal data class ScheduledApiMessage(
    val submission: ApiChatSubmission,
    val after: Cancel?,
    val workspace: ChatProjectFiles?,
    val policyRevision: String?,
    val access: ApiChatAccess,
    val problem: String? = null,
) {
    fun follows(turn: Cancel, status: EntryStatus?): Boolean =
        after === turn && !turn.cancelled && (status == EntryStatus.OK || status == EntryStatus.LENGTH)
}

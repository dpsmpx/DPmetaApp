package com.dpsmpx.dpmeta.app.ui

import android.content.Context
import android.net.Uri
import com.dpsmpx.dpai.chatui.ChatArtifactDestination
import com.dpsmpx.dpai.chatui.ChatArtifactFile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.FileNames
import com.dpsmpx.dpmeta.app.screens.AskActions

/** Сохранение снимка из переписки в явно выбранную папку Android. */
internal data class AskArtifactFile(private val document: AskActions.AttachedDocument) : ChatArtifactFile {
    override val path: String get() = document.path
    override val label: String get() = document.source
    override val isImage: Boolean get() = false
    override val textPreview: String get() = document.text

    override fun save(context: Context, folder: Uri, cancelled: () -> Boolean): Outcome<Uri> =
        ChatArtifactDestination.write(context, folder, FileNames.name(path)) { out ->
            if (cancelled()) return@write Outcome.failure(DiagCode.CANCELLED_BY_USER, "Копирование отменено")
            val snapshot = document.text.toByteArray(Charsets.UTF_8)
            out.write(snapshot)
            if (cancelled()) Outcome.failure(DiagCode.CANCELLED_BY_USER, "Копирование отменено")
            else Outcome.success(snapshot.size.toLong())
        }
}

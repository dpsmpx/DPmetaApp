package com.dpsmpx.dpai.android

import android.content.Context
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.dpsmpx.dpai.chatui.ChatArtifactCard
import com.dpsmpx.dpai.chatui.ChatArtifactFile
import com.dpsmpx.dpai.ui.ChatArtifacts
import com.dpsmpx.dpai.ui.Rendered

@Composable
internal fun ChatArtifactCards(files: ChatArtifactFiles, rendered: Rendered) {
    val paths = remember(rendered) { ChatArtifacts.paths(rendered) }
    for (path in paths) ChatArtifactCard(ProjectArtifactFile(files, path)) { note ->
        DiagnosticText(note, style = MaterialTheme.typography.labelSmall)
    }
}

private data class ProjectArtifactFile(private val files: ChatArtifactFiles, override val path: String) : ChatArtifactFile {
    override fun preview(context: Context, maxSide: Int, cancelled: () -> Boolean) = files.image(context, path, maxSide, cancelled)
    override fun sourceFolder(context: Context) = files.localFolder(context, path)
    override fun save(context: Context, folder: Uri, cancelled: () -> Boolean) = files.save(context, path, folder, cancelled)
}

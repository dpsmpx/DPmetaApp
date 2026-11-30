package com.dpsmpx.dpai.chatui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
fun ChatAttachmentSource(onProject: () -> Unit, onDevice: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_attachment_source)) },
        text = { Text(stringResource(R.string.chat_attachment_text_only)) },
        confirmButton = { TextButton(onClick = onProject) { Text(stringResource(R.string.chat_attachment_project)) } },
        dismissButton = { TextButton(onClick = onDevice) { Text(stringResource(R.string.chat_attachment_device)) } },
    )
}

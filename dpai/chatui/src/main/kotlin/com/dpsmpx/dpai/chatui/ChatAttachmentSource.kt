package com.dpsmpx.dpai.chatui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
fun ChatAttachmentSource(onProject: (() -> Unit)?, onDevice: () -> Unit, onDismiss: () -> Unit,
                         onImage: (() -> Unit)? = null, onPdf: (() -> Unit)? = null,
                         onCopyDevice: (() -> Unit)? = null, onAgent: (() -> Unit)? = null) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_attachment_source)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.chat_attachment_text_only))
                onAgent?.let { TextButton(onClick = it) { Text(stringResource(R.string.chat_agent_book)) } }
                onImage?.let {
                    TextButton(onClick = it) { Text(stringResource(R.string.chat_attachment_image)) }
                    Text(stringResource(R.string.chat_attachment_image_hint))
                }
                onPdf?.let { TextButton(onClick = it) { Text(stringResource(R.string.chat_attachment_pdf)) } }
                onCopyDevice?.let {
                    TextButton(onClick = it) { Text(stringResource(R.string.chat_attachment_copy_device)) }
                    Text(stringResource(R.string.chat_attachment_copy_device_hint))
                }
            }
        },
        confirmButton = { onProject?.let { TextButton(onClick = it) { Text(stringResource(R.string.chat_attachment_project)) } } },
        dismissButton = { TextButton(onClick = onDevice) { Text(stringResource(R.string.chat_attachment_device)) } },
    )
}

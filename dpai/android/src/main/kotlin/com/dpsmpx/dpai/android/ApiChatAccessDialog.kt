package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal fun ApiChatAccess.label(): Int = when (this) {
    ApiChatAccess.TEXT -> R.string.chat_access_text
    ApiChatAccess.READ -> R.string.chat_access_read
    ApiChatAccess.EDIT -> R.string.chat_access_edit
    ApiChatAccess.CONFIRM -> R.string.chat_access_confirm
    ApiChatAccess.AUTOMATIC -> R.string.chat_access_automatic
    ApiChatAccess.FULL -> R.string.chat_access_full
}

private fun ApiChatAccess.description(): Int = when (this) {
    ApiChatAccess.TEXT -> R.string.chat_access_text_hint
    ApiChatAccess.READ -> R.string.chat_access_read_hint
    ApiChatAccess.EDIT -> R.string.chat_access_edit_hint
    ApiChatAccess.CONFIRM -> R.string.chat_access_confirm_hint
    ApiChatAccess.AUTOMATIC -> R.string.chat_access_automatic_hint
    ApiChatAccess.FULL -> R.string.chat_access_full_hint
}

@Composable
internal fun ApiChatAccessDialog(access: ApiChatAccess, project: String?, target: String?, canChange: Boolean,
                               canChoosePolicy: Boolean, canGrant: Boolean, onChooseProject: () -> Unit,
                               onChoose: (ApiChatAccess) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.chat_project_access)) },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                Text(listOfNotNull(project, target).joinToString(" · ").ifBlank { stringResource(R.string.chat_access_no_project) },
                    style = MaterialTheme.typography.titleSmall)
                TextButton(enabled = canChange, onClick = onChooseProject) { Text(stringResource(R.string.chat_access_choose_project)) }
                if (!canChoosePolicy) {
                    Text(stringResource(R.string.chat_access_text_hint), style = MaterialTheme.typography.bodySmall)
                } else Column(Modifier.selectableGroup()) {
                    for (mode in ApiChatAccess.entries) {
                        val enabled = canChange && (mode != ApiChatAccess.FULL || canGrant)
                        Row(Modifier.fillMaxWidth().selectable(selected = mode == access, enabled = enabled, role = Role.RadioButton,
                            onClick = { if (mode == access) onDismiss() else onChoose(mode) }).padding(vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(selected = mode == access, onClick = null, enabled = enabled)
                            Column {
                                Text(stringResource(mode.label()), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(mode.description()), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_access_close)) } },
    )
}

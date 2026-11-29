package com.dpsmpx.dpai.chatui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Ответ передаётся только по явному нажатию кнопки. */
@Composable
fun ChatPollCard(id: String, question: String, options: List<String>, maxFreeText: Int, answer: String?,
                busy: Boolean, onAnswer: ((Int?, String) -> Unit)?) {
    var choice by rememberSaveable(id) { mutableStateOf<Int?>(null) }
    var custom by rememberSaveable(id) { mutableStateOf("") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(question, style = MaterialTheme.typography.titleSmall)
        if (onAnswer == null || answer != null) {
            Text(answer?.let { stringResource(R.string.chat_poll_answered, it) } ?: stringResource(R.string.chat_poll_closed),
                style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Column(Modifier.selectableGroup()) {
            val choices = if (maxFreeText > 0) options + stringResource(R.string.chat_poll_other) else options
            choices.forEachIndexed { index, label ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = index == choice, enabled = !busy, role = Role.RadioButton,
                    onClick = { choice = index }).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RadioButton(selected = index == choice, onClick = null, enabled = !busy)
                    Text(label, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        val free = maxFreeText > 0 && choice == options.size
        if (free) OutlinedTextField(custom, { custom = it.take(maxFreeText) }, Modifier.fillMaxWidth(), enabled = !busy,
            maxLines = 4, label = { Text(stringResource(R.string.chat_poll_other)) })
        TextButton(enabled = !busy && choice != null && (!free || custom.isNotBlank()),
            onClick = { onAnswer(if (free) null else choice, if (free) custom else "") }) {
            Text(stringResource(R.string.chat_poll_submit))
        }
    }
}

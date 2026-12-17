package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.ui.TargetEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Только локальный просмотр и сохранение. Подключение и строгий профиль здесь не включаются. */
@Composable
internal fun ControllerTrustDialog(controller: Controller, target: TargetEntry, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var selection by remember(target) { mutableStateOf<ControllerTlsSelection?>(null) }
    var selecting by remember(target) { mutableStateOf(false) }
    LaunchedEffect(controller, target) {
        selection = withContext(Dispatchers.IO) { controller.runnerTlsSelection(target).valueOrNull() }
    }
    var input by remember(target) { mutableStateOf("") }
    var digest by remember(target) { mutableStateOf("") }
    var review by remember(target) { mutableStateOf<ControllerTrustReview?>(null) }
    var problem by remember(target) { mutableStateOf<String?>(null) }
    var saving by remember(target) { mutableStateOf(false) }
    val shown = review
    val busy = selecting || saving
    val close: () -> Unit = { if (!busy) onClose() }

    fun saveSelection(current: ControllerTlsSelection, alias: String?) {
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    controller.saveRunnerTlsSelection(context, target, current, alias)
                }
                when (result) {
                    is Outcome.Failure -> problem = result.errors.first().message
                    is Outcome.Success -> selection = current.copy(alias = alias)
                }
            } finally {
                selecting = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = close,
        title = { Text("Доверие контроллеру CLI: ${target.label}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Сохранение не подключает контроллер и не включает строгий режим.")
                if (shown == null) {
                    selection?.let { current ->
                        Text(if (current.alias == null) "Клиентский сертификат не выбран" else "Выбор клиентского сертификата сохранён")
                        TextButton(enabled = !busy, onClick = {
                            selecting = true
                            problem = null
                            val started = chooseControllerCertificate(context, current) { alias ->
                                // Callback может прийти не на UI-потоке. После закрытия экрана scope отменён.
                                scope.launch {
                                    if (alias == null) selecting = false else saveSelection(current, alias)
                                }
                            }
                            if (started is Outcome.Failure) {
                                selecting = false
                                problem = started.errors.first().message
                            }
                        }) { Text("Выбрать сертификат Android") }
                        if (current.alias != null) {
                            TextButton(enabled = !busy, onClick = {
                                selecting = true
                                problem = null
                                saveSelection(current, null)
                            }) { Text("Сбросить выбор сертификата") }
                        }
                    }
                    OutlinedTextField(
                        input, {
                            if (it.length <= ControllerTrustReview.MAX_CHARS) {
                                input = it
                                problem = null
                            } else {
                                input = ""
                                problem = "Документ слишком длинный"
                            }
                        },
                        enabled = !busy, label = { Text("Документ доверия (JSON)") }, minLines = 3, maxLines = 5,
                    )
                } else {
                    Text("Адрес контроллера: ${shown.endpoint}")
                    Text("Отпечаток ключа SHA-256: ${shown.fingerprint}")
                    shown.tlsServerFingerprint?.let { Text("Сертификат HTTPS-сервера SHA-256: $it") }
                    shown.tlsClientFingerprint?.let { Text("Клиентский сертификат SHA-256: $it") }
                    Text("Введите SHA-256 всего документа (64 шестнадцатеричных знака), полученный от оператора отдельно от самого документа.")
                    OutlinedTextField(digest, { if (it.length <= 64) { digest = it; problem = null } },
                        enabled = !busy, label = { Text("Подтверждённый SHA-256 документа") }, singleLine = true)
                }
                problem?.let { DiagnosticText(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = {
            TextButton(onClick = close, enabled = !busy) { Text("Отмена") }
        },
        confirmButton = {
            if (shown == null) {
                TextButton(enabled = !busy && input.isNotBlank(), onClick = {
                    when (val result = ControllerTrustReview.prepare(target.id, target.runnerLocation(), input.toByteArray(Charsets.UTF_8))) {
                        is Outcome.Failure -> problem = result.errors.first().message
                        is Outcome.Success -> { review = result.value; input = ""; problem = null }
                    }
                }) { Text("Просмотреть") }
            } else {
                TextButton(enabled = !busy && digest.length == 64, onClick = {
                    if (saving) return@TextButton
                    saving = true
                    val confirmed = digest
                    scope.launch {
                        try {
                            when (val result = withContext(Dispatchers.IO) { controller.storeReviewedRunnerTrust(target, shown, confirmed) }) {
                                is Outcome.Failure -> problem = result.errors.first().message
                                is Outcome.Success -> onClose()
                            }
                        } finally {
                            saving = false
                        }
                    }
                }) { Text(if (saving) "Сохраняю…" else "Подтвердить и сохранить") }
            }
        },
    )
}

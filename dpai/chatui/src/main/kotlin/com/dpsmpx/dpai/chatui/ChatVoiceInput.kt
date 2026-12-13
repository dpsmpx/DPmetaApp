package com.dpsmpx.dpai.chatui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ChatVoiceInput(enabled: Boolean, onText: (String) -> Unit) {
    val context = LocalContext.current
    val transcript by rememberUpdatedState(onText)
    var open by remember { mutableStateOf(false) }
    var permissionRequest by remember { mutableStateOf<VoiceOptions?>(null) }
    val session = remember(context) { DictationSession(context) }
    val scope = rememberCoroutineScope()

    fun close() {
        open = false
        permissionRequest = null
        session.reset()
    }

    fun listen(options: VoiceOptions) = session.listen(scope, options) { phrase ->
        close()
        transcript(phrase)
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val requested = permissionRequest
        permissionRequest = null
        if (open && requested != null) {
            if (granted) listen(requested) else session.status = R.string.chat_voice_permission
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    DisposableEffect(session) { onDispose { session.reset() } }

    IconButton(enabled = enabled, onClick = { open = true }) {
        Icon(painterResource(R.drawable.chat_microphone), stringResource(R.string.chat_voice))
    }

    if (open) {
        var mode by remember { mutableStateOf(session.defaultMode()) }
        var language by remember { mutableStateOf(if (Locale.getDefault().language == "ru") VoiceLanguage.RUSSIAN else VoiceLanguage.ENGLISH) }
        val options = VoiceOptions(mode, language)
        val available = remember(context, mode) { session.isAvailable(mode) }
        val localReady = language in session.installedLanguages
        val idle = session.phase == VoicePhase.IDLE && permissionRequest == null
        LaunchedEffect(options) {
            if (mode == VoiceMode.LOCAL) session.refreshLocalModels()
            if (mode == VoiceMode.ANDROID_OFFLINE && available && Build.VERSION.SDK_INT >= 33) session.checkPack(options) else session.reset()
        }
        LaunchedEffect(session.phase) {
            when (session.phase) {
                VoicePhase.CHECKING -> { delay(3_000); session.end(0) }
                VoicePhase.LISTENING -> { delay(45_000); session.finish() }
                VoicePhase.FINISHING -> { delay(10_000); session.end(R.string.chat_voice_timeout) }
                else -> Unit
            }
        }
        AlertDialog(
            onDismissRequest = ::close,
            title = { Text(stringResource(R.string.chat_voice)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (choice in VoiceMode.entries) {
                            FilterChip(
                                selected = mode == choice,
                                onClick = {
                                    mode = choice
                                    session.prefer(choice)
                                },
                                label = { Text(stringResource(choice.label)) },
                                enabled = idle,
                            )
                        }
                    }
                    Text(stringResource(mode.hint))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(language == VoiceLanguage.RUSSIAN, { language = VoiceLanguage.RUSSIAN }, { Text("Русский") }, enabled = idle)
                        FilterChip(language == VoiceLanguage.ENGLISH, { language = VoiceLanguage.ENGLISH }, { Text("English") }, enabled = idle)
                    }
                    if (mode == VoiceMode.ANDROID_OFFLINE && available && Build.VERSION.SDK_INT >= 33 && session.pack == VoicePack.MISSING) {
                        TextButton(enabled = idle, onClick = { session.download(options) }) {
                            Text(stringResource(R.string.chat_voice_download))
                        }
                    }
                    if (mode == VoiceMode.LOCAL && available && idle) {
                        if (localReady) {
                            TextButton(onClick = { session.removeLocalModel(scope, language) }) { Text(stringResource(R.string.chat_voice_local_remove)) }
                        } else {
                            val sizeMiB = ((language.model.size + 1_048_575) / 1_048_576).toInt()
                            TextButton(onClick = { session.downloadLocalModel(scope, language) }) {
                                Text(stringResource(R.string.chat_voice_local_download, sizeMiB))
                            }
                        }
                    }
                    when {
                        !available -> Text(stringResource(mode.unavailable))
                        session.progress >= 0 -> Text(stringResource(R.string.chat_voice_progress, session.progress))
                        session.status != 0 -> Text(stringResource(session.status))
                    }
                }
            },
            confirmButton = {
                if (session.phase == VoicePhase.LISTENING) {
                    TextButton(onClick = session::finish) { Text(stringResource(R.string.chat_voice_finish)) }
                } else {
                    TextButton(enabled = idle && available && (mode != VoiceMode.LOCAL || localReady), onClick = {
                        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            listen(options)
                        } else {
                            permissionRequest = options
                            permission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    }) { Text(stringResource(R.string.chat_voice_start)) }
                }
            },
            dismissButton = { TextButton(onClick = ::close) { Text(stringResource(R.string.chat_voice_cancel)) } },
        )
    }
}

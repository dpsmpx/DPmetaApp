package com.dpsmpx.dpai.chatui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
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

private enum class VoiceMode(@param:StringRes val label: Int, @param:StringRes val hint: Int, @param:StringRes val unavailable: Int) {
    ANDROID_OFFLINE(R.string.chat_voice_offline, R.string.chat_voice_offline_hint, R.string.chat_voice_no_offline),
    LOCAL(R.string.chat_voice_local, R.string.chat_voice_local_hint, R.string.chat_voice_local_unavailable),
    SYSTEM(R.string.chat_voice_system, R.string.chat_voice_system_hint, R.string.chat_voice_unavailable),
}

private data class VoiceOptions(val mode: VoiceMode, val language: VoiceLanguage) {
    val offline: Boolean get() = mode == VoiceMode.ANDROID_OFFLINE

    fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.tag)
        .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
}

private enum class VoicePhase { IDLE, CHECKING, LISTENING, FINISHING, DOWNLOADING }
private enum class VoicePack { UNKNOWN, READY, MISSING, PENDING }

private fun matchesVoiceLanguage(requested: String, offered: String): Boolean {
    val want = Locale.forLanguageTag(requested)
    val have = Locale.forLanguageTag(offered.replace('_', '-'))
    return want.language == have.language && (have.country.isEmpty() || want.country == have.country)
}

private class DictationSession(private val context: Context) {
    var phase by mutableStateOf(VoicePhase.IDLE)
        private set
    @get:StringRes var status by mutableIntStateOf(0)
    var progress by mutableIntStateOf(-1)
        private set
    var pack by mutableStateOf(VoicePack.UNKNOWN)
        private set
    private var recognizer: SpeechRecognizer? = null
    private val knownPacks = context.getSharedPreferences("chat.voice.packs", Context.MODE_PRIVATE)
    private val models by lazy { VoiceModelStore(context.noBackupFilesDir.resolve("voice-models")) }
    var installedLanguages by mutableStateOf(emptySet<VoiceLanguage>())
        private set
    private var localJob: Job? = null
    private var localFinish: AtomicBoolean? = null

    fun refreshLocalModels() {
        installedLanguages = VoiceLanguage.entries.filter { models.installed(it.model) }.toSet()
    }

    fun defaultMode(): VoiceMode = if (isAvailable(VoiceMode.LOCAL) &&
        (knownPacks.getBoolean("preferLocal", false) || !isAvailable(VoiceMode.ANDROID_OFFLINE))
    ) VoiceMode.LOCAL else VoiceMode.ANDROID_OFFLINE

    fun prefer(mode: VoiceMode) {
        if (mode != VoiceMode.SYSTEM) knownPacks.edit { putBoolean("preferLocal", mode == VoiceMode.LOCAL) }
    }

    @RequiresApi(33)
    fun checkPack(options: VoiceOptions) {
        val language = options.language.tag
        val knownReady = knownPacks.getBoolean(language, false)
        pack = if (knownReady) VoicePack.READY else VoicePack.UNKNOWN
        launch(offline = true) { client ->
            phase = VoicePhase.CHECKING
            client.checkRecognitionSupport(options.intent(), context.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) {
                    if (recognizer !== client || phase != VoicePhase.CHECKING) return
                    pack = when {
                        support.installedOnDeviceLanguages.any { matchesVoiceLanguage(language, it) } -> VoicePack.READY
                        support.pendingOnDeviceLanguages.any { matchesVoiceLanguage(language, it) } -> VoicePack.PENDING
                        // Некоторые службы отдают один список поддерживаемых языков до и после установки.
                        knownReady -> VoicePack.READY
                        support.supportedOnDeviceLanguages.any { matchesVoiceLanguage(language, it) } -> VoicePack.MISSING
                        else -> VoicePack.UNKNOWN
                    }
                    end(if (pack == VoicePack.PENDING) R.string.chat_voice_download_scheduled else 0)
                }
                override fun onError(error: Int) {
                    if (recognizer === client && phase == VoicePhase.CHECKING) end(0)
                }
            })
        }
    }

    fun isAvailable(mode: VoiceMode): Boolean = try {
        when (mode) {
            VoiceMode.ANDROID_OFFLINE -> Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            VoiceMode.LOCAL -> Build.SUPPORTED_ABIS.any { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") }
            VoiceMode.SYSTEM -> SpeechRecognizer.isRecognitionAvailable(context)
        }
    } catch (_: RuntimeException) {
        false
    }

    private fun launch(offline: Boolean, action: (SpeechRecognizer) -> Unit) {
        reset()
        try {
            val client = if (offline) {
                if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                    end(R.string.chat_voice_no_offline)
                    return
                }
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else {
                if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                    end(R.string.chat_voice_unavailable)
                    return
                }
                SpeechRecognizer.createSpeechRecognizer(context)
            }
            recognizer = client
            action(client)
        } catch (_: RuntimeException) {
            end(R.string.chat_voice_unavailable)
        }
    }

    fun listen(scope: CoroutineScope, options: VoiceOptions, onText: (String) -> Unit) {
        if (options.mode == VoiceMode.LOCAL) listenLocal(scope, options.language, onText)
        else listenAndroid(options, onText)
    }

    private fun listenAndroid(options: VoiceOptions, onText: (String) -> Unit) = launch(options.offline) { client ->
        phase = VoicePhase.LISTENING
        status = R.string.chat_voice_starting
        client.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (recognizer === client && phase == VoicePhase.LISTENING) status = R.string.chat_voice_listening
            }
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                if (recognizer === client) awaitingResult()
            }
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onError(error: Int) {
                if (recognizer === client) {
                    if (options.offline && error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                        pack = VoicePack.MISSING
                        knownPacks.edit { remove(options.language.tag) }
                    }
                    end(errorMessage(error))
                }
            }
            override fun onResults(results: Bundle?) {
                if (recognizer !== client) return
                val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (options.offline && !phrase.isNullOrBlank()) installed(options.language.tag)
                end(if (phrase.isNullOrBlank()) R.string.chat_voice_no_match else 0)
                if (!phrase.isNullOrBlank()) onText(phrase)
            }
        })
        client.startListening(options.intent())
    }

    private fun listenLocal(scope: CoroutineScope, language: VoiceLanguage, onText: (String) -> Unit) {
        reset()
        phase = VoicePhase.LISTENING
        status = R.string.chat_voice_local_starting
        val finish = AtomicBoolean()
        localFinish = finish
        localOperation(scope, R.string.chat_voice_local_failed) {
            val phrase = models.use(language.model) { directory ->
                recognizeVoice(context, directory, finish) {
                    withContext(Dispatchers.Main.immediate) {
                        if (localFinish === finish && phase == VoicePhase.LISTENING) status = R.string.chat_voice_listening
                    }
                }
            }
            status = if (phrase.isBlank()) R.string.chat_voice_no_match else 0
            if (phrase.isNotBlank()) onText(phrase)
        }
    }

    fun downloadLocalModel(scope: CoroutineScope, language: VoiceLanguage) {
        reset()
        phase = VoicePhase.DOWNLOADING
        status = R.string.chat_voice_local_loading
        localOperation(scope, R.string.chat_voice_local_download_failed) {
            models.install(language.model) { percent ->
                withContext(Dispatchers.Main.immediate) {
                    progress = if (percent < 100) percent else -1
                    if (percent == 100) status = R.string.chat_voice_local_installing
                }
            }
            refreshLocalModels()
            status = R.string.chat_voice_local_ready
        }
    }

    fun removeLocalModel(scope: CoroutineScope, language: VoiceLanguage) {
        reset()
        phase = VoicePhase.DOWNLOADING
        localOperation(scope, R.string.chat_voice_local_remove_failed) {
            models.remove(language.model)
            refreshLocalModels()
        }
    }

    private fun localOperation(scope: CoroutineScope, @StringRes failure: Int, operation: suspend () -> Unit) {
        val work = scope.launch(start = CoroutineStart.LAZY) {
            var error = 0
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: InvalidVoiceModel) {
                error = R.string.chat_voice_local_invalid
            } catch (_: SecurityException) {
                error = if (failure == R.string.chat_voice_local_failed) R.string.chat_voice_permission else failure
            } catch (_: Exception) {
                error = failure
            } catch (_: LinkageError) {
                error = R.string.chat_voice_local_unavailable
            } finally {
                if (localJob === coroutineContext.job) {
                    localJob = null
                    end(if (error != 0) error else status)
                }
            }
        }
        localJob = work
        work.start()
    }

    private fun awaitingResult() {
        phase = VoicePhase.FINISHING
        status = R.string.chat_voice_recognizing
    }

    fun finish() {
        if (phase != VoicePhase.LISTENING) return
        awaitingResult()
        localFinish?.let { it.set(true); return }
        try {
            recognizer?.stopListening()
        } catch (_: RuntimeException) {
            end(R.string.chat_voice_failed)
        }
    }

    @RequiresApi(33)
    fun download(options: VoiceOptions) = launch(offline = true) { client ->
        if (Build.VERSION.SDK_INT >= 34) downloadWithProgress(client, options)
        else {
            client.triggerModelDownload(options.intent())
            pack = VoicePack.PENDING
            status = R.string.chat_voice_download_requested
        }
    }

    @RequiresApi(34)
    private fun downloadWithProgress(client: SpeechRecognizer, options: VoiceOptions) {
        phase = VoicePhase.DOWNLOADING
        status = R.string.chat_voice_downloading
        client.triggerModelDownload(options.intent(), context.mainExecutor, object : ModelDownloadListener {
            override fun onProgress(completedPercent: Int) {
                if (recognizer === client) progress = completedPercent.coerceIn(0, 100)
            }
            override fun onSuccess() {
                if (recognizer === client) {
                    installed(options.language.tag)
                    end(R.string.chat_voice_downloaded)
                }
            }
            override fun onScheduled() {
                if (recognizer === client) { pack = VoicePack.PENDING; end(R.string.chat_voice_download_scheduled) }
            }
            override fun onError(error: Int) {
                if (recognizer === client) end(errorMessage(error))
            }
        })
    }

    private fun installed(language: String) {
        pack = VoicePack.READY
        knownPacks.edit { putBoolean(language, true) }
    }

    fun end(@StringRes message: Int) {
        val previous = recognizer
        recognizer = null
        val work = localJob
        localJob = null
        localFinish = null
        work?.cancel()
        // destroy() detaches callbacks and cancels work retained by the recognition client.
        if (previous != null) runCatching { previous.destroy() }
        phase = VoicePhase.IDLE
        status = message
        progress = -1
    }

    fun reset() = end(0)
}

@StringRes
private fun errorMessage(error: Int): Int = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.chat_voice_no_match
    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> R.string.chat_voice_language_unsupported
    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> R.string.chat_voice_language_unavailable
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.chat_voice_permission
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> R.string.chat_voice_network_error
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> R.string.chat_voice_busy
    else -> R.string.chat_voice_failed
}

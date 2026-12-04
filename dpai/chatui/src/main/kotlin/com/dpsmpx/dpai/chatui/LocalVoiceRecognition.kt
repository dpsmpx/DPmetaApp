package com.dpsmpx.dpai.chatui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

private const val SAMPLE_RATE = 16_000
private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT

/** Вызывается на IO под блокировкой модели. PCM читается только в память текущего хода. */
internal suspend fun recognizeVoice(context: Context, modelDirectory: File, finish: AtomicBoolean, onListening: suspend () -> Unit): String {
    Model(modelDirectory.absolutePath).use { model ->
        Recognizer(model, SAMPLE_RATE.toFloat()).use { recognizer ->
            currentCoroutineContext().ensureActive()
            if (finish.get()) return ""
            val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
            if (minimum <= 0) throw IOException("Нет поддержки PCM 16 кГц")
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("Нет доступа к микрофону")
            }
            val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, CHANNEL, ENCODING, maxOf(minimum, 6_400))
            try {
                if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IOException("Микрофон не готов")
                currentCoroutineContext().ensureActive()
                recorder.startRecording()
                if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IOException("Запись не запустилась")
                onListening()
                val buffer = ShortArray(1_600)
                val phrases = mutableListOf<String>()
                while (!finish.get()) {
                    currentCoroutineContext().ensureActive()
                    val samples = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                    when {
                        samples < 0 -> throw IOException("Ошибка чтения микрофона: $samples")
                        samples == 0 -> delay(20)
                        recognizer.acceptWaveForm(buffer, samples) -> phrases += recognizedText(recognizer.result)
                    }
                }
                currentCoroutineContext().ensureActive()
                phrases += recognizedText(recognizer.finalResult)
                return phrases.filter(String::isNotBlank).joinToString(" ")
            } finally {
                try {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
                } finally {
                    recorder.release()
                }
            }
        }
    }
}

private fun recognizedText(json: String): String = JSONObject(json).optString("text").trim()

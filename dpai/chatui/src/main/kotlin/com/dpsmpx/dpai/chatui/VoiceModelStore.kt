package com.dpsmpx.dpai.chatui

import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.storage.vfs.Vfs
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class VoiceModel(val name: String, val size: Long, val sha256: String)

internal enum class VoiceLanguage(val tag: String, val model: VoiceModel) {
    RUSSIAN("ru-RU", VoiceModel("vosk-model-small-ru-0.22", 46_236_750, "961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4")),
    ENGLISH("en-US", VoiceModel("vosk-model-small-en-us-0.15", 41_205_931, "30f26242c4eb449f948e42cb302dd7a686cb29a3423a8367f99ff41780942498")),
}

internal class InvalidVoiceModel : IOException()

/** Постоянная копия появляется после проверки архива и распаковки во внутренней папке. */
internal class VoiceModelStore(private val directory: File, private val open: (VoiceModel) -> InputStream = ::openVoiceArchive) {
    private val storage = NioVfs(directory.toPath())
    fun installed(model: VoiceModel): Boolean = ready(directory.resolve(model.name))

    suspend fun install(model: VoiceModel, onProgress: suspend (Int) -> Unit): Unit = withContext(Dispatchers.IO) {
        access.withLock {
            if (installed(model)) return@withLock
            val stage = "${model.name}.partial"
            val working = directory.resolve(stage)
            clear(working)
            storage.mkdirs(stage)
            try {
                val zip = "$stage/model.zip"
                val extracted = "$stage/${model.name}"
                download(model, zip, onProgress)
                unzip(model, zip, stage)
                if (!ready(directory.resolve(extracted))) throw InvalidVoiceModel()
                ensureActive()
                clear(directory.resolve(model.name))
                storage.rename(extracted, model.name)
                storage.fsyncDir("")
            } finally {
                working.deleteRecursively()
            }
        }
    }

    suspend fun remove(model: VoiceModel) = withContext(Dispatchers.IO) {
        access.withLock {
            clear(directory.resolve(model.name))
            clear(directory.resolve("${model.name}.partial"))
        }
    }

    suspend fun <T> use(model: VoiceModel, block: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        access.withLock {
            val path = directory.resolve(model.name)
            if (!ready(path)) throw InvalidVoiceModel()
            block(path)
        }
    }

    private suspend fun download(model: VoiceModel, zip: String, onProgress: suspend (Int) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var progress = -1
        val size = DigestInputStream(open(model).buffered(), digest).use { input ->
            storage.openNew(zip).buffered().use { output ->
                copy(input, output, model.size, ByteArray(BUFFER_SIZE)) { bytes ->
                    val percent = (100 * bytes / model.size).toInt()
                    if (percent != progress) {
                        progress = percent
                        onProgress(percent)
                    }
                }
            }
        }
        if (size != model.size || digest.digest().toHexString() != model.sha256) throw InvalidVoiceModel()
    }

    private suspend fun unzip(model: VoiceModel, archive: String, stage: String) {
        val buffer = ByteArray(BUFFER_SIZE)
        var remaining = MAX_EXTRACTED_BYTES
        var entries = 0
        ZipInputStream(directory.resolve(archive).inputStream().buffered()).use { zip ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val entry = zip.nextEntry ?: break
                val name = entry.name.removeSuffix("/")
                if (++entries > 128 || !entry.name.startsWith("${model.name}/") || !Vfs.isSafeRelative(name)) throw InvalidVoiceModel()
                val path = "$stage/$name"
                if (entry.isDirectory) {
                    storage.mkdirs(path)
                } else {
                    storage.mkdirs(Vfs.parentOf(path))
                    remaining -= storage.openNew(path).buffered().use { output -> copy(zip, output, remaining, buffer) }
                }
                zip.closeEntry()
            }
        }
    }

    private suspend fun copy(input: InputStream, output: OutputStream, limit: Long, buffer: ByteArray, progress: suspend (Long) -> Unit = {}): Long {
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = input.read(buffer)
            if (count < 0) return total
            total += count
            if (total > limit) throw InvalidVoiceModel()
            output.write(buffer, 0, count)
            progress(total)
        }
    }

    private fun clear(path: File) {
        if (path.exists() && !path.deleteRecursively()) throw IOException("Не удалось удалить копию модели")
    }

    private fun ready(path: File): Boolean = required.all { item ->
        path.resolve(item).let { it.isFile && it.length() > 0 }
    }

    private companion object {
        val access = Mutex()
        const val BUFFER_SIZE = 64 * 1024
        const val MAX_EXTRACTED_BYTES = 110L * 1024 * 1024
        val required = listOf("am/final.mdl", "conf/mfcc.conf", "conf/model.conf", "graph/Gr.fst", "graph/HCLr.fst", "ivector/final.ie")
    }
}

private fun openVoiceArchive(model: VoiceModel): InputStream {
    val url = URI("https://alphacephei.com/vosk/models/${model.name}.zip").toURL()
    val http = (url.openConnection() as HttpsURLConnection).apply {
        connectTimeout = 12_000
        readTimeout = 12_000
        instanceFollowRedirects = false
    }
    try {
        if (http.responseCode != 200) throw IOException("Сервер модели вернул HTTP ${http.responseCode}")
        return object : FilterInputStream(http.inputStream) {
            override fun close() {
                try { super.close() } finally { http.disconnect() }
            }
        }
    } catch (error: IOException) {
        http.disconnect()
        throw error
    }
}

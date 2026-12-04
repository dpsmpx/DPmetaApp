package com.dpsmpx.dpai.chatui

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.future.future
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class VoiceModelStoreTest {
    @TempDir lateinit var root: File

    @Test
    fun verifiedModelSurvivesReopeningWithoutDownloadingAgain() = checkStorage {
        val archive = archive()
        val model = spec(archive)
        var requests = 0
        val store = VoiceModelStore(root) { requests++; archive.inputStream() }
        assertFalse(store.installed(model))
        val progress = mutableListOf<Int>()
        store.install(model) { progress += it }
        assertEquals(1, requests)
        assertEquals(100, progress.last())
        assertTrue(store.installed(model))
        val offline = VoiceModelStore(root) { error("Установленная модель читается без сети") }
        offline.install(model) {}
        assertEquals("voice", offline.use(model) { it.resolve("am/final.mdl").readText() })
        offline.remove(model)
        assertFalse(offline.installed(model))
        assertEquals(emptyList<String>(), root.list().orEmpty().toList())
    }

    @Test
    fun failedVerificationLeavesNoInstallationOrTemporaryFiles() = checkStorage {
        val archive = archive()
        val model = spec(archive)
        val damaged = archive.clone().apply { this[0] = 0 }
        val store = VoiceModelStore(root) { damaged.inputStream() }
        val failure = runCatching { store.install(model) {} }.exceptionOrNull()
        assertTrue(failure is InvalidVoiceModel)
        assertFalse(store.installed(model))
        assertEquals(emptyList<String>(), root.list().orEmpty().toList())
    }

    @Test
    fun archivePathsStayInsideTheModelDirectory() = checkStorage {
        val archive = archive(extraEntry = "model/../../outside")
        val model = spec(archive)
        val store = VoiceModelStore(root) { archive.inputStream() }
        val failure = runCatching { store.install(model) {} }.exceptionOrNull()
        assertTrue(failure is InvalidVoiceModel)
        assertEquals(emptyList<String>(), root.list().orEmpty().toList())
    }

    @Test
    fun cancelledInstallationCanBeRetried() = checkStorage {
        val archive = archive()
        val model = spec(archive)
        val store = VoiceModelStore(root) { archive.inputStream() }
        val paused = CompletableDeferred<Unit>()
        val download = launch {
            store.install(model) {
                paused.complete(Unit)
                awaitCancellation()
            }
        }
        paused.await()
        download.cancelAndJoin()
        assertTrue(download.isCancelled)
        assertFalse(store.installed(model))
        assertEquals(emptyList<String>(), root.list().orEmpty().toList())
        store.install(model) {}
        assertTrue(store.installed(model))
    }

    private fun checkStorage(block: suspend CoroutineScope.() -> Unit) {
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            scope.future(block = block).get(15, TimeUnit.SECONDS)
        } finally {
            scope.cancel()
        }
    }

    private fun spec(archive: ByteArray) = VoiceModel("model", archive.size.toLong(), MessageDigest.getInstance("SHA-256").digest(archive).toHexString())

    private fun archive(extraEntry: String? = null): ByteArray = ByteArrayOutputStream().also { bytes ->
        val files = listOf("am/final.mdl", "conf/mfcc.conf", "conf/model.conf", "graph/Gr.fst", "graph/HCLr.fst", "ivector/final.ie")
        ZipOutputStream(bytes).use { zip ->
            for (file in files.map { "model/$it" } + listOfNotNull(extraEntry)) {
                zip.putNextEntry(ZipEntry(file))
                zip.write("voice".toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()
}

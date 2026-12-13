package com.dpsmpx.dpai.storage

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonValue
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpai.storage.document.DocumentStore
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DocumentStoreTest {
    private val v1 = JsonObject.of("name" to json("первая"), "n" to json(1))
    private val v2 = JsonObject.of("name" to json("вторая"), "n" to json(2))

    @Test
    fun separateStoresShareTheSameTransactionLock() {
        val firstEntered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val secondEntered = java.util.concurrent.CountDownLatch(1)
        val writes = java.util.concurrent.atomic.AtomicInteger()
        val delegate = SimulatedVfs()
        val vfs = object : com.dpsmpx.dpai.storage.vfs.Vfs by delegate {
            override fun write(path: String, bytes: ByteArray) {
                if (path.endsWith(".tmp")) {
                    if (writes.incrementAndGet() == 1) {
                        firstEntered.countDown()
                        check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    } else secondEntered.countDown()
                }
                delegate.write(path, bytes)
            }
        }
        val a = DocumentStore(vfs, "data")
        val b = DocumentStore(vfs, "data")
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val one = executor.submit(java.util.concurrent.Callable { a.write("settings", v1) })
            assertTrue(firstEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val two = executor.submit(java.util.concurrent.Callable { b.write("settings", v2) })
            kotlin.test.assertFalse(secondEntered.await(200, java.util.concurrent.TimeUnit.MILLISECONDS), "второй экземпляр не пишет в занятый tmp")
            release.countDown()
            assertTrue(one.get(5, java.util.concurrent.TimeUnit.SECONDS).isSuccess)
            assertTrue(two.get(5, java.util.concurrent.TimeUnit.SECONDS).isSuccess)
            assertEquals(v2, b.read("settings").valueOrNull()!!.content)
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun canonicalEnvelopeAndRepeatedWritesKeepDurableFallback() {
        val content = JsonObject.of("я" to v2, "escape" to json("\n\"\\"))
        val hash = com.dpsmpx.dpai.core.hashing.Hashing.sha256(content)
        val envelope = JsonObject(linkedMapOf(*com.dpsmpx.dpai.core.serialization.FormatHeader.write(
            DocumentStore.FORMAT, DocumentStore.VERSION), "sha256" to json(hash.toString()), "content" to content))
        val expected = (com.dpsmpx.dpai.core.serialization.CanonicalJson.write(envelope) + "\n").toByteArray()
        val disk = SimulatedVfs()
        val store = DocumentStore(disk, "d")
        for (next in listOf(v1, content, content)) assertTrue(store.write("item", next).isSuccess)
        disk.crash()
        assertContentEquals(expected, disk.read("d/item"))
        assertContentEquals(expected, disk.read("d/item.prev"))
    }

    @Test
    fun writeReadAndAbsent() {
        val store = DocumentStore(SimulatedVfs(), "data")
        assertNull(store.read("settings").valueOrNull())
        assertTrue(store.write("settings", v1).isSuccess)
        assertEquals(v1, store.read("settings").valueOrNull()?.content)
        store.write("settings", v2)
        assertEquals(v2, store.read("settings").valueOrNull()?.content)
        assertEquals(listOf("settings"), store.keys())
        assertEquals(DiagCode.VALUE_INVALID, assertIs<Outcome.Failure>(store.write("../x", v1)).errors.single().code)
    }

    @Test
    fun oversizedReplacementKeepsReadablePreviousDocument() {
        val store = DocumentStore(SimulatedVfs(), "data")
        assertTrue(store.write("settings", v1).isSuccess)
        val oversized = JsonObject.of("text" to json("x".repeat(16 * 1024 * 1024)))
        val result = assertIs<Outcome.Failure>(store.write("settings", oversized))
        assertEquals(DiagCode.JSON_TOO_LARGE, result.errors.single().code)
        assertEquals(v1, store.read("settings").valueOrNull()!!.content)
    }

    @Test
    fun keysIncludeRecoverableVersionsWithoutMainFile() {
        val vfs = SimulatedVfs()
        val store = DocumentStore(vfs, "data")
        store.write("settings", v1)
        vfs.rename("data/settings", "data/settings.tmp")
        assertEquals(listOf("settings"), store.keys())
        assertEquals(v1, store.read("settings").valueOrNull()!!.content)
        vfs.rename("data/settings.tmp", "data/settings.prev")
        assertEquals(listOf("settings"), store.keys())
        assertEquals(v1, store.read("settings").valueOrNull()!!.content)
    }

    /** Прерванная в любой точке запись: прежняя или новая версия, не смесь (ТЗ, §103). */
    @Test
    fun crashAtEveryStepLeavesOldOrNew() {
        crashEverywhere(
            setup = { DocumentStore(it, "data").write("settings", v1) },
            action = { DocumentStore(it, "data").write("settings", v2) },
        ) { vfs, k ->
            val read = DocumentStore(vfs, "data").read("settings")
            val content = assertIs<Outcome.Success<*>>(read, "сбой на операции $k").value
            assertTrue(content != null, "сбой на операции $k: документ пропал")
            val doc = (read.valueOrNull())!!.content
            assertTrue(doc == v1 || doc == v2, "сбой на операции $k: $doc")
        }
    }

    /** Удаление убирает все версии; прерванное — документ прежний или его нет, но не старее (D-24). */
    @Test
    fun deleteRemovesAllVersionsAndNeverResurrects() {
        val vfs = SimulatedVfs()
        val store = DocumentStore(vfs, "data")
        store.write("settings", v1)
        store.write("settings", v2)
        assertTrue(store.delete("settings").isSuccess)
        assertNull(store.read("settings").valueOrNull())
        assertEquals(emptyList(), vfs.list("data"))
        crashEverywhere(
            setup = {
                DocumentStore(it, "data").write("settings", v1)
                DocumentStore(it, "data").write("settings", v2)
            },
            action = { DocumentStore(it, "data").delete("settings") },
        ) { after, k ->
            val doc = DocumentStore(after, "data").read("settings").valueOrNull()?.content
            assertTrue(doc == null || doc == v2, "сбой на операции $k: $doc")
        }
    }

    /** Подтверждённая запись переживает сбой сразу после подтверждения (D-24). */
    @Test
    fun acknowledgedWriteSurvivesCrash() {
        for (seed in 1L..50L) {
            val vfs = SimulatedVfs(com.dpsmpx.dpai.core.clock.RandomSource.seeded(seed))
            val store = DocumentStore(vfs, "data")
            store.write("settings", v1)
            assertTrue(store.write("settings", v2).isSuccess)
            vfs.crash()
            assertEquals(v2, DocumentStore(vfs, "data").read("settings").valueOrNull()?.content, "зерно $seed")
        }
    }

    @Test
    fun crashDuringFirstWriteLeavesNothingOrNew() {
        crashEverywhere(setup = {}, action = { DocumentStore(it, "data").write("settings", v1) }) { vfs, k ->
            val doc = DocumentStore(vfs, "data").read("settings").valueOrNull()?.content
            assertTrue(doc == null || doc == v1, "сбой на операции $k: $doc")
        }
    }

    @Test
    fun corruptedMainFallsBackToLastKnownGood() {
        val vfs = SimulatedVfs()
        val store = DocumentStore(vfs, "data")
        store.write("settings", v1)
        store.write("settings", v2)
        vfs.corrupt("data/settings", 20)
        val r = store.read("settings")
        assertEquals(v1, r.valueOrNull()?.content)
        assertEquals(true, r.valueOrNull()?.fromLastKnownGood)
        assertEquals(DiagCode.STORAGE_RECOVERED_LKG, r.warnings.single().code)
        // Новая запись не делает испорченную версию «прежней».
        store.write("settings", v2)
        vfs.corrupt("data/settings", 20)
        assertEquals(v1, store.read("settings").valueOrNull()?.content)
    }

    private fun damagedQueue(vfs: SimulatedVfs) {
        val store = DocumentStore(vfs, "data")
        assertTrue(store.write("queue", v1).isSuccess)
        assertTrue(store.write("queue", v2).isSuccess)
        vfs.corrupt("data/queue", 20)
        vfs.write("data/queue.tmp", byteArrayOf(1, 2, 3))
        vfs.fsync("data/queue.tmp")
        vfs.fsyncDir("data")
    }

    @Test
    fun recoveryReviewArchivesExactBytesAndRejectsChangedSource() {
        val vfs = SimulatedVfs()
        damagedQueue(vfs)
        val store = DocumentStore(vfs, "data")
        val review = store.reviewLastKnownGood("queue").valueOrNull()!!
        assertEquals(v1, review.content)
        val original = listOf("", ".tmp", ".prev").map { vfs.read("data/queue$it")!! }
        assertEquals(DiagCode.STATE_CONFLICT, assertIs<Outcome.Failure>(
            store.replaceLastKnownGood("queue", "0".repeat(64), v2)).errors.single().code)
        vfs.corrupt("data/queue.tmp", 0)
        assertEquals(DiagCode.STATE_CONFLICT, assertIs<Outcome.Failure>(
            store.replaceLastKnownGood("queue", review.revision, v2)).errors.single().code)
        vfs.corrupt("data/queue.tmp", 0)
        assertTrue(store.replaceLastKnownGood("queue", review.revision, v2).isSuccess)
        vfs.crash()
        assertEquals(v2, store.read("queue").valueOrNull()!!.content)
        assertEquals(false, store.read("queue").valueOrNull()!!.fromLastKnownGood)
        for ((index, name) in listOf("main", "tmp", "prev").withIndex()) {
            val path = "data/queue.recovery-${review.revision}/$name"
            assertTrue(original[index].contentEquals(vfs.read(path)!!))
        }
        assertIs<Outcome.Failure>(store.reviewLastKnownGood("queue"))
        assertIs<Outcome.Failure>(store.replaceLastKnownGood("queue", review.revision, v1))
        assertEquals(v2, store.read("queue").valueOrNull()!!.content)
    }

    @Test
    fun recoveryRejectsSilentlyCorruptedArchiveBeforeReplacingSource() {
        val delegate = SimulatedVfs().also(::damagedQueue)
        val vfs = object : com.dpsmpx.dpai.storage.vfs.Vfs by delegate {
            override fun rename(from: String, to: String) {
                delegate.rename(from, to)
                if (to.contains(".recovery-") && to.endsWith("/main")) delegate.corrupt(to, 0)
            }
        }
        val store = DocumentStore(vfs, "data")
        val review = store.reviewLastKnownGood("queue").valueOrNull()!!
        val original = listOf("", ".tmp", ".prev").map { delegate.read("data/queue$it")!! }
        assertEquals(DiagCode.STORAGE_CORRUPTED, assertIs<Outcome.Failure>(
            store.replaceLastKnownGood("queue", review.revision, v2)).errors.single().code)
        for ((index, suffix) in listOf("", ".tmp", ".prev").withIndex())
            assertTrue(original[index].contentEquals(delegate.read("data/queue$suffix")!!))
        assertEquals(review.revision, store.reviewLastKnownGood("queue").valueOrNull()!!.revision)
    }

    @Test
    fun recoveryCanRetryAfterCorruptionOfAnUnpublishedArchiveVersion() {
        val delegate = SimulatedVfs().also(::damagedQueue)
        val review = DocumentStore(delegate, "data").reviewLastKnownGood("queue").valueOrNull()!!
        val archive = "data/queue.recovery-${review.revision}"
        val originalVersions = listOf("", ".tmp", ".prev").map { delegate.read("data/queue$it")!! }
        var damaged = false
        val vfs = object : com.dpsmpx.dpai.storage.vfs.Vfs by delegate {
            override fun fsync(path: String) {
                if (!damaged && path == "$archive/tmp.part") {
                    damaged = true
                    delegate.corrupt(path, 0)
                }
                delegate.fsync(path)
            }
        }
        val store = DocumentStore(vfs, "data")
        val failure = assertIs<Outcome.Failure>(store.replaceLastKnownGood("queue", review.revision, v2))
        assertEquals(DiagCode.STORAGE_CORRUPTED, failure.errors.single().code)
        assertNull(delegate.read("$archive/tmp"))
        assertEquals(review.revision, store.reviewLastKnownGood("queue").valueOrNull()!!.revision)
        assertTrue(store.read("queue").valueOrNull()!!.fromLastKnownGood)

        assertTrue(store.replaceLastKnownGood("queue", review.revision, v2).isSuccess)
        delegate.crash()
        val read = store.read("queue").valueOrNull()!!
        assertEquals(v2, read.content)
        assertFalse(read.fromLastKnownGood)
        for ((name, original) in listOf("main", "tmp", "prev").zip(originalVersions)) {
            assertContentEquals(original, delegate.read("$archive/$name"))
        }
    }

    @Test
    fun recoveryRejectsUnexpectedArchiveVersionEvenWhenEmpty() {
        val vfs = SimulatedVfs().also(::damagedQueue)
        vfs.delete("data/queue.tmp")
        val store = DocumentStore(vfs, "data")
        val review = store.reviewLastKnownGood("queue").valueOrNull()!!
        vfs.write("data/queue.recovery-${review.revision}/tmp", byteArrayOf())
        assertEquals(DiagCode.STATE_CONFLICT, assertIs<Outcome.Failure>(
            store.replaceLastKnownGood("queue", review.revision, v2)).errors.single().code)
        assertEquals(review.revision, store.reviewLastKnownGood("queue").valueOrNull()!!.revision)
    }

    @Test
    fun recoveryRejectsArchiveLinksBeforeWriting() {
        val delegate = SimulatedVfs().also(::damagedQueue)
        val review = DocumentStore(delegate, "data").reviewLastKnownGood("queue").valueOrNull()!!
        val archive = "data/queue.recovery-${review.revision}"
        for (link in listOf(archive, "$archive/main", "$archive/main.part")) {
            val vfs = object : com.dpsmpx.dpai.storage.vfs.Vfs by delegate {
                override fun isSymlink(path: String): Boolean = path == link
            }
            val store = DocumentStore(vfs, "data")
            assertEquals(DiagCode.STORAGE_CORRUPTED, assertIs<Outcome.Failure>(
                store.replaceLastKnownGood("queue", review.revision, v2)).errors.single().code)
            assertEquals(review.revision, store.reviewLastKnownGood("queue").valueOrNull()!!.revision)
        }
    }

    @Test
    fun recoveryRejectsSourceLinksAndUsesBoundedReads() {
        val delegate = SimulatedVfs().also(::damagedQueue)
        var reads = 0
        val vfs = object : com.dpsmpx.dpai.storage.vfs.Vfs by delegate {
            override fun size(path: String): Long? = delegate.size(path)
            override fun read(path: String): ByteArray? = error("неограниченное чтение при сверке")
            override fun readRange(path: String, offset: Long, length: Int): ByteArray? {
                assertEquals(0L, offset)
                assertEquals(2 * 1024 * 1024 + 1, length)
                reads++
                return delegate.readRange(path, offset, length)
            }
        }
        val store = DocumentStore(vfs, "data")
        val review = store.reviewLastKnownGood("queue").valueOrNull()!!
        assertEquals(3, reads)
        val linked = object : com.dpsmpx.dpai.storage.vfs.Vfs by vfs {
            override fun isSymlink(path: String): Boolean = path == "data/queue.tmp"
        }
        assertEquals(DiagCode.STORAGE_CORRUPTED, assertIs<Outcome.Failure>(
            DocumentStore(linked, "data").replaceLastKnownGood("queue", review.revision, v2)).errors.single().code)
        assertEquals(review.revision, store.reviewLastKnownGood("queue").valueOrNull()!!.revision)
    }

    @Test
    fun manualRecoveryNeverPromotesOldQueueAcrossCrashPoints() {
        crashEverywhere(::damagedQueue, { vfs ->
            val store = DocumentStore(vfs, "data")
            val revision = store.reviewLastKnownGood("queue").valueOrNull()!!.revision
            store.replaceLastKnownGood("queue", revision, v2)
        }) { vfs, point ->
            val doc = DocumentStore(vfs, "data").read("queue").valueOrNull()!!
            assertTrue((doc.content == v1 && doc.fromLastKnownGood) || doc.content == v2, "сбой $point")
            if (doc.content == v2) {
                val expected = SimulatedVfs().also(::damagedQueue)
                val revision = DocumentStore(expected, "data").reviewLastKnownGood("queue").valueOrNull()!!.revision
                for ((suffix, name) in listOf("" to "main", ".tmp" to "tmp", ".prev" to "prev")) {
                    assertTrue(expected.read("data/queue$suffix")!!.contentEquals(vfs.read("data/queue.recovery-$revision/$name")!!))
                }
            }
        }
    }

    @Test
    fun manualRecoveryIoFailureNeverPromotesPreviousVersion() {
        val probe = SimulatedVfs().also(::damagedQueue)
        val store = DocumentStore(probe, "data")
        val revision = store.reviewLastKnownGood("queue").valueOrNull()!!.revision
        val start = probe.ops
        assertTrue(store.replaceLastKnownGood("queue", revision, v2).isSuccess)
        for (point in 0 until probe.ops - start) {
            val vfs = SimulatedVfs().also(::damagedQueue)
            val actual = DocumentStore(vfs, "data")
            vfs.failAtOp = vfs.ops + point
            assertIs<Outcome.Failure>(actual.replaceLastKnownGood("queue", revision, v2))
            vfs.crash()
            val doc = actual.read("queue").valueOrNull()!!
            assertTrue((doc.content == v1 && doc.fromLastKnownGood) || doc.content == v2, "отказ $point")
        }
    }

    @Test
    fun recoveryRefusesOversizedRawVersionWithoutReplacingIt() {
        val vfs = SimulatedVfs().also(::damagedQueue)
        val store = DocumentStore(vfs, "data")
        val oversized = ByteArray(2 * 1024 * 1024 + 1)
        vfs.write("data/queue", oversized)
        assertEquals(DiagCode.JSON_TOO_LARGE, assertIs<Outcome.Failure>(store.reviewLastKnownGood("queue")).errors.single().code)
        assertEquals(DiagCode.JSON_TOO_LARGE, assertIs<Outcome.Failure>(store.replaceLastKnownGood("queue", "0".repeat(64), v2)).errors.single().code)
        assertTrue(oversized.contentEquals(vfs.read("data/queue")!!))
    }

    @Test
    fun recoveryRefusesHealthyOrCompletelyUnreadableDocument() {
        val vfs = SimulatedVfs()
        val store = DocumentStore(vfs, "data")
        assertTrue(store.write("queue", v1).isSuccess)
        assertIs<Outcome.Failure>(store.reviewLastKnownGood("queue"))
        vfs.corrupt("data/queue", 20)
        assertIs<Outcome.Failure>(store.reviewLastKnownGood("queue"))
        assertIs<Outcome.Failure>(store.replaceLastKnownGood("queue", "0".repeat(64), v2))
        assertIs<Outcome.Failure>(store.read("queue"))
    }

    private fun unreadableQueue(vfs: SimulatedVfs) {
        vfs.mkdirs("data")
        for ((suffix, bytes) in listOf("" to byteArrayOf(1, 2), ".tmp" to byteArrayOf(), ".prev" to byteArrayOf(3, 4, 5))) {
            vfs.write("data/queue$suffix", bytes)
            vfs.fsync("data/queue$suffix")
        }
        vfs.fsyncDir("data")
    }

    @Test
    fun unreadableReviewIsExplicitAndArchivesAllRawVersions() {
        val vfs = SimulatedVfs().also(::unreadableQueue)
        val store = DocumentStore(vfs, "data")
        assertIs<Outcome.Failure>(store.reviewLastKnownGood("queue"))
        val review = store.reviewLastKnownGood("queue", allowUnreadable = true).valueOrNull()!!
        assertNull(review.content)
        assertEquals(listOf(2, 0, 3), review.rawSizes)
        assertIs<Outcome.Failure>(store.replaceLastKnownGood("queue", review.revision, v2))
        assertTrue(store.replaceLastKnownGood("queue", review.revision, v2, allowUnreadable = true).isSuccess)
        vfs.crash()
        assertEquals(v2, store.read("queue").valueOrNull()!!.content)
        val archive = "data/queue.recovery-${review.revision}"
        assertTrue(byteArrayOf(1, 2).contentEquals(vfs.read("$archive/main")!!))
        assertTrue(byteArrayOf().contentEquals(vfs.read("$archive/tmp")!!))
        assertTrue(byteArrayOf(3, 4, 5).contentEquals(vfs.read("$archive/prev")!!))
        assertIs<Outcome.Failure>(store.reviewLastKnownGood("queue", allowUnreadable = true))
    }

    @Test
    fun unreadableReviewRejectsMissingHealthyAndChangedVersions() {
        val vfs = SimulatedVfs()
        val store = DocumentStore(vfs, "data")
        assertIs<Outcome.Failure>(store.reviewLastKnownGood("queue", allowUnreadable = true))
        unreadableQueue(vfs)
        val review = store.reviewLastKnownGood("queue", allowUnreadable = true).valueOrNull()!!
        vfs.write("data/queue.tmp", byteArrayOf(42))
        assertIs<Outcome.Failure>(store.replaceLastKnownGood("queue", review.revision, v2, allowUnreadable = true))
        assertTrue(byteArrayOf(42).contentEquals(vfs.read("data/queue.tmp")!!))
        assertTrue(store.write("queue", v1).isSuccess)
        assertIs<Outcome.Failure>(store.reviewLastKnownGood("queue", allowUnreadable = true))
        assertIs<Outcome.Failure>(store.replaceLastKnownGood("queue", review.revision, v2, allowUnreadable = true))
        assertEquals(v1, store.read("queue").valueOrNull()!!.content)
    }

    @Test
    fun unreadableArchiveSurvivesEverySimulatedCrashBeforeReplacement() {
        crashEverywhere(::unreadableQueue, { vfs ->
            val store = DocumentStore(vfs, "data")
            val review = store.reviewLastKnownGood("queue", allowUnreadable = true).valueOrNull()!!
            store.replaceLastKnownGood("queue", review.revision, v2, allowUnreadable = true)
        }) { vfs, point ->
            val read = DocumentStore(vfs, "data").read("queue")
            if (read is Outcome.Success) {
                assertEquals(v2, read.value?.content, "сбой $point")
                val original = SimulatedVfs().also(::unreadableQueue)
                val revision = DocumentStore(original, "data").reviewLastKnownGood("queue", allowUnreadable = true).valueOrNull()!!.revision
                for ((suffix, name) in listOf("" to "main", ".tmp" to "tmp", ".prev" to "prev")) {
                    assertTrue(original.read("data/queue$suffix")!!.contentEquals(vfs.read("data/queue.recovery-$revision/$name")!!))
                }
            } else assertIs<Outcome.Failure>(read)
        }
    }

    private fun archiveFixture(vfs: SimulatedVfs): String {
        unreadableQueue(vfs)
        val store = DocumentStore(vfs, "data")
        val revision = store.reviewLastKnownGood("queue", allowUnreadable = true).valueOrNull()!!.revision
        assertTrue(store.replaceLastKnownGood("queue", revision, v2, allowUnreadable = true).isSuccess)
        return revision
    }

    @Test
    fun recoveryArchiveExportPreservesRawBytesAndManifest() {
        val vfs = SimulatedVfs()
        val revision = archiveFixture(vfs)
        val store = DocumentStore(vfs, "data")
        assertEquals(listOf(revision), store.recoveryArchives("queue").valueOrNull())
        assertEquals(emptyList(), store.recoveryArchives("other").valueOrNull())
        val bytes = store.exportRecoveryArchive("queue", revision).valueOrNull()!!
        val entries = mutableMapOf<String, ByteArray>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
                zip.closeEntry()
            }
        }
        assertEquals(setOf("manifest.txt", "main", "tmp", "prev"), entries.keys)
        assertTrue(byteArrayOf(1, 2).contentEquals(entries.getValue("main")))
        assertTrue(byteArrayOf().contentEquals(entries.getValue("tmp")))
        assertTrue(byteArrayOf(3, 4, 5).contentEquals(entries.getValue("prev")))
        assertTrue("revision=$revision" in entries.getValue("manifest.txt").decodeToString())
        assertEquals(v2, store.read("queue").valueOrNull()!!.content)
    }

    @Test
    fun recoveryArchiveRejectsInvalidPathsMissingAndTamperedVersions() {
        val vfs = SimulatedVfs()
        val revision = archiveFixture(vfs)
        val store = DocumentStore(vfs, "data")
        assertIs<Outcome.Failure>(store.exportRecoveryArchive("../queue", revision))
        assertIs<Outcome.Failure>(store.exportRecoveryArchive("queue", "../main"))
        assertIs<Outcome.Failure>(store.exportRecoveryArchive("other", revision))
        assertIs<Outcome.Failure>(store.exportRecoveryArchive("queue", "0".repeat(64)))
        val archive = "data/queue.recovery-$revision"
        vfs.corrupt("$archive/main", 0)
        assertIs<Outcome.Failure>(store.exportRecoveryArchive("queue", revision))
        vfs.corrupt("$archive/main", 0)
        vfs.delete("$archive/tmp")
        assertIs<Outcome.Failure>(store.exportRecoveryArchive("queue", revision))
        assertEquals(v2, store.read("queue").valueOrNull()!!.content)
    }

    @Test
    fun recoveryArchiveRejectsOversizeAndIgnoresUnrelatedDirectories() {
        val vfs = SimulatedVfs()
        val revision = archiveFixture(vfs)
        val store = DocumentStore(vfs, "data")
        vfs.write("data/queue.recovery-invalid/main", byteArrayOf(1))
        vfs.write("data/other.recovery-$revision/main", byteArrayOf(1))
        assertEquals(listOf(revision), store.recoveryArchives("queue").valueOrNull())
        vfs.write("data/queue.recovery-$revision/main", ByteArray(2 * 1024 * 1024 + 1))
        assertEquals(DiagCode.JSON_TOO_LARGE, assertIs<Outcome.Failure>(
            store.exportRecoveryArchive("queue", revision)).errors.single().code)
    }

    @Test
    fun nothingIntactIsAnError() {
        val vfs = SimulatedVfs()
        val store = DocumentStore(vfs, "data")
        store.write("settings", v1)
        vfs.corrupt("data/settings", 5)
        assertEquals(DiagCode.STORAGE_CORRUPTED, assertIs<Outcome.Failure>(store.read("settings")).errors.single().code)
    }

    /** Отказ ввода-вывода (диск полон) на любом шаге: отказ записи, прежняя версия цела. */
    @Test
    fun ioFailureAtEveryStepKeepsOldVersion() {
        val probe = SimulatedVfs()
        DocumentStore(probe, "data").write("settings", v1)
        val start = probe.ops
        DocumentStore(probe, "data").write("settings", v2)
        val total = probe.ops - start
        for (k in 0 until total) {
            val vfs = SimulatedVfs()
            val store = DocumentStore(vfs, "data")
            store.write("settings", v1)
            vfs.failAtOp = vfs.ops + k
            val r = store.write("settings", v2)
            assertEquals(DiagCode.STORAGE_IO_FAILED, assertIs<Outcome.Failure>(r, "отказ на операции $k").errors.single().code)
            val doc = store.read("settings").valueOrNull()?.content
            assertTrue(doc == v1 || doc == v2, "отказ на операции $k: $doc")
        }
    }

    private val v3 = JsonObject.of("name" to json("третья"), "n" to json(3))

    /** Состояние после отказа: единственная читаемая версия под временным именем. */
    private fun tmpOnly(vfs: SimulatedVfs) {
        assertTrue(DocumentStore(vfs, "data").write("settings", v2).isSuccess)
        vfs.rename("data/settings", "data/settings.tmp")
        vfs.fsyncDir("data")
    }

    private fun prevOnly(vfs: SimulatedVfs) {
        assertTrue(DocumentStore(vfs, "data").write("settings", v2).isSuccess)
        vfs.rename("data/settings", "data/settings.prev")
        vfs.fsyncDir("data")
    }

    private fun tmpAndPrev(vfs: SimulatedVfs) {
        val store = DocumentStore(vfs, "data")
        assertTrue(store.write("settings", v1).isSuccess)
        assertTrue(store.write("settings", v2).isSuccess)
        vfs.rename("data/settings", "data/settings.tmp")
        vfs.fsyncDir("data")
    }

    private fun assertOldOrNew(vfs: SimulatedVfs, k: Int) {
        val doc = DocumentStore(vfs, "data").read("settings").valueOrNull()?.content
        assertTrue(doc == v2 || doc == v3, "сбой на операции $k: $doc")
    }

    @Test fun replacementOfRecoveredTmpSurvivesEveryCrashPoint() {
        crashEverywhere(::tmpOnly, { DocumentStore(it, "data").write("settings", v3) }, ::assertOldOrNew)
    }

    @Test fun replacementOfRecoveredPrevSurvivesEveryCrashPoint() {
        crashEverywhere(::prevOnly, { DocumentStore(it, "data").write("settings", v3) }, ::assertOldOrNew)
    }

    @Test fun replacementWithBothFallbacksNeverRevertsToOlderPrev() {
        crashEverywhere(::tmpAndPrev, { DocumentStore(it, "data").write("settings", v3) }, ::assertOldOrNew)
    }

    @Test fun failedReplacementNeverDestroysRecoveredTmp() {
        val probe = SimulatedVfs()
        tmpOnly(probe)
        val start = probe.ops
        assertTrue(DocumentStore(probe, "data").write("settings", v3).isSuccess)
        for (k in 0 until probe.ops - start) {
            val vfs = SimulatedVfs()
            tmpOnly(vfs)
            vfs.failAtOp = vfs.ops + k
            assertIs<Outcome.Failure>(DocumentStore(vfs, "data").write("settings", v3))
            assertOldOrNew(vfs, k)
            vfs.crash()
            assertOldOrNew(vfs, k)
        }
    }

    @Test fun recoveredTmpBecomesLastKnownGoodAfterReplacement() {
        val vfs = SimulatedVfs()
        tmpAndPrev(vfs)
        val store = DocumentStore(vfs, "data")
        assertTrue(store.write("settings", v3).isSuccess)
        vfs.corrupt("data/settings", 20)
        assertEquals(v2, store.read("settings").valueOrNull()?.content)
    }

    @Test fun validMainTakesPriorityOverStaleTmp() {
        val vfs = SimulatedVfs()
        val store = DocumentStore(vfs, "data")
        assertTrue(store.write("settings", v2).isSuccess)
        vfs.write("data/settings.tmp", DocumentStore.encode(v1).first)
        vfs.fsync("data/settings.tmp")
        vfs.fsyncDir("data")
        assertTrue(store.write("settings", v3).isSuccess)
        vfs.corrupt("data/settings", 20)
        assertEquals(v2, store.read("settings").valueOrNull()?.content)
    }

    private fun assertDeletedOrLatest(vfs: SimulatedVfs, k: Int) {
        val read = assertIs<Outcome.Success<*>>(DocumentStore(vfs, "data").read("settings"))
        val doc = (read.value as? com.dpsmpx.dpai.storage.document.StoredDocument)?.content
        assertTrue(doc == null || doc == v2, "удаление на операции $k: $doc")
    }

    @Test fun deletionOfRecoveredTmpNeverResurrectsPreviousVersion() {
        crashEverywhere(::tmpAndPrev, { DocumentStore(it, "data").delete("settings") }, ::assertDeletedOrLatest)
    }

    @Test fun deletionOfRecoveredPrevSurvivesEveryCrashPoint() {
        crashEverywhere(::prevOnly, { DocumentStore(it, "data").delete("settings") }, ::assertDeletedOrLatest)
    }

    @Test fun failedDeletionLeavesLatestOrNothingEvenWithCorruptMain() {
        fun setup(vfs: SimulatedVfs) {
            tmpAndPrev(vfs)
            vfs.write("data/settings", byteArrayOf(1, 2, 3))
            vfs.fsync("data/settings")
            vfs.fsyncDir("data")
        }
        val probe = SimulatedVfs()
        setup(probe)
        val start = probe.ops
        assertTrue(DocumentStore(probe, "data").delete("settings").isSuccess)
        for (k in 0 until probe.ops - start) {
            val vfs = SimulatedVfs()
            setup(vfs)
            vfs.failAtOp = vfs.ops + k
            assertIs<Outcome.Failure>(DocumentStore(vfs, "data").delete("settings"))
            assertDeletedOrLatest(vfs, k)
            vfs.crash()
            assertDeletedOrLatest(vfs, k)
        }
    }

    @Test fun depthLimitIncludesDocumentEnvelope() {
        val store = DocumentStore(SimulatedVfs(), "data")
        fun nested(depth: Int): JsonObject {
            var value: JsonValue = JsonString("leaf")
            repeat(depth - 1) { value = JsonArray(listOf(value)) }
            return JsonObject.of("value" to value)
        }
        val atLimit = nested(63)
        assertTrue(store.write("settings", atLimit).isSuccess)
        assertEquals(atLimit, store.read("settings").valueOrNull()?.content)
        val failure = assertIs<Outcome.Failure>(store.write("settings", nested(64)))
        assertEquals(DiagCode.JSON_TOO_DEEP, failure.errors.single().code)
        assertEquals(atLimit, store.read("settings").valueOrNull()?.content)
    }

    @Test fun unpairedSurrogateInValueOrKeyDoesNotReplaceDocument() {
        val store = DocumentStore(SimulatedVfs(), "data")
        assertTrue(store.write("settings", v1).isSuccess)
        for (bad in listOf("\uD800", "\uDC00")) {
            for (value in listOf(JsonObject.of("value" to json(bad)), JsonObject.of(bad to json("value")))) {
                val failure = assertIs<Outcome.Failure>(store.write("settings", value))
                assertEquals(DiagCode.JSON_SYNTAX, failure.errors.single().code)
                assertEquals(v1, store.read("settings").valueOrNull()?.content)
            }
        }
    }

    @Test fun unicodeSupplementaryCharactersAndReplacementCharacterRoundTrip() {
        val store = DocumentStore(SimulatedVfs(), "data")
        val value = JsonObject.of("имя😀" to json("текст😀\uFFFD"))
        assertTrue(store.write("settings", value).isSuccess)
        assertEquals(value, store.read("settings").valueOrNull()?.content)
    }

    @Test fun invalidUtf8CannotMasqueradeAsHashedReplacementCharacter() {
        val vfs = SimulatedVfs()
        val store = DocumentStore(vfs, "data")
        val value = JsonObject.of("value" to json("\uFFFD"))
        assertTrue(store.write("settings", v1).isSuccess)
        assertTrue(store.write("settings", value).isSuccess)
        val raw = vfs.read("data/settings")!!
        val at = raw.indices.first { i -> i + 2 < raw.size &&
            raw[i] == 0xEF.toByte() && raw[i + 1] == 0xBF.toByte() && raw[i + 2] == 0xBD.toByte() }
        val corrupt = raw.copyOfRange(0, at) + byteArrayOf(0xFF.toByte()) + raw.copyOfRange(at + 3, raw.size)
        vfs.write("data/settings", corrupt)
        assertEquals(v1, store.read("settings").valueOrNull()?.content)
    }
}

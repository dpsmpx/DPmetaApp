package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.contexts.ContextMode
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.files.ChatAttachments
import com.dpsmpx.dpai.files.LocalTree
import com.dpsmpx.dpai.providers.ChatImage
import com.dpsmpx.dpai.providers.ChatPdf
import com.dpsmpx.dpai.ui.ContextTree
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import org.junit.jupiter.api.io.TempDir

class ChatSnapshotReaderTest {
    @TempDir lateinit var dir: Path
    private val revision = "ab".repeat(32)
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 1)
    private val pdf = "%PDF-1.7".toByteArray()
    private val tree get() = ContextTree(LocalTree(dir), ContextProfile(mode = ContextMode.SCOPED, roots = listOf("src")))

    private fun reader(images: Set<String> = ChatImage.basicTypes, documents: Boolean = true) =
        ChatSnapshotReader(images, documents, "image unsupported", "PDF unsupported",
            { file, type -> ChatImage.fromBytes(file.name, type, 16, 16, file.bytes) },
            { file -> ChatPdf.fromBytes(file.name, 3, file.bytes) })

    // Тестовые декодеры завершаются синхронно, без Android-службы подсчёта страниц.
    private fun pick(path: String, reader: ChatSnapshotReader = reader()): Outcome<ChatSnapshot> {
        var result: Result<Outcome<ChatSnapshot>>? = null
        val read = suspend { reader.readProject(tree, path, revision) }
        read.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        return checkNotNull(result).getOrThrow()
    }

    @Test fun mixedSelectionUsesSignaturesAndKeepsOnlyTextPaths() {
        Files.createDirectory(dir.resolve("src"))
        Files.write(dir.resolve("src/photo.pdf"), jpeg.copyOf(300_000))
        Files.write(dir.resolve("src/doc.jpg"), pdf.copyOf(3 * 1024 * 1024))
        Files.writeString(dir.resolve("src/note.txt"), "hello")
        val draft = ChatFileAttachments(2000)
        for (name in listOf("photo.pdf", "doc.jpg", "note.txt"))
            assertEquals(null, draft.accept(pick("src/$name"), "too many"))
        assertEquals("src/note.txt", draft.files.single().name)
        assertEquals("photo.pdf", draft.images.single().name)
        assertEquals("image/jpeg", draft.images.single().mediaType)
        assertEquals("doc.jpg", draft.pdfs.single().name)
        assertEquals(3, draft.pdfs.single().pages)
        assertEquals(revision, draft.images.single().projectRevision)
        assertEquals(revision, draft.pdfs.single().projectRevision)
        assertEquals(revision, draft.files.single().projectRevision)
        val device = ChatPdf.fromBytes("device.pdf", 1, pdf.copyOf(1024 * 1024)).valueOrNull()!!
        draft.addPdf(Outcome.success(device))
        assertEquals(1, draft.pdfs.size)
    }

    @Test fun restrictionsApplyBeforeDecodingAndTextKeepsItsOwnLimit() {
        Files.createDirectory(dir.resolve("src"))
        for (path in listOf("other.jpg", "src/.env", "src/photo")) Files.write(dir.resolve(path), jpeg)
        Files.write(dir.resolve("src/report"), pdf)
        Files.write(dir.resolve("src/large"), ByteArray(ChatAttachments.MAX_BYTES.toInt() + 1) { 65 })
        for (path in listOf("other.jpg", "src/.env", "src/../other.jpg"))
            assertEquals(DiagCode.OPERATION_NOT_ALLOWED, pick(path).errors.single().code)
        assertEquals(DiagCode.UNSUPPORTED, pick("src/photo", reader(emptySet())).errors.single().code)
        assertEquals(DiagCode.UNSUPPORTED, pick("src/report", reader(documents = false)).errors.single().code)
        assertIs<Outcome.Failure>(pick("src/large"))
        assertEquals(ChatAttachments.MAX_BYTES, reader(emptySet(), false).maxBytes)
    }
}

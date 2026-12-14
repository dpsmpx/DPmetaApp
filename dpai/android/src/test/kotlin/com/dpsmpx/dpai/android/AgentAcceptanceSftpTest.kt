package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.execution.target.SshEndpoint
import com.dpsmpx.dpai.execution.target.TargetPlatform
import com.dpsmpx.dpai.jsch.SftpTree
import com.dpsmpx.dpai.storage.document.DocumentStore
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.ui.AgentAcceptance
import com.dpsmpx.dpai.ui.AgentBook
import com.dpsmpx.dpai.ui.AgentBookStore
import com.dpsmpx.dpai.ui.ContextTree
import com.dpsmpx.dpai.ui.DraftCipher
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir

/** Два подключения к одной папке. Внешняя правка меняет один байт, не затрагивая условие. */
class AgentAcceptanceSftpTest {
    @TempDir lateinit var dir: Path

    @Test fun reconnectedReaderRejectsSameSizeEditBeforeCommit() {
        val spec = System.getProperty("dpai.test.ssh")?.split(":", limit = 4)
        val root = System.getProperty("dpai.test.ssh.sftp.root")?.let { Path.of(it) }
        assumeTrue(spec?.getOrNull(2) == "posix" && spec.first().endsWith("@127.0.0.1") &&
            root != null && Files.isDirectory(root), "нужен локальный POSIX SFTP с общим каталогом")
        val (userHost, port) = requireNotNull(spec)
        val endpoint = SshEndpoint.of("127.0.0.1", userHost.substringBefore('@'), port.toInt(),
            System.getProperty("dpai.test.ssh.identity"), System.getProperty("dpai.test.ssh.knownHosts")).valueOrNull()!!
        val profile = ContextProfile()
        val key = "a".repeat(64)
        val book = AgentBook("Проект", "code | Обновить файл | Main.kt |\nverify | Проверить | Main.kt | code", checks = mapOf("code" to "Main.kt | class Main"))
            .complete("code", "Готово")
        val cipher = object : DraftCipher {
            override fun seal(record: String, bytes: ByteArray): Outcome<ByteArray> = error("устаревший результат дошёл до записи")
            override fun open(record: String, bytes: ByteArray): Outcome<ByteArray> = error("документа ещё нет")
        }
        val store = AgentBookStore(DocumentStore(NioVfs(dir), "books"), cipher, key, profile)
        val folder = Files.createTempDirectory(requireNotNull(root).toAbsolutePath(), "acceptance-")
        val file = folder.resolve("Main.kt")
        fun connect(): SftpTree {
            val result = SftpTree.open(endpoint, TargetPlatform.POSIX, folder.toString(), emptyList())
            return assertNotNull(result.valueOrNull(), result.diagnostics.toString())
        }
        try {
            Files.writeString(file, "class Main(val n: Int = 1)")
            val proof = connect().use {
                val checked = AgentAcceptance.check(book, "code", key, profile, ContextTree(it, profile)::read)
                assertNotNull(checked.valueOrNull(), checked.diagnostics.toString())
            }
            Files.writeString(file, "class Main(val n: Int = 2)")
            val result = connect().use {
                store.save(book, null, mapOf("code" to proof), ContextTree(it, profile)::read)
            }
            assertEquals(DiagCode.STATE_CONFLICT, result.errors.single().code)
            assertEquals(AgentBook(), store.load().valueOrNull()!!.book)
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(folder)
        }
    }
}

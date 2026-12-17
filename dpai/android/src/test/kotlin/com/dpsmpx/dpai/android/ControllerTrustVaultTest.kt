package com.dpsmpx.dpai.android

import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import org.junit.jupiter.api.io.TempDir

class ControllerTrustVaultTest {
    @TempDir
    lateinit var dir: Path

    private val ids = IdGenerator(ManualClock(), RandomSource.seeded(420))
    private val first = ids.next(IdKinds.TARGET)
    private val other = ids.next(IdKinds.TARGET)
    private val route = "a".repeat(64)
    private val moved = "b".repeat(64)
    private val spki = Base64.getUrlEncoder().withoutPadding().encodeToString(
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().public.encoded,
    )
    private var key: SecretKey? = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val keyCalls = mutableListOf<Boolean>()
    private fun openVault() = ControllerTrustVault(dir) { create -> keyCalls += create; key }
    private fun document(target: ExecutionTargetId = first, location: String = route) = CanonicalJson.bytes(JsonObject.of(
        "schema" to JsonString("dpai.runner-controller-trust.v1"), "target" to JsonString(target.value),
        "location" to JsonString(location), "endpoint" to JsonString("https://controller.example/attest"),
        "publicKeySpki" to JsonString(spki),
    ))
    private fun mutualTlsDocument(
        target: ExecutionTargetId = first,
        location: String = route,
        endpoint: String = "https://controller.example/attest",
    ) = CanonicalJson.bytes(JsonObject.of(
        "schema" to JsonString("dpai.runner-controller-trust.v2"), "target" to JsonString(target.value),
        "location" to JsonString(location), "endpoint" to JsonString(endpoint),
        "publicKeySpki" to JsonString(spki), "tlsServerCertSha256" to JsonString("c".repeat(64)),
        "tlsClientCertSha256" to JsonString("d".repeat(64)),
    ))
    private fun selectionFile(target: ExecutionTargetId = first) = dir.resolve("cli-controller-tls-${target.value}.sealed")
    private fun bundle(target: ExecutionTargetId = first) = dir.resolve("cli-controller-trust-${target.value}.sealed")
    private fun ControllerTrustVault.install(doc: ByteArray = document()) =
        storeVerified(first, route, doc, Hashing.sha256(doc).hex)

    @Test fun boundDocumentSurvivesFreshVaultAndChangedRouteIsRejected() {
        val vault = openVault()
        assertIs<Outcome.Success<Unit>>(vault.install())
        val raw = Files.readAllBytes(bundle())
        assertFalse(raw.toString(Charsets.UTF_8).contains("controller.example"))
        assertIs<Outcome.Success<*>>(openVault().load(first, route))
        assertEquals(DiagCode.STATE_CONFLICT, openVault().load(first, moved).errors.single().code)
        assertEquals(listOf(true, false, false), keyCalls)
    }

    @Test fun reviewUsesSnapshotEvenWhenInputChangesAfterPreview() {
        val input = document()
        val digest = Hashing.sha256(input).hex
        val review = assertIs<Outcome.Success<ControllerTrustReview>>(ControllerTrustReview.prepare(first, route, input)).value
        assertEquals("https://controller.example/attest", review.endpoint)
        assertEquals(Hashing.sha256(Base64.getUrlDecoder().decode(spki)).hex, review.fingerprint)
        input.fill(0)
        val vault = openVault()
        assertIs<Outcome.Success<Unit>>(review.save(vault, first, route, digest.uppercase()))
        assertIs<Outcome.Success<*>>(vault.load(first, route))
    }

    @Test fun mutualTlsPinsArePreviewedAndSurviveStorageTogether() {
        val serverPin = "c".repeat(64)
        val clientPin = "d".repeat(64)
        val doc = CanonicalJson.bytes(JsonObject.of(
            "schema" to JsonString("dpai.runner-controller-trust.v2"), "target" to JsonString(first.value),
            "location" to JsonString(route), "endpoint" to JsonString("https://controller.example/attest"),
            "publicKeySpki" to JsonString(spki), "tlsServerCertSha256" to JsonString(serverPin),
            "tlsClientCertSha256" to JsonString(clientPin),
        ))
        val review = assertIs<Outcome.Success<ControllerTrustReview>>(ControllerTrustReview.prepare(first, route, doc)).value
        assertEquals(serverPin, review.tlsServerFingerprint)
        assertEquals(clientPin, review.tlsClientFingerprint)
        val vault = openVault()
        assertIs<Outcome.Success<Unit>>(review.save(vault, first, route, Hashing.sha256(doc).hex))
        val persisted = openVault().load(first, route).valueOrNull()!!
        assertEquals(serverPin, persisted.tlsServerFingerprint)
        assertEquals(clientPin, persisted.tlsClientFingerprint)
    }

    @Test fun reviewRejectsWrongRouteOrIndependentlySuppliedDigest() {
        assertIs<Outcome.Failure>(ControllerTrustReview.prepare(first, moved, document()))
        val doc = document()
        val review = assertIs<Outcome.Success<ControllerTrustReview>>(ControllerTrustReview.prepare(first, route, doc)).value
        val vault = openVault()
        assertEquals(DiagCode.VALUE_INVALID, review.save(vault, first, route, moved).errors.single().code)
        assertEquals(DiagCode.STATE_CONFLICT, review.save(vault, first, moved, Hashing.sha256(doc).hex).errors.single().code)
        assertEquals(emptyList(), keyCalls)
    }

    @Test fun selectedAliasIsEncryptedPersistsAndCanBeCleared() {
        val vault = openVault()
        assertIs<Outcome.Success<Unit>>(vault.install(mutualTlsDocument()))
        val selection = vault.loadTlsSelection(first, route).valueOrNull()!!
        assertEquals(null, selection.alias)
        val alias = "системный-сертификат"
        assertIs<Outcome.Success<Unit>>(vault.saveTlsSelection(first, route, selection, alias))
        assertFalse(Files.readAllBytes(selectionFile()).toString(Charsets.UTF_8).contains(alias))
        val fresh = openVault()
        val selected = fresh.loadTlsSelection(first, route).valueOrNull()!!
        assertEquals(alias, selected.alias)
        assertEquals(DiagCode.STATE_CONFLICT,
            fresh.saveTlsSelection(first, route, selection, "outdated").errors.single().code)
        assertIs<Outcome.Success<Unit>>(fresh.saveTlsSelection(first, route, selected, null))
        assertEquals(null, openVault().loadTlsSelection(first, route).valueOrNull()!!.alias)
    }

    @Test fun latePickerCannotWriteAfterDocumentApprovalOrRouteChange() {
        val vault = openVault()
        val doc = mutualTlsDocument()
        assertIs<Outcome.Success<Unit>>(vault.install(doc))
        val previous = vault.loadTlsSelection(first, route).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(vault.saveTlsSelection(first, route, previous, "old"))
        assertIs<Outcome.Success<Unit>>(vault.install(doc))
        assertEquals(null, vault.loadTlsSelection(first, route).valueOrNull()!!.alias)
        assertEquals(DiagCode.STATE_CONFLICT,
            vault.saveTlsSelection(first, route, previous, "late").errors.single().code)
        val fresh = vault.loadTlsSelection(first, route).valueOrNull()!!
        assertEquals(DiagCode.STATE_CONFLICT,
            vault.saveTlsSelection(first, moved, fresh, "wrong-route").errors.single().code)
    }

    @Test fun selectionDoesNotUseLegacyTrustAndRejectsBadAliases() {
        val vault = openVault()
        assertIs<Outcome.Success<Unit>>(vault.install())
        assertEquals(DiagCode.OPERATION_NOT_ALLOWED, vault.loadTlsSelection(first, route).errors.single().code)
        assertIs<Outcome.Success<Unit>>(vault.install(mutualTlsDocument()))
        val sel = vault.loadTlsSelection(first, route).valueOrNull()!!
        for (alias in listOf("", " ", "line\nbreak", "я".repeat(257))) {
            assertEquals(DiagCode.VALUE_INVALID, vault.saveTlsSelection(first, route, sel, alias).errors.single().code)
        }
        assertFalse(Files.exists(selectionFile()))
    }

    @Test fun encryptedSelectionIsBoundToTargetAndCurrentDocumentRevision() {
        val vault = openVault()
        assertIs<Outcome.Success<Unit>>(vault.install(mutualTlsDocument()))
        val firstSelection = vault.loadTlsSelection(first, route).valueOrNull()!!
        assertIs<Outcome.Success<Unit>>(vault.saveTlsSelection(first, route, firstSelection, "first"))
        val doc = mutualTlsDocument(other)
        assertIs<Outcome.Success<Unit>>(vault.storeVerified(other, route, doc, Hashing.sha256(doc).hex))
        Files.copy(selectionFile(), selectionFile(other))
        assertEquals(DiagCode.STORAGE_CORRUPTED, vault.loadTlsSelection(other, route).errors.single().code)
        val oldSealed = Files.readAllBytes(selectionFile())
        assertIs<Outcome.Success<Unit>>(vault.install(mutualTlsDocument(endpoint = "https://new.example/attest")))
        Files.write(selectionFile(), oldSealed)
        assertEquals(null, vault.loadTlsSelection(first, route).valueOrNull()!!.alias)
    }

    @Test fun absentOrLostKeyDoesNotGenerateReplacementOnRead() {
        val vault = openVault()
        assertEquals(DiagCode.ENTITY_NOT_FOUND, vault.load(first, route).errors.single().code)
        assertEquals(emptyList(), keyCalls)
        assertIs<Outcome.Success<Unit>>(vault.install())
        key = null
        assertEquals(DiagCode.STORAGE_CORRUPTED, openVault().load(first, route).errors.single().code)
        assertEquals(listOf(true, false), keyCalls)
    }

    @Test fun wrongApprovalOrTargetDoesNotOverwriteTrust() {
        val vault = openVault()
        assertIs<Outcome.Success<Unit>>(vault.install())
        val previous = Files.readAllBytes(bundle()).toList()
        assertEquals(DiagCode.VALUE_INVALID, vault.storeVerified(first, route, document(), moved).errors.single().code)
        assertEquals(DiagCode.STATE_CONFLICT, vault.install(document(other)).errors.single().code)
        assertEquals(previous, Files.readAllBytes(bundle()).toList())
        assertEquals(listOf(true), keyCalls)
    }

    @Test fun rejectsFileCopiedBetweenTargetsAndModifiedBytes() {
        val vault = openVault()
        assertIs<Outcome.Success<Unit>>(vault.install())
        Files.copy(bundle(), bundle(other))
        assertEquals(DiagCode.STORAGE_CORRUPTED, vault.load(other, route).errors.single().code)
        val changed = Files.readAllBytes(bundle())
        changed[changed.lastIndex] = (changed.last().toInt() xor 1).toByte()
        Files.write(bundle(), changed)
        assertEquals(DiagCode.STORAGE_CORRUPTED, vault.load(first, route).errors.single().code)
    }

    @Test fun rejectsOversizedAndLinkedFileBeforeUsingKey() {
        val vault = openVault()
        Files.write(bundle(), ByteArray(5000))
        assertEquals(DiagCode.STORAGE_CORRUPTED, vault.load(first, route).errors.single().code)
        Files.delete(bundle())
        val foreign = dir.resolve("foreign")
        Files.write(foreign, byteArrayOf(1))
        Files.createSymbolicLink(bundle(), foreign)
        assertEquals(DiagCode.STORAGE_CORRUPTED, vault.load(first, route).errors.single().code)
        assertEquals(emptyList(), keyCalls)
    }
}

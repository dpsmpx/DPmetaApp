package com.dpsmpx.dpai.accounts

import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class AiAdmissionTest {
    private val id = IdKinds.ACCOUNT.trusted("acc_01J9ZQ3K8M7N6P5R4S3T2V1W0X")
    private val profile = ApiProfiles.form(id, "API", ProviderKind.ANTHROPIC, "", "model-a", null, false).valueOrNull()!!
    private val api = AiModelRef.api(profile)
    private val cli = AiModelRef.native(Executor.CLAUDE, "model-a")

    private fun gate(mode: AiMode = AiMode.SINGLE, allowed: List<AiModelRef> = listOf(api)) = AiAdmission().also {
        assertIs<Outcome.Success<*>>(it.configure("unconfigured", AiModePolicy(mode, allowed), true))
    }

    @Test fun allEntryPointsUseExactIdentityAndCannotChangeModeWhileBusy() {
        val g = gate()
        for (ref in listOf(cli, api.copy(model = "model-b"), api.copy(address = "https://other.example/v1"), AiModelRef(AiBackend.CLOUD_ROUTINE, null, id))) {
            assertIs<Outcome.Failure>(g.acquire("other", ref))
        }
        val permit = g.acquire("chat", api).valueOrNull()!!
        val before = g.snapshot()
        assertIs<Outcome.Failure>(g.acquire("completion", api))
        assertIs<Outcome.Failure>(g.configure(before.revision, null, true))
        assertEquals(before, g.snapshot())
        permit.release()
        assertIs<Outcome.Success<*>>(g.configure(before.revision, null, true))
    }

    @Test fun sequentialAdmissionIsAtomicAcrossThreads() {
        val g = gate(AiMode.MULTI_SEQUENTIAL, listOf(api, cli))
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val work = (1..8).map { n -> pool.submit<Outcome<AiAdmission.Permit>> {
                check(start.await(5, TimeUnit.SECONDS))
                g.acquire("$n", if (n % 2 == 0) api else cli)
            } }
            start.countDown()
            val results = work.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it.isSuccess })
            assertEquals(1, g.active())
            results.mapNotNull { it.valueOrNull() }.single().release()
            assertEquals(0, g.active())
        } finally { pool.shutdownNow() }
    }

    @Test fun durableIntentSurvivesRestartAndFailedPersistenceNeverPermitsLaunch() {
        var saved = AiRoutingState(AiModePolicy(AiMode.SINGLE, listOf(cli)))
        var fail = false
        val g = AiAdmission()
        g.install(Outcome.success(saved)) { next -> if (fail) Outcome.failure(DiagCode.STORAGE_IO_FAILED, "диск недоступен") else Outcome.success(Unit).also { saved = next } }
        fail = true
        assertIs<Outcome.Failure>(g.acquire("native", cli))
        assertEquals(0, g.active())
        fail = false
        assertIs<Outcome.Success<*>>(g.acquire("native", cli))
        val restored = AiAdmission()
        restored.install(AiRoutingState.read(saved.json())) { Outcome.success(Unit) }
        assertIs<Outcome.Failure>(restored.acquire("new", cli))
        assertIs<Outcome.Failure>(restored.configure(saved.revision, null, true))
        fail = true
        assertIs<Outcome.Failure>(g.release("native"))
        assertEquals(1, g.active())
        restored.release("native")
        assertIs<Outcome.Success<*>>(restored.acquire("new", cli))
    }

    @Test fun strictCodecAndUnreadableDocumentFailClosed() {
        val state = AiRoutingState(AiModePolicy(AiMode.SINGLE, listOf(cli)), listOf(AiReservation("session", cli)))
        assertEquals(state, AiRoutingState.read(state.json()).valueOrNull())
        val bad = JsonObject(state.json().fields + ("version" to JsonNumber.of(2)))
        val g = AiAdmission()
        g.install(AiRoutingState.read(bad)) { Outcome.success(Unit) }
        assertIs<Outcome.Failure>(g.acquire("chat", api))
        assertIs<Outcome.Failure>(g.configure("unconfigured", null, true))
        assertNull(g.snapshot().policy)
    }

    @Test fun preparationBlocksApiAndModeChangeUntilPromotedOrAbandoned() {
        val g = gate(AiMode.MULTI_SEQUENTIAL, listOf(api, cli))
        val target = IdKinds.TARGET.trusted("tgt_01J9ZQ3K8M7N6P5R4S3T2V1W0X")
        assertIs<Outcome.Success<*>>(g.prepareNative("session", cli, target))
        assertEquals(1, g.active())
        assertEquals(emptyList(), g.snapshot().pending)
        assertIs<Outcome.Failure>(g.acquire("chat", api))
        assertIs<Outcome.Failure>(g.configure(g.snapshot().revision, null, true))
        assertIs<Outcome.Failure>(g.acquireNativeTurn("session", cli.copy(model = "other"), target, 1, "a".repeat(64)))
        assertIs<Outcome.Failure>(g.acquireNativeTurn("session", cli, target, 2, "a".repeat(64)))
        val permit = g.acquireNativeTurn("session", cli, target, 1, "a".repeat(64)).valueOrNull()!!
        assertEquals(1, g.active())
        assertEquals("session", g.snapshot().pending.single().owner)
        g.abandonPreparation("session")
        assertEquals(1, g.active(), "finally не освобождает долговечный резерв")
        assertIs<Outcome.Failure>(g.acquire("chat", api))
        permit.release()
        assertEquals(0, g.active())
        assertIs<Outcome.Success<*>>(g.prepareNative("another", cli, target))
        g.abandonPreparation("another")
        assertIs<Outcome.Success<*>>(g.acquire("chat", api))
    }

    @Test fun strictEnvironmentFingerprintSurvivesPromotionAndRestart() {
        val target = IdKinds.TARGET.trusted("tgt_01J9ZQ3K8M7N6P5R4S3T2V1W0X")
        val location = "a".repeat(64)
        val fingerprint = "b".repeat(64)
        val g = gate(AiMode.SINGLE, listOf(cli))
        assertIs<Outcome.Success<*>>(g.prepareNative("session", cli, target, environmentFingerprint = fingerprint))
        assertIs<Outcome.Failure>(g.checkNativeEnvironment("session"))
        assertIs<Outcome.Failure>(g.acquireNativeTurn("session", cli, target, 1, location))
        assertIs<Outcome.Failure>(g.acquireNativeTurn("session", cli, target, 1, location, "c".repeat(64)))
        assertEquals(1, g.active())
        assertEquals(emptyList(), g.snapshot().pending)
        assertIs<Outcome.Success<*>>(g.acquireNativeTurn("session", cli, target, 1, location, fingerprint))
        val saved = g.snapshot()
        assertEquals(fingerprint, saved.pending.single().environmentFingerprint)
        val restored = AiAdmission()
        restored.install(AiRoutingState.read(saved.json())) { Outcome.success(Unit) }
        assertEquals(saved, restored.snapshot())
        assertIs<Outcome.Failure>(restored.recover("session", cli, target, location))
        assertIs<Outcome.Failure>(restored.recover("session", cli, target, location, "c".repeat(64)))
        assertIs<Outcome.Success<*>>(restored.recover("session", cli, target, location, fingerprint))
        assertEquals(saved, restored.snapshot())
        assertIs<Outcome.Failure>(restored.recover("missing", cli, target, location, fingerprint))
    }

    @Test fun malformedEnvironmentFingerprintAndMissingStrictPreparationFailClosed() {
        val target = IdKinds.TARGET.trusted("tgt_01J9ZQ3K8M7N6P5R4S3T2V1W0X")
        val g = gate(AiMode.SINGLE, listOf(cli))
        assertIs<Outcome.Failure>(g.prepareNative("session", cli, target, environmentFingerprint = "invalid"))
        assertIs<Outcome.Failure>(g.acquireNativeTurn("session", cli, target, 1, "a".repeat(64), "b".repeat(64)))
        assertIs<Outcome.Failure>(AiAdmission(installed = false).prepareNative("session", cli, target, environmentFingerprint = "b".repeat(64)))
        assertEquals(0, g.active())
        val valid = AiRoutingState(pending = listOf(AiReservation("session", cli, target, turn = 1,
            location = "a".repeat(64), environmentFingerprint = "b".repeat(64))))
        val row = (valid.json()["pending"] as com.dpsmpx.dpai.core.serialization.JsonArray).items.single() as JsonObject
        for (invalid in listOf(com.dpsmpx.dpai.core.serialization.JsonNull, com.dpsmpx.dpai.core.serialization.JsonString("bad"))) {
            val changed = JsonObject(row.fields + ("environment" to invalid))
            val bad = JsonObject(valid.json().fields + ("pending" to com.dpsmpx.dpai.core.serialization.JsonArray(listOf(changed))))
            assertIs<Outcome.Failure>(AiRoutingState.read(bad))
        }
    }

    @Test fun failedPromotionDoesNotLaunchAndCleanupReleasesOnlyPreparation() {
        val initial = AiRoutingState(AiModePolicy(AiMode.MULTI_SEQUENTIAL, listOf(api, cli)))
        val g = AiAdmission()
        g.install(Outcome.success(initial)) { Outcome.failure(DiagCode.STORAGE_IO_FAILED, "disk") }
        val target = IdKinds.TARGET.trusted("tgt_01J9ZQ3K8M7N6P5R4S3T2V1W0X")
        assertIs<Outcome.Success<*>>(g.prepareNative("session", cli, target))
        assertIs<Outcome.Failure>(g.acquireNativeTurn("session", cli, target, 1, "a".repeat(64)))
        assertEquals(1, g.active())
        assertEquals(initial, g.snapshot())
        g.abandonPreparation("session")
        assertEquals(0, g.active())
        assertIs<Outcome.Success<*>>(g.acquire("chat", api))
    }

    @Test fun preparationAndApiCompeteUnderTheSameLock() {
        val g = gate(AiMode.MULTI_SEQUENTIAL, listOf(api, cli))
        val target = IdKinds.TARGET.trusted("tgt_01J9ZQ3K8M7N6P5R4S3T2V1W0X")
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val a = pool.submit<Boolean> { check(start.await(5, TimeUnit.SECONDS)); g.prepareNative("session", cli, target).isSuccess }
            val b = pool.submit<Boolean> { check(start.await(5, TimeUnit.SECONDS)); g.acquire("chat", api).isSuccess }
            start.countDown()
            assertEquals(1, listOf(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)).count { it })
            assertEquals(1, g.active())
        } finally { pool.shutdownNow() }
    }

    @Test fun preparedApiCannotBeClaimedByAnotherGateOrReleasedByOldHandle() {
        val g = gate(AiMode.MULTI_SEQUENTIAL, listOf(api, cli))
        val other = gate(AiMode.MULTI_SEQUENTIAL, listOf(api, cli))
        val prepared = g.prepareApi("task", api).valueOrNull()!!
        assertIs<Outcome.Failure>(other.acceptApi(prepared, api))
        assertIs<Outcome.Failure>(g.acquire("native", cli))
        assertIs<Outcome.Failure>(g.acceptApi(prepared, api.copy(model = "other")))
        assertEquals(1, g.active())
        val permit = g.acceptApi(prepared, api).valueOrNull()!!
        prepared.close()
        assertEquals(1, g.active())
        assertIs<Outcome.Failure>(g.acceptApi(prepared, api))
        permit.release()
        assertEquals(0, g.active())
        assertIs<Outcome.Failure>(AiAdmission().prepareApi("task", api))
    }

    @Test fun repeatedOldApiPermitReleaseCannotReleaseNewCallOfSameOwner() {
        val g = gate()
        val old = g.acquire("chat", api).valueOrNull()!!
        assertIs<Outcome.Success<*>>(old.release())
        val next = g.acquire("chat", api).valueOrNull()!!
        assertIs<Outcome.Success<*>>(old.release())
        assertEquals(1, g.active())
        assertIs<Outcome.Failure>(g.acquire("other", api))
        assertIs<Outcome.Success<*>>(next.release())
        assertEquals(0, g.active())
    }

    @Test fun oldCliPermitAndOldReconciliationCannotReleaseLaterTurn() {
        val g = gate(AiMode.SINGLE, listOf(cli))
        val target = IdKinds.TARGET.trusted("tgt_01J9ZQ3K8M7N6P5R4S3T2V1W0X")
        val location = "a".repeat(64)
        val old = g.acquireNativeTurn("session", cli, target, 1, location).valueOrNull()!!
        val observed = g.snapshot().pending.single()
        assertIs<Outcome.Success<*>>(g.release(observed))
        val next = g.acquireNativeTurn("session", cli, target, 2, location).valueOrNull()!!
        assertIs<Outcome.Failure>(g.release(observed))
        assertIs<Outcome.Success<*>>(old.release())
        assertEquals(2, g.snapshot().pending.single().turn)
        assertIs<Outcome.Success<*>>(next.release())
        assertEquals(0, g.active())
    }

    @Test fun failedDurableReleaseCanBeRetriedBySamePermit() {
        val g = AiAdmission()
        var fail = false
        g.install(Outcome.success(AiRoutingState(AiModePolicy(AiMode.SINGLE, listOf(cli))))) {
            if (fail) Outcome.failure(DiagCode.STORAGE_IO_FAILED, "disk") else Outcome.success(Unit)
        }
        val permit = g.acquire("session", cli).valueOrNull()!!
        fail = true
        assertIs<Outcome.Failure>(permit.release())
        assertEquals(1, g.active())
        fail = false
        assertIs<Outcome.Success<*>>(permit.release())
        assertEquals(0, g.active())
    }

    @Test fun recoveryChecksBackendAndKnownModelButAllowsUnknownCliModel() {
        val target = IdKinds.TARGET.trusted("tgt_01J9ZQ3K8M7N6P5R4S3T2V1W0X")
        val location = "a".repeat(64)
        val g = gate(AiMode.SINGLE, listOf(cli))
        g.acquireNativeTurn("session", cli, target, 1, location).valueOrNull()!!
        val before = g.snapshot()
        assertIs<Outcome.Success<*>>(g.recover("session", cli.copy(model = null), target, location))
        assertIs<Outcome.Failure>(g.recover("session", cli.copy(model = "other"), target, location))
        assertIs<Outcome.Failure>(g.recover("session", AiModelRef.native(Executor.CODEX, null), target, location))
        assertIs<Outcome.Failure>(g.recover("session", api, target, location))
        assertIs<Outcome.Failure>(g.recover("session", cli, target, "b".repeat(64)))
        assertEquals(before, g.snapshot())
    }

    @Test fun cloudReferenceIsWriteOnceAndOnlyForExistingCloudIntent() {
        val g = AiAdmission()
        val cloud = AiModelRef(AiBackend.CLOUD_ROUTINE, null, id)
        assertIs<Outcome.Failure>(g.cloudReference("missing", "https://claude.ai/code/one"))
        g.acquire("native", cli).valueOrNull()!!
        assertIs<Outcome.Failure>(g.cloudReference("native", "https://claude.ai/code/one"))
        g.acquire("cloud", cloud).valueOrNull()!!
        val reference = "https://claude.ai/code/one"
        assertIs<Outcome.Success<*>>(g.cloudReference("cloud", reference))
        assertIs<Outcome.Success<*>>(g.cloudReference("cloud", reference))
        val before = g.snapshot()
        assertIs<Outcome.Failure>(g.cloudReference("cloud", "https://claude.ai/code/two"))
        assertEquals(before, g.snapshot())
        assertEquals(reference, g.snapshot().pending.last().reference)
    }

    @Test fun legacyCallsRemainVisibleForLaterActivation() {
        val g = AiAdmission()
        val permit = g.acquire("chat", api).valueOrNull()!!
        assertIs<Outcome.Failure>(g.configure("unconfigured", AiModePolicy(AiMode.SINGLE, listOf(api)), true))
        permit.release()
        assertIs<Outcome.Failure>(g.configure("unconfigured", AiModePolicy(AiMode.SINGLE, listOf(api)), false))
    }
}

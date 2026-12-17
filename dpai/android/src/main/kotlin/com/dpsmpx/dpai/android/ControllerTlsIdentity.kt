package com.dpsmpx.dpai.android

import android.content.Context
import android.os.Looper
import android.security.KeyChain
import android.security.KeyChainException
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.orchestrator.RunnerControllerClientIdentity
import com.dpsmpx.dpai.orchestrator.RunnerControllerTrust
import java.security.cert.CertificateException

/** Вызов только с фонового потока и только с alias, который уже выбрал оператор. */
internal fun loadControllerTlsIdentity(
    context: Context,
    trust: RunnerControllerTrust,
    approvedAlias: String,
): Outcome<RunnerControllerClientIdentity> {
    if (Looper.myLooper() == Looper.getMainLooper() || approvedAlias.isBlank()) return controllerIdentityUnavailable()
    val expected = trust.tlsClientFingerprint ?: return controllerIdentityUnavailable()
    val app = context.applicationContext
    return try {
        val chain = KeyChain.getCertificateChain(app, approvedAlias) ?: return controllerIdentityUnavailable()
        val leaf = chain.firstOrNull() ?: return controllerIdentityUnavailable()
        if (Hashing.sha256(leaf.encoded).hex != expected) return controllerIdentityUnavailable()
        leaf.checkValidity()
        val key = KeyChain.getPrivateKey(app, approvedAlias) ?: return controllerIdentityUnavailable()
        if (key.algorithm !in setOf("EC", "RSA") || key.algorithm != leaf.publicKey.algorithm) return controllerIdentityUnavailable()
        Outcome.success(RunnerControllerClientIdentity(key, chain))
    } catch (_: KeyChainException) {
        controllerIdentityUnavailable()
    } catch (_: CertificateException) {
        controllerIdentityUnavailable()
    } catch (_: SecurityException) {
        controllerIdentityUnavailable()
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        controllerIdentityUnavailable()
    }
}

private fun controllerIdentityUnavailable() =
    Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "клиентский сертификат контроллера CLI недоступен")

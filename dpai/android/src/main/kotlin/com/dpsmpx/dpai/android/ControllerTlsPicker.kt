package com.dpsmpx.dpai.android

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.security.KeyChain
import android.security.KeyChainAliasCallback
import androidx.core.net.toUri
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome

/** Только из нажатия пользователя, для уже подтверждённого адреса. Сеть не открывается. */
internal fun chooseControllerCertificate(
    context: Context,
    selection: ControllerTlsSelection,
    onAlias: (String?) -> Unit,
): Outcome<Unit> {
    val activity = context.activityForCertificate() ?: return pickerUnavailable()
    if (activity.isFinishing || activity.isDestroyed) return pickerUnavailable()
    return try {
        KeyChain.choosePrivateKeyAlias(
            activity, KeyChainAliasCallback { alias -> onAlias(alias) }, arrayOf("EC", "RSA"),
            null, selection.trust.controllerEndpoint.toUri(), null,
        )
        Outcome.success(Unit)
    } catch (_: RuntimeException) {
        pickerUnavailable()
    }
}

private tailrec fun Context.activityForCertificate(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activityForCertificate()
    else -> null
}

private fun pickerUnavailable() =
    Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "не удалось открыть системный выбор сертификата")

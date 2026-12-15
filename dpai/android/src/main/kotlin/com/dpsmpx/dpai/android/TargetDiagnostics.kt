package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.core.text.Words
import com.dpsmpx.dpai.ui.CheckLine
import com.dpsmpx.dpai.ui.TargetEntry
import com.dpsmpx.dpai.ui.TargetScreens
import com.dpsmpx.dpai.ui.Tone

/** Вызывается вне главного потока; наблюдение не является допуском исполнения. */
internal fun targetDoctor(context: android.content.Context, controller: Controller, t: TargetEntry): List<CheckLine> {
    // «В приложении» — агентом процесса; Linux не установлен — причина, а не отказ SSH.
    val inApp = if (t.inApp) com.dpsmpx.dpai.android.linux.LinuxSetup.agentHost(context, controller.version) else null
    return if (t.inApp && inApp == null) {
        listOf(CheckLine("агент", "Linux в приложении не установлен — «Linux в приложении» на этой вкладке", Tone.WARNING))
    } else {
        TargetScreens.doctor(controller.doctor(t, inApp))
    }
}

/** Проверка входа и чтение того же снимка слотов после неё. */
internal fun targetLoginDiagnostics(model: DemoModel, t: TargetEntry, login: String): List<CheckLine> {
    model.probe(t.id)
    return model.slotsOf(t.id).map { sl ->
        val ok = sl.state == com.dpsmpx.dpai.core.state.AccountState.AVAILABLE || sl.state == com.dpsmpx.dpai.core.state.AccountState.BUSY
        CheckLine(login, "слот ${sl.configDir.substringAfterLast('/')}: ${Words.account(sl.state.name)}", if (ok) Tone.DONE else Tone.WARNING)
    }.ifEmpty {
        val how = if (t.executor == com.dpsmpx.dpai.core.ids.Executor.CLAUDE) "«Терминал ▾» → «Claude в терминале» → /login" else "«Терминал ▾» → «Войти в ${t.executor.title}»"
        listOf(CheckLine(login, "слота нет: войдите в каталоге слота ($how) и проверьте снова", Tone.WARNING))
    }
}

@Composable
internal fun TargetCheckRow(c: CheckLine) {
    // Состояние — и знаком, а не только цветом (AI:A-12): «✓», «!», «✕».
    val mark = when (c.tone) {
        Tone.DONE -> "✓ "
        Tone.WARNING -> "! "
        Tone.ERROR -> "✕ "
        Tone.ACTIVE, Tone.NEUTRAL -> ""
    }
    Row(Modifier.padding(vertical = 2.dp)) {
        Text(mark + c.name, Modifier.weight(0.35f), color = toneColor(c.tone), style = MaterialTheme.typography.labelMedium)
        Text(c.detail, Modifier.weight(0.65f), style = MaterialTheme.typography.bodySmall)
    }
}

package com.dpsmpx.dpai.android

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import com.dpsmpx.dpai.ui.Tone

/**
 * Цвет состояния — один на все экраны «AI» и пульт (DPmetaApp:D-74, AI:A-12):
 * «готово», «предупреждение» и «ошибка» — смысловые цвета `AppPalette` с
 * контрастом не ниже 4,5 : 1 на обеих темах, а не оттенок обоев.
 */
@Composable
internal fun toneColor(t: Tone): Color {
    val dark = appDark()
    fun of(role: com.dpsmpx.dpai.ui.AppPalette.Role) = Color(com.dpsmpx.dpai.ui.AppPalette.semantic(role, dark))
    return when (t) {
        Tone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
        // «В работе» — смысловой синий, а не акцент обоев (D-74): не тревога и не «готово».
        Tone.ACTIVE -> of(com.dpsmpx.dpai.ui.AppPalette.Role.NEUTRAL)
        Tone.WARNING -> of(com.dpsmpx.dpai.ui.AppPalette.Role.WARNING)
        Tone.ERROR -> of(com.dpsmpx.dpai.ui.AppPalette.Role.ERROR)
        Tone.DONE -> of(com.dpsmpx.dpai.ui.AppPalette.Role.DONE)
    }
}

/** Выбор из вариантов (AI:A-9, A-10): «Подпись: выбранное ▾», меню — по касанию. */
@Composable
internal fun Pick(label: String, current: String, options: List<Pair<String, String>>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        androidx.compose.material3.OutlinedButton(onClick = { open = true }) { Text("$label: $current ▾", maxLines = 1) }
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((value, title) in options) androidx.compose.material3.DropdownMenuItem(text = { Text(title) }, onClick = { open = false; onPick(value) })
        }
    }
}

/** Место под плавающей кнопкой «Новая задача» внизу списков (AI:A-6). */
internal val FAB_ROOM = 88.dp

/**
 * Подпись значка — долгим нажатием (D-112): подсказка Material 3 над значком;
 * касание проходит к самому значку.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Labeled(label: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    androidx.compose.material3.TooltipBox(
        positionProvider = androidx.compose.material3.TooltipDefaults.rememberTooltipPositionProvider(androidx.compose.material3.TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = androidx.compose.material3.rememberTooltipState(),
        modifier = modifier,
        content = content,
    )
}

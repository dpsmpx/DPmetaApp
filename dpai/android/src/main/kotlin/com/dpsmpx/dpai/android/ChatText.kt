package com.dpsmpx.dpai.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString

/** Единая обработка ссылок всех чатов, D-226. */
@Composable
internal fun rememberLinkTap(): (String) -> Unit = com.dpsmpx.dpai.chatui.rememberLinkTap()

internal fun annotated(r: com.dpsmpx.dpai.ui.Rendered, code: Color, link: Color, onLink: ((String) -> Unit)? = null): AnnotatedString =
    com.dpsmpx.dpai.chatui.annotated(r, code, link, onLink)

package com.dpsmpx.dpai.ui

/** Диктовка дописывает фразу к черновику и сохраняет его форматирование. */
fun appendDictation(draft: String, transcript: String): String {
    val phrase = transcript.trim()
    if (phrase.isEmpty()) return draft
    val separator = if (draft.isEmpty() || draft.last().isWhitespace()) "" else " "
    return draft + separator + phrase
}

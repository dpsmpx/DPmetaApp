package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.files.FileNames

/** Ссылки на файлы проекта в ответе модели. Markdown исключает примеры внутри кода. */
object ChatArtifacts {
    const val MAX_LINKS = 8
    private const val PREFIX = "artifact:"

    fun paths(rendered: Rendered): List<String> = rendered.marks.asSequence()
        .filter { it.style == MarkStyle.LINK }
        .mapNotNull { it.url?.takeIf { url -> url.startsWith(PREFIX) }?.removePrefix(PREFIX) }
        .filter(::allowedPath)
        .distinct()
        .take(MAX_LINKS)
        .toList()

    fun allowedPath(path: String): Boolean = path.length <= 1024 &&
        path.none { it in "%?#<>" } && FileNames.pathValid(path) && !ApiProjectFiles.hidden(path)
}

package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.core.git.RepoRef
import com.dpsmpx.dpai.core.result.Outcome

/** Только для выбора человеком. Список аккаунта и его ключ не входят в инструменты модели. */
interface ChatRepositories {
    data class Row(val repo: RepoRef, val private: Boolean, val archived: Boolean)

    fun list(): Outcome<List<Row>>
    fun open(repo: RepoRef, active: () -> Boolean): Outcome<ApiQuickStart.Clone>

    companion object {
        /** Также принимает точное имя из ссылки, даже за пределами страниц каталога. */
        fun exact(input: String): RepoRef? {
            val value = input.trim()
            return RepoRef.parse(value).valueOrNull()
                ?: value.takeIf { it.startsWith("https://", ignoreCase = true) }?.let(RepoRef::fromGitHubOrigin)
        }

        fun filter(rows: List<Row>, query: String): List<Row> {
            val text = exact(query)?.toString() ?: query.trim()
            return rows.filter { it.repo.toString().contains(text, ignoreCase = true) }
                .sortedByDescending { it.repo.toString().equals(text, ignoreCase = true) }
        }
    }
}

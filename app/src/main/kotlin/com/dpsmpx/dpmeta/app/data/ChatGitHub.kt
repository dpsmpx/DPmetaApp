package com.dpsmpx.dpmeta.app.data

import android.content.Context
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.git.GitNames
import com.dpsmpx.dpai.core.git.RepoRef
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpai.ui.ProjectEntry
import com.dpsmpx.dpmeta.app.PultActivity
import com.dpsmpx.dpmeta.app.screens.CommandActions
import com.dpsmpx.dpmeta.git.Clones
import com.dpsmpx.dpmeta.github.GitHub
import com.dpsmpx.dpmeta.github.GitHubWrite
import com.dpsmpx.dpmeta.net.Net
import com.dpsmpx.dpmeta.net.UrlTransport
import java.io.File

/** Ветка и адрес поступают только из привязки проекта. Секрет остаётся у транспорта пульта. */
object ChatGitHub {
    fun run(context: Context, project: ProjectEntry, fetch: Boolean, active: () -> Boolean): Outcome<JsonObject> {
        val token = AiGitHub.account() ?: return Outcome.failure(DiagCode.GITHUB_AUTH_EXPIRED, "Откройте доступ к GitHub для ИИ в секретах приложения")
        val root = File(context.filesDir, PultActivity.CLONES_DIR)
        val name = project.root.trimEnd('/').removePrefix(CommandActions.GUEST_ROOT + "/")
        if (project.root.trimEnd('/') != CommandActions.GUEST_ROOT + "/" + name || RepoRef.parse(name) is Outcome.Failure)
            return Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "Нужен клон Linux в ~/projects/владелец/репозиторий")
        val clones = Clones(root, Clones.allowList())
        val git = File(clones.dir(name), ".git")
        fun allowed() = active() && AiGitHub.account() === token && runCatching {
            git.isDirectory && git.canonicalFile == File(root.absoluteFile, "$name/.git")
        }.getOrDefault(false)
        val transport = UrlTransport()
        val net = Net(com.dpsmpx.dpmeta.net.Transport { request ->
            if (allowed()) transport.send(request) else Outcome.failure(DiagCode.OPERATION_NOT_ALLOWED, "Доступ к GitHub отозван")
        })
        return inspect(clones, name, project.integrationBranch, token, net, fetch, ::allowed)
    }

    internal fun inspect(clones: Clones, name: String, branch: String, token: Secret, net: Net,
        fetch: Boolean, active: () -> Boolean): Outcome<JsonObject> {
        val repo = RepoRef.parse(name).valueOrNull()
            ?: return Outcome.failure(DiagCode.VALUE_INVALID, "Некорректное имя проекта")
        fun bound() = active() && clones.githubOrigin(name).valueOrNull()?.toString()?.equals(name, true) == true
        fun changed() = Outcome.failure(DiagCode.STATE_CONFLICT, "Проверьте доступ GitHub для ИИ и совпадение origin с каталогом проекта")
        if (!GitNames.cliBranch(branch) || !bound()) return changed()
        val before = when (val r = clones.worktree(name)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
        if (fetch) {
            if (!bound()) return changed()
            val result = clones.fetchBranch(name, Clones.github(name), branch, token)
            if (result is Outcome.Failure) return result
            if (!bound()) return changed()
            return Outcome.success(JsonObject.of("operation" to json("FETCH"), "repo" to json(name),
                "ref" to json("origin/$branch"), "sha" to json(requireNotNull(result.valueOrNull())),
                "workingTreeUpdated" to json(false), "next" to json("get_github_status")))
        }
        val head = GitHubWrite(net, token).branch(repo, branch)
        if (!bound()) return changed()
        val pulls = GitHub(net, token).pulls(repo)
        if (!bound() || clones.worktree(name).valueOrNull() != before) return changed()
        if (head is Outcome.Failure && pulls is Outcome.Failure) return head
        val remote = head.valueOrNull()?.sha
        val local = before.sha
        val distance = if (remote != null && local != null) clones.distance(name, local, remote).valueOrNull() else null
        val open = pulls.valueOrNull()?.value
        return Outcome.success(JsonObject.of("basis" to json("LIVE_GITHUB"), "repo" to json(name),
            "localBranch" to (before.branch?.let(::json) ?: JsonNull), "localHead" to (local?.let(::json) ?: JsonNull),
            "cachedOriginOfLocalBranch" to (before.upstream?.let(::json) ?: JsonNull),
            "remoteBranch" to json(branch), "remoteHead" to (remote?.let(::json) ?: JsonNull),
            "branchError" to (head.errors.firstOrNull()?.let { json(it.code.name) } ?: JsonNull),
            "localAhead" to (distance?.let { json(it.ahead) } ?: JsonNull),
            "localBehind" to (distance?.let { json(it.behind) } ?: JsonNull),
            "openPullCount" to (open?.let { json(it.size) } ?: JsonNull),
            "pullsError" to (pulls.errors.firstOrNull()?.let { json(it.code.name) } ?: JsonNull),
            "openPulls" to (open?.let { rows -> JsonArray(rows.take(50).map {
                JsonObject.of("number" to json(it.number), "head" to json(it.head.take(160)), "draft" to json(it.draft))
            }) } ?: JsonNull),
            "pullsTruncated" to json((open?.size ?: 0) > 50),
            "note" to json("Сравнение коммитов HEAD с GitHub/$branch. Рабочие файлы проверяйте git status -sb. Если счётчики неизвестны, выполните fetch_github и повторите проверку.")))
    }
}

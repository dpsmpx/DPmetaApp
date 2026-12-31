package com.dpsmpx.dpmeta.app.data

import android.content.Context
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Secret
import com.dpsmpx.dpai.core.git.GitNames
import com.dpsmpx.dpai.core.git.RepoRef
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.storage.vfs.NioVfs
import com.dpsmpx.dpai.ui.ApiQuickStart
import com.dpsmpx.dpai.ui.ChatRepositories
import com.dpsmpx.dpmeta.app.PultActivity
import com.dpsmpx.dpmeta.git.Clones
import com.dpsmpx.dpmeta.github.GitHub
import com.dpsmpx.dpmeta.metrics.Rules
import com.dpsmpx.dpmeta.net.Net
import com.dpsmpx.dpmeta.net.UrlTransport
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption

/** Выбор пользователя в чате. Отдельный грант «Давать ИИ» здесь не читается и не выдаётся. */
class ChatRepositorySource internal constructor(
    private val root: File,
    private val staging: File,
    private val load: () -> Outcome<Secret?>,
    private val github: (Secret) -> GitHub,
    private val download: (Clones, String, Secret) -> Outcome<Clones.Report>,
) : ChatRepositories {
    companion object {
        fun create(context: Context): ChatRepositories {
            val files = context.filesDir
            val store = SecretStore(NioVfs(context.noBackupFilesDir.toPath().resolve("dpmeta")))
            return ChatRepositorySource(File(files, PultActivity.CLONES_DIR), context.cacheDir,
                store::load, { GitHub(Net(UrlTransport()), it) }) { clones, name, token ->
                clones.sync(name, Clones.github(name), token, Rules::isExcludedBranch)
            }
        }
    }

    private fun <T> account(action: (Secret, () -> Boolean) -> Outcome<T>): Outcome<T> = try {
        // Удаление и замена токена отзывают поколение, в том числе во время загрузки.
        val version = AiGitHub.request()
        fun current() = version == AiGitHub.request()
        load().then { token ->
            when {
                token == null -> Outcome.failure(DiagCode.GITHUB_AUTH_EXPIRED, "Подключите GitHub в пульте студии")
                !current() -> changed()
                else -> action(token, ::current).takeIf { current() } ?: changed()
            }
        }
    } catch (_: IOException) {
        Outcome.failure(DiagCode.STORAGE_IO_FAILED, "Не удалось прочитать или сохранить проект. Проверьте место на устройстве")
    }

    private fun changed() = Outcome.failure(DiagCode.STATE_CONFLICT, "Аккаунт или каталог проекта изменился. Обновите список")

    override fun list(): Outcome<List<ChatRepositories.Row>> = account { token, _ ->
        github(token).repos().map { repos -> repos.map { ChatRepositories.Row(it.slug, it.private, it.archived) } }
    }

    override fun open(repo: RepoRef, active: () -> Boolean): Outcome<ApiQuickStart.Clone> =
        PultRepository.withCloneReservation {
            account { token, current -> prepare(repo, token) { active() && current() } }
        }

    private fun prepare(repo: RepoRef, token: Secret, active: () -> Boolean): Outcome<ApiQuickStart.Clone> {
        if (!active() || root.canonicalFile != root.absoluteFile) return changed()
        if (repo.name.startsWith('.') && !repo.name.equals(".github", true))
            return Outcome.failure(DiagCode.VALUE_INVALID, "Скрытый каталог нельзя использовать как рабочий проект")
        // Сохраняем написание уже имеющегося каталога, даже если на GitHub сменили регистр.
        fun child(parent: File, name: String): File? {
            val matches = parent.listFiles()?.filter { it.name.equals(name, true) }.orEmpty()
            if (matches.size > 1) return null
            return (matches.singleOrNull() ?: File(parent, name)).takeIf {
                !Files.isSymbolicLink(it.toPath()) && it.canonicalFile == it.absoluteFile
            }
        }
        val owner = child(root, repo.owner) ?: return changed()
        val dest = child(owner, repo.name) ?: return changed()
        val key = "${owner.name}/${dest.name}"
        if (Files.exists(dest.toPath(), LinkOption.NOFOLLOW_LINKS)) return inspect(root, key)
        val size = when (val r = github(token).repoSize(repo)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        val room = PultRepository.spaceCheck(key, PultRepository.cloneNeed(size))
        if (room is Outcome.Failure) return room
        if (!active()) return changed()
        // Временная копия находится вне гостевого Linux. Никакого fetch или замены чужой папки.
        val temp = Files.createTempDirectory(staging.toPath(), "chat-repo-").toFile()
        try {
            val clones = Clones(temp, Clones.allowList())
            val result = download(clones, key, token)
            if (result is Outcome.Failure) return result
            val verified = inspect(temp, key)
            if (verified is Outcome.Failure) return verified
            if (!active() || child(root, repo.owner) != owner) return changed()
            Files.createDirectories(owner.toPath())
            if (child(owner, repo.name) != dest || !active()) return changed()
            Files.move(clones.dir(key).toPath(), dest.toPath())
            return inspect(root, key)
        } finally {
            Clones.deleteTree(temp)
        }
    }

    private fun inspect(parent: File, key: String): Outcome<ApiQuickStart.Clone> {
        val clones = Clones(parent, Clones.allowList())
        val git = clones.dir(key).resolve(".git")
        if (!git.isDirectory || git.canonicalFile != git.absoluteFile ||
            !listOf("config", "HEAD").all { git.resolve(it).let { f -> f.isFile && !Files.isSymbolicLink(f.toPath()) } } ||
            clones.githubOrigin(key).valueOrNull()?.toString()?.equals(key, true) != true)
            return Outcome.failure(DiagCode.STATE_CONFLICT, "Папка $key занята или origin не совпадает. Файлы оставлены без изменений")
        val branch = clones.worktree(key).valueOrNull()?.branch?.takeIf(GitNames::cliBranch)
            ?: return Outcome.failure(DiagCode.STATE_CONFLICT, "В $key нет активной ветки. Выберите ветку в Git")
        return Outcome.success(ApiQuickStart.Clone(key, branch))
    }
}

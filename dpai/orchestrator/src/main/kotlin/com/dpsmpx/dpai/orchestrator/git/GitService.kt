package com.dpsmpx.dpai.orchestrator.git

import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.ids.SessionId
import com.dpsmpx.dpai.core.ids.WorktreeId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.execution.process.Completed
import com.dpsmpx.dpai.execution.process.ProcessHost
import com.dpsmpx.dpai.execution.process.ProcessSpec
import com.dpsmpx.dpai.execution.process.run
import com.dpsmpx.dpai.git.GitCommands
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.git.GitStatus
import com.dpsmpx.dpai.git.Worktrees
import com.dpsmpx.dpai.git.WorktreesState
import com.dpsmpx.dpai.security.Approval
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Git на target (ТЗ, §29–§31, §70): команды строит [GitCommands],
 * исполняет [host] — локальный или SSH (`git -C <дерево>`, рабочий
 * каталог процесса не нужен). Изменяющая операция — только от владельца
 * дерева ([Worktrees.checkWriter]); разрушительная — только с одобрением.
 */
class GitService(private val host: ProcessHost, private val commands: GitCommands, private val clock: Clock, private val timeout: Duration = 5.minutes) {
    /** Операция над деревом по пути; ненулевой код Git — `GIT_COMMAND_FAILED` с хвостом stderr. */
    fun run(op: GitOp, path: String, args: List<String> = emptyList(), approval: Approval? = null, maxStdoutChars: Int = 1024 * 1024,
        allowTruncated: Boolean = false, timeoutOverride: Duration? = null): Outcome<Completed> =
        commands.argv(op, path, args, clock.now(), approval).then { argv ->
            host.run(ProcessSpec(argv, stdin = when (op) { GitOp.COMMIT -> args.single(); GitOp.API_COMMIT_TREE -> args.last(); else -> null }), timeoutOverride ?: timeout, maxStdoutChars = maxStdoutChars).then { done ->
                if (done.truncated && !op.writes && !allowTruncated) {
                    // Частичный diff/log не доказывает, что ревью увидело все изменения (O-05).
                    Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, "вывод Git больше предела; полный результат неизвестен", path)
                } else if (done.ok || op == GitOp.API_UNTRACKED_DIFF && done.exitCode == 1) {
                    Outcome.success(done)
                } else {
                    val tail = (done.stderr + done.stdout).lastOrNull { it.isNotBlank() }?.take(300) ?: "без вывода"
                    Outcome.failure(Diagnostic.error(DiagCode.GIT_COMMAND_FAILED, "git ${op.name.lowercase()}: код ${done.exitCode}: $tail", path))
                }
            }
        }

    /**
     * Строки `путь:строка:текст` по [pattern] в путях [paths] дерева (D-171); код 1 Git —
     * «не нашлось», пустой список. [truncated] итога — вывод больше [maxChars].
     */
    fun grep(path: String, pattern: String, paths: List<String>, maxChars: Int, timeout: Duration = this.timeout): Outcome<Completed> =
        commands.argv(GitOp.GREP, path, listOf(pattern) + paths, clock.now()).then { argv ->
            host.run(ProcessSpec(argv), timeout, maxStdoutChars = maxChars).then { done ->
                when (done.exitCode) {
                    0 -> Outcome.success(done)
                    1 -> Outcome.success(done.copy(stdout = emptyList()))
                    else -> Outcome.failure(Diagnostic.error(DiagCode.GIT_COMMAND_FAILED, "git grep: код ${done.exitCode}: ${(done.stderr + done.stdout).lastOrNull { it.isNotBlank() }?.take(300) ?: "без вывода"}", path))
                }
            }
        }

    fun status(path: String): Outcome<GitStatus> = status(path, 1024 * 1024)

    /** Усечённый статус не доказывает отсутствие изменений/конфликтов (D-133). */
    fun status(path: String, maxChars: Int, timeoutOverride: Duration? = null): Outcome<GitStatus> = run(GitOp.STATUS, path, maxStdoutChars = maxChars, timeoutOverride = timeoutOverride).then {
        if (it.truncated) Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, "вывод Git больше предела; полный статус неизвестен", path)
        else if (maxChars != Int.MAX_VALUE && (it.stdout.none { line -> line.startsWith("# branch.oid ") } || it.stdout.none { line -> line.startsWith("# branch.head ") })) {
            Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, "Git не вернул ветку и HEAD; состояние неизвестно", path)
        }
        else GitStatus.parse(it.stdout)
    }

    /** Отдельное чтение HEAD для API-чата. До первого коммита только статус подтверждает (initial). */
    fun contextHead(path: String): Outcome<String?> {
        val limit = Duration.parse("20s")
        val hash = when (val r = run(GitOp.HEAD, path, maxStdoutChars = 128, timeoutOverride = limit)) {
            is Outcome.Success -> r.value.stdout.singleOrNull()
            is Outcome.Failure -> {
                if (r.errors.any { it.code != DiagCode.GIT_COMMAND_FAILED }) return r
                when (val fallback = status(path, 256 * 1024, limit)) {
                    is Outcome.Failure -> return fallback
                    is Outcome.Success -> fallback.value.head ?: return Outcome.success(null)
                }
            }
        }?.lowercase()
        return if (hash != null && com.dpsmpx.dpai.orchestrator.TaskCommit.HASH.matches(hash)) Outcome.success(hash)
            else Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, "Git вернул некорректный HEAD")
    }

    /**
     * Отпечаток наблюдаемого Git-вывода, не снимок всей ФС. Не пишет индекс.
     * Ограничение объёма и числа файлов: неполный вывод не принимается.
     */
    fun apiFingerprint(path: String, scope: Set<String>, requireStaged: Boolean = false): Outcome<Pair<GitStatus, String>> {
        fun denied(message: String): Outcome<Pair<GitStatus, String>> = Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, message)
        val first = when (val r = run(GitOp.API_STATUS, path)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value.stdout
        }
        if (first.count { it.startsWith("# branch.oid ") } != 1 || first.count { it.startsWith("# branch.head ") } != 1 ||
            first.any { it.startsWith("2 ") || it.startsWith("u ") ||
                it.startsWith("1 ") && it.split(' ', limit = 9).let { fields ->
                    fields.size != 9 || fields[2] != "N..." ||
                        fields.subList(3, 6).any { mode -> mode !in setOf("000000", "100644", "100755") }
                } })
            return denied("неоднозначный статус дерева API-задачи")
        // Для будущего commit разрешён только полностью подготовленный индекс:
        // staged A/M/D, ни одного unstaged или нового неотслеживаемого файла.
        if (requireStaged && first.any { it.startsWith("? ") ||
                it.startsWith("1 ") && it.split(' ', limit = 3).getOrNull(1)?.matches(Regex("[AMD][.]")) != true })
            return denied("индекс API-задачи не полностью подготовлен")
        val status = when (val r = GitStatus.parse(first)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value
        }
        val paths = (status.changed + status.untracked).distinct()
        if (paths.size > 500 || status.untracked.size > 64 || paths.any { p ->
            p !in scope || p.startsWith("-") || p.any { it.isISOControl() || it == '\\' || it == '"' } ||
                p.split('/').any { it.isEmpty() || it == "." || it == ".." }
        }) return denied("неоднозначные пути, превышение предела или изменение вне области API-задачи")
        // Hash полного patch с границами строк, а не длины или списка путей.
        val hashes = mutableListOf<String>()
        for (op in listOf(GitOp.API_DIFF, GitOp.API_INDEX_DIFF)) {
            when (val r = run(op, path, maxStdoutChars = 4 * 1024 * 1024)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> hashes += apiDigest(r.value.stdout)
            }
        }
        for (file in status.untracked.sorted()) {
            when (val r = run(GitOp.API_UNTRACKED_DIFF, path, listOf("./$file"), maxStdoutChars = 256 * 1024)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> {
                    if (r.value.exitCode != 1 || r.value.stdout.none { it == "new file mode 100644" || it == "new file mode 100755" } ||
                        r.value.stdout.count { it.startsWith("diff --git ") } != 1)
                        return denied("новый файл не удалось однозначно сверить")
                    hashes += apiDigest(r.value.stdout)
                }
            }
        }
        val after = when (val r = run(GitOp.API_STATUS, path)) {
            is Outcome.Failure -> return r
            is Outcome.Success -> r.value.stdout
        }
        if (first != after) return denied("статус дерева изменился во время получения отпечатка")
        return Outcome.success(status to apiDigest(listOf(apiDigest(first)) + hashes))
    }

    private fun apiDigest(lines: List<String>) = com.dpsmpx.dpai.core.hashing.Hashing.sha256(
        com.dpsmpx.dpai.core.serialization.JsonArray(lines.map { com.dpsmpx.dpai.core.serialization.JsonString(it) })).hex

    /**
     * Доказательство содержимого самого объекта, а не повторяемости write-tree.
     * Для полностью staged дерева оба patch-хеша должны совпасть с diff
     * точных объектов base/tree, без обращения к текущему индексу в этом diff.
     */
    fun checkApiTree(path: String, scope: Set<String>, baseHead: String, treeHash: String, fingerprint: String): Outcome<Unit> {
        fun denied(message: String): Outcome<Unit> = Outcome.failure(DiagCode.STATE_CONFLICT, message)
        val before = when (val observed = apiFingerprint(path, scope, requireStaged = true)) {
            is Outcome.Failure -> return observed
            is Outcome.Success -> observed.value
        }
        if (before.first.head != baseHead || before.first.changed.isEmpty() || before.second != fingerprint)
            return denied("индекс не соответствует проверенному API-результату")
        val status = when (val observed = run(GitOp.API_STATUS, path)) {
            is Outcome.Failure -> return observed
            is Outcome.Success -> observed.value.stdout
        }
        val patch = when (val diff = run(GitOp.API_TREE_DIFF, path, listOf(baseHead, treeHash), maxStdoutChars = 4 * 1024 * 1024)) {
            is Outcome.Failure -> return diff
            is Outcome.Success -> apiDigest(diff.value.stdout)
        }
        if (apiDigest(listOf(apiDigest(status), patch, patch)) != fingerprint)
            return denied("неизменяемое дерево не соответствует отпечатку проверенного индекса")
        val after = when (val observed = apiFingerprint(path, scope, requireStaged = true)) {
            is Outcome.Failure -> return observed
            is Outcome.Success -> observed.value
        }
        if (after != before) return denied("индекс изменился во время проверки объекта")
        return Outcome.success(Unit)
    }

    /** Материализует индекс, не меняя HEAD. Только владелец дерева. */
    fun apiWriteTree(state: WorktreesState, worktree: WorktreeId, session: SessionId): Outcome<String> =
        write(state, worktree, session, GitOp.API_WRITE_TREE).then { done ->
            val hash = done.stdout.singleOrNull()
            if (done.truncated || hash == null || !hash.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")))
                Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, "Git не вернул точный хеш дерева индекса")
            else Outcome.success(hash)
        }

    /** Проверяет единственного родителя и tree-object по неизменяемому хешу коммита. */
    fun checkApiCommit(path: String, commit: String, treeHash: String, parent: String): Outcome<Unit> =
        run(GitOp.API_COMMIT_SHAPE, path, listOf(commit)).then { done ->
            if (done.stdout == listOf(treeHash, parent)) Outcome.success(Unit)
            else Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, "коммит не соответствует точному дереву и родителю")
        }

    /** Создаёт только объект, не меняет HEAD, индекс и refs. */
    fun apiCommitTree(state: WorktreesState, worktree: WorktreeId, session: SessionId,
        treeHash: String, parent: String, message: String): Outcome<String> {
        val owner = when (val checked = Worktrees.checkWriter(state, worktree, session)) {
            is Outcome.Failure -> return checked
            is Outcome.Success -> checked.value
        }
        val hash = when (val result = write(state, worktree, session, GitOp.API_COMMIT_TREE, listOf(treeHash, parent, message))) {
            is Outcome.Failure -> return result
            is Outcome.Success -> result.value.takeUnless { it.truncated }?.stdout?.singleOrNull()
                ?.takeIf { it.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")) }
                ?: return Outcome.failure(DiagCode.GIT_OUTPUT_INVALID, "Git не вернул точный хеш коммита")
        }
        return checkApiCommit(owner.path, hash, treeHash, parent).then { Outcome.success(hash) }
    }

    /** Изменение дерева сессией: только владелец; чтение — любому. */
    fun write(state: WorktreesState, worktree: WorktreeId, session: SessionId, op: GitOp, args: List<String> = emptyList(), approval: Approval? = null): Outcome<Completed> {
        if (!op.writes) return Outcome.failure(DiagCode.VALUE_INVALID, "${op.name} не изменяет дерево: это чтение", "worktree $worktree")
        return Worktrees.checkWriter(state, worktree, session).then { w -> run(op, w.path, args, approval) }
    }
}

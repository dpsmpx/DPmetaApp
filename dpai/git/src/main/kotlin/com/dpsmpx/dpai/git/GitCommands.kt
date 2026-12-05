package com.dpsmpx.dpai.git

import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.operations.ActionLevel
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.security.Approval
import com.dpsmpx.dpai.security.ApprovalLedger
import com.dpsmpx.dpai.security.Proposal

/**
 * Операция Git (ТЗ, §30, §70). [destructive] — теряет данные без
 * возможности вернуть их средствами Git: такие операции — только с
 * одобрением, привязанным к хешу предложения (ТЗ, §68).
 */
enum class GitOp(val level: ActionLevel) {
    STATUS(ActionLevel.READ),
    DIFF(ActionLevel.READ),
    LOG(ActionLevel.READ),
    /** Хеш `HEAD` дерева: коммит, который контур только что сделал (поиск, handoff). */
    HEAD(ActionLevel.READ),
    /** База ветки задачи и ветки интеграции (D-42: изменения задачи). */
    MERGE_BASE(ActionLevel.READ),
    /** Изменения от ревизии до рабочего дерева или до второй ревизии — текст и счёт строк по файлам. */
    DIFF_FROM(ActionLevel.READ),
    DIFF_STAT_FROM(ActionLevel.READ),
    /** Коммиты слияния между ревизиями (`from..to`, по пути предков): чем слита ветка задачи (D-42). */
    MERGES_BETWEEN(ActionLevel.READ),
    WORKTREE_LIST(ActionLevel.READ),
    /** Коммит, на который указывает ссылка (ветка): слияние сверяет, что ветка — та, что прошла проверку (аудит O-02). */
    REV_PARSE(ActionLevel.READ),
    /**
     * Строки дерева по словам (D-171, карта кода): первый аргумент — регулярное
     * выражение (ERE, целые слова), дальше — пути области; без путей — всё дерево.
     */
    GREP(ActionLevel.READ),
    FETCH(ActionLevel.READ),
    ADD(ActionLevel.REVERSIBLE),
    COMMIT(ActionLevel.REVERSIBLE),
    BRANCH_CREATE(ActionLevel.REVERSIBLE),
    WORKTREE_ADD(ActionLevel.REVERSIBLE),
    WORKTREE_REMOVE(ActionLevel.REVERSIBLE),
    MERGE(ActionLevel.REVERSIBLE),
    MERGE_ABORT(ActionLevel.REVERSIBLE),
    PUSH(ActionLevel.REVERSIBLE),
    RESET_HARD(ActionLevel.DANGEROUS),
    CLEAN_FORCE(ActionLevel.DANGEROUS),
    PUSH_FORCE(ActionLevel.DANGEROUS),
    BRANCH_DELETE_FORCE(ActionLevel.DANGEROUS),
    WORKTREE_REMOVE_FORCE(ActionLevel.DANGEROUS),
    /** D-223: diff от точного HEAD только для явно отобранных буквальных путей. */
    DIFF_FILES(ActionLevel.READ),
    /** Строгие наблюдения для API-задачи: без записи индекса. */
    API_STATUS(ActionLevel.READ), API_DIFF(ActionLevel.READ), API_INDEX_DIFF(ActionLevel.READ), API_UNTRACKED_DIFF(ActionLevel.READ),
    /** Индекс API-задачи — только явно названные буквальные пути. */
    API_ADD(ActionLevel.REVERSIBLE),
    /** Материализация точного индекса в объект Git без изменения ссылки. */
    API_WRITE_TREE(ActionLevel.REVERSIBLE), API_TREE_DIFF(ActionLevel.READ),
    /** Объект коммита с точным родителем; не обновляет ссылок. */
    API_COMMIT_TREE(ActionLevel.REVERSIBLE), API_COMMIT_SHAPE(ActionLevel.READ),
    /** Продвигает только именованную ветку с ожидаемого исходного коммита. */
    API_ADVANCE_BRANCH(ActionLevel.REVERSIBLE),
    /** D-228: проверка объединения в отдельном detached-дереве и продвижение точного кандидата. */
    INTEGRATION_WORKTREE(ActionLevel.REVERSIBLE), INTEGRATION_MERGE(ActionLevel.REVERSIBLE),
    INTEGRATION_PIN(ActionLevel.REVERSIBLE), INTEGRATION_ADVANCE(ActionLevel.REVERSIBLE),
    ;

    /** Прежние признаки для вызывающего кода, вычисляются из единого уровня. */
    val destructive: Boolean get() = level == ActionLevel.DANGEROUS
    val writes: Boolean get() = level != ActionLevel.READ
}

/**
 * Команды Git для рабочего дерева (ТЗ, §70): всегда `git -C <дерево>` —
 * так одна и та же команда работает локально и по SSH без рабочего
 * каталога процесса; аргументы, похожие на параметры, отвергаются, пути и
 * ссылки идут после `--`, где Git это позволяет. Неявных `reset --hard`,
 * `push --force`, `clean -fdx` нет: только [GitOp] с одобрением.
 */
class GitCommands(private val approvals: ApprovalLedger, private val git: String = "git") {
    fun proposal(op: GitOp, worktree: String, args: List<String>): Proposal = Proposal("git.${op.name.lowercase()}", worktree, args)

    fun argv(op: GitOp, worktree: String, args: List<String> = emptyList(), now: Timestamp, approval: Approval? = null): Outcome<List<String>> {
        if (worktree.isBlank() || worktree.startsWith("-") || worktree.any { it.isISOControl() }) {
            return Outcome.failure(DiagCode.VALUE_INVALID, "путь рабочего дерева недопустим", "worktree")
        }
        args.firstOrNull { if (op == GitOp.COMMIT || op == GitOp.API_COMMIT_TREE && it == args.lastOrNull()) it.isBlank() || '\u0000' in it else it.startsWith("-") || it.any { c -> c.isISOControl() } || it.isEmpty() }?.let {
            return Outcome.failure(DiagCode.VALUE_INVALID, "аргумент «$it» похож на параметр или пуст: параметры задаёт операция", worktree)
        }
        if (op.level == ActionLevel.DANGEROUS) {
            when (val r = approvals.consume(proposal(op, worktree, args), approval, now)) {
                is Outcome.Failure -> return r
                is Outcome.Success -> Unit
            }
        }
        val need = ARITY.getValue(op)
        if (args.size !in need) return Outcome.failure(DiagCode.VALUE_INVALID, "у ${op.name} аргументов ${need.first}…${need.last}, дано ${args.size}", worktree)
        val integrationHash = when (op) {
            GitOp.INTEGRATION_WORKTREE, GitOp.INTEGRATION_PIN -> args.last()
            GitOp.INTEGRATION_MERGE, GitOp.INTEGRATION_ADVANCE -> args.single()
            else -> null
        }
        if (integrationHash != null && !integrationHash.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")))
            return Outcome.failure(DiagCode.VALUE_INVALID, "интеграция требует точный хеш коммита")
        if (op == GitOp.INTEGRATION_PIN && !args.first().matches(Regex("refs/dpai/integration/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+")))
            return Outcome.failure(DiagCode.VALUE_INVALID, "свидетельство интеграции сохраняется только в своём пространстве ссылок")
        if (op == GitOp.DIFF_FILES && !args.first().matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")))
            return Outcome.failure(DiagCode.VALUE_INVALID, "diff требует точный хеш коммита")
        if (op == GitOp.API_TREE_DIFF && args.any { !it.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")) })
            return Outcome.failure(DiagCode.VALUE_INVALID, "API tree diff требует два точных хеша объектов")
        if (op in setOf(GitOp.API_COMMIT_TREE, GitOp.API_COMMIT_SHAPE) &&
            (if (op == GitOp.API_COMMIT_TREE) args.take(2) else args).any { !it.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")) })
            return Outcome.failure(DiagCode.VALUE_INVALID, "API commit требует точные хеши объектов")
        if (op == GitOp.API_ADVANCE_BRANCH && (!args.first().startsWith("refs/heads/") ||
                args.drop(1).any { !it.matches(Regex("[a-f0-9]{40}|[a-f0-9]{64}")) } ||
                args[1].length != args[2].length || args[1] == args[2]))
            return Outcome.failure(DiagCode.VALUE_INVALID, "для продвижения нужны ветка и два разных точных хеша")
        if (op == GitOp.API_ADD && args.any { p ->
            p.any { it == '\\' || it == '"' } || p.split('/').any { it.isEmpty() || it == "." || it == ".." }
        }) return Outcome.failure(DiagCode.VALUE_INVALID, "API add требует однозначные относительные пути")
        val tail: List<String> = when (op) {
            GitOp.STATUS -> listOf("status", "--porcelain=v2", "--branch")
            GitOp.API_STATUS -> listOf("status", "--porcelain=v2", "--branch", "--no-renames", "--untracked-files=all", "--ignore-submodules=none")
            GitOp.API_DIFF -> listOf("diff", "--binary", "--full-index", "--no-color", "--no-renames", "--no-ext-diff", "--no-textconv", "--ignore-submodules=none", "HEAD", "--")
            GitOp.API_INDEX_DIFF -> listOf("diff", "--cached", "--binary", "--full-index", "--no-color", "--no-renames", "--no-ext-diff", "--no-textconv", "--ignore-submodules=none", "HEAD", "--")
            GitOp.API_UNTRACKED_DIFF -> listOf("diff", "--no-index", "--binary", "--full-index", "--no-color", "--no-ext-diff", "--no-textconv", "--", "/dev/null", args.single())
            GitOp.DIFF -> listOf("diff", "--no-color", "--no-ext-diff") + (if (args.isEmpty()) emptyList() else listOf("--") + args)
            GitOp.DIFF_FILES -> listOf("diff", "--no-color", "--no-ext-diff", "--no-textconv", "--ignore-submodules=all", args.first(), "--") + args.drop(1)
            GitOp.LOG -> listOf("log", "--no-color", "--format=%H %s", "-n", "50")
            GitOp.HEAD -> listOf("rev-parse", "--verify", "HEAD")
            GitOp.MERGE_BASE -> listOf("merge-base") + args
            // Ревизии — до `--`: имя ветки, совпавшее с файлом, не станет путём.
            GitOp.DIFF_FROM -> listOf("diff", "--no-color", "--no-ext-diff", "--find-renames") + args + "--"
            GitOp.DIFF_STAT_FROM -> listOf("diff", "--no-color", "--no-ext-diff", "--find-renames", "--numstat") + args + "--"
            GitOp.MERGES_BETWEEN -> listOf("rev-list", "--ancestry-path", "--merges", "--reverse", "${args[0]}..${args[1]}", "--")
            GitOp.WORKTREE_LIST -> listOf("worktree", "list", "--porcelain")
            GitOp.REV_PARSE -> listOf("rev-parse", "--verify", "--quiet", "${args.single()}^{commit}")
            GitOp.GREP -> listOf("grep", "-n", "-I", "--no-color", "--full-name", "-w", "-E", "-e", args[0], "--") + args.drop(1)
            GitOp.FETCH -> listOf("fetch", "--no-recurse-submodules", "--") + args
            GitOp.API_WRITE_TREE -> listOf("write-tree")
            GitOp.API_COMMIT_TREE -> listOf("commit-tree", args[0], "-p", args[1], "--no-gpg-sign", "-F", "-")
            GitOp.API_COMMIT_SHAPE -> listOf("show", "-s", "--format=%T%n%P", "--no-notes", "--no-show-signature", args.single(), "--")
            GitOp.API_ADVANCE_BRANCH -> listOf("update-ref", "--no-deref") + args
            GitOp.API_TREE_DIFF -> listOf("diff", "--binary", "--full-index", "--no-color", "--no-renames", "--no-ext-diff", "--no-textconv", "--ignore-submodules=none") + args + "--"
            GitOp.ADD, GitOp.API_ADD -> listOf("add", "--") + args
            // Сообщение передаёт GitService через stdin: Windows shell не раскрывает текст задачи (O-06).
            GitOp.COMMIT -> listOf("commit", "--no-verify", "-F", "-")
            GitOp.BRANCH_CREATE -> listOf("branch", "--") + args
            GitOp.WORKTREE_ADD -> listOf("worktree", "add", "-b", args[1], "--", args[0]) + args.drop(2)
            GitOp.INTEGRATION_WORKTREE -> listOf("worktree", "add", "--detach", "--", args.first(), args.last())
            GitOp.INTEGRATION_PIN -> listOf("update-ref", "--no-deref", "--create-reflog", args.first(), args.last(), "0".repeat(args.last().length))
            GitOp.INTEGRATION_MERGE -> listOf("merge", "--no-ff", "--no-edit", "--no-gpg-sign", "--no-autostash", "--") + args
            GitOp.INTEGRATION_ADVANCE -> listOf("merge", "--ff-only", "--no-edit", "--no-gpg-sign", "--no-autostash", "--") + args
            GitOp.WORKTREE_REMOVE -> listOf("worktree", "remove", "--", args.single())
            GitOp.MERGE -> listOf("merge", "--no-ff", "--no-edit", "--") + args
            GitOp.MERGE_ABORT -> listOf("merge", "--abort")
            GitOp.PUSH -> listOf("push", "--") + args
            GitOp.RESET_HARD -> listOf("reset", "--hard", "--") + args
            GitOp.CLEAN_FORCE -> listOf("clean", "-fd", "--") + args
            GitOp.PUSH_FORCE -> listOf("push", "--force-with-lease", "--") + args
            GitOp.BRANCH_DELETE_FORCE -> listOf("branch", "-D", "--") + args
            GitOp.WORKTREE_REMOVE_FORCE -> listOf("worktree", "remove", "--force", "--", args.single())
        }
        val read = (if (op in READ_ONLY) READ_OPTIONS else emptyList()) + if (op in setOf(GitOp.DIFF_FILES, GitOp.API_ADD)) listOf("--literal-pathspecs") else emptyList()
        val paths = if (op in PATH_OUTPUT) UNQUOTED_PATHS else emptyList()
        val objects = if (op in setOf(GitOp.REV_PARSE, GitOp.MERGE_BASE, GitOp.API_STATUS, GitOp.API_DIFF, GitOp.API_INDEX_DIFF, GitOp.API_UNTRACKED_DIFF,
            GitOp.API_ADD, GitOp.API_WRITE_TREE, GitOp.API_TREE_DIFF, GitOp.API_COMMIT_TREE, GitOp.API_COMMIT_SHAPE, GitOp.API_ADVANCE_BRANCH,
            GitOp.INTEGRATION_WORKTREE, GitOp.INTEGRATION_MERGE, GitOp.INTEGRATION_PIN, GitOp.INTEGRATION_ADVANCE))
            listOf("--no-replace-objects") else emptyList()
        return Outcome.success(listOf(git) + read + objects + HARDENING + paths + listOf("-C", worktree) + tail)
    }

    companion object {
        /**
         * Каждая команда — без исполнения кода из настроек репозитория (T4;
         * аудит 2026-10-07, A-2): `core.fsmonitor` исполнил бы программу уже
         * при `git status`, хуки — при слиянии и коммите. Каталог хуков —
         * абсолютный и вне любого дерева (`/dev/null`): относительный путь Git
         * считает от корня рабочего дерева, и хук, закоммиченный в ветку в
         * этот каталог, исполнился бы при слиянии (ревью 8 октября 2026).
         */
        val HARDENING: List<String> = listOf("-c", "core.fsmonitor=false", "-c", "core.hooksPath=/dev/null")

        /**
         * Чтение не берёт необязательный `index.lock` (ревью 17 октября 2026):
         * `git status` и `git diff` с экрана задачи шли бы вне такта и срывали
         * `git add`/`git commit` хода в том же дереве.
         */
        private val READ_OPTIONS = listOf("--no-optional-locks")
        private val READ_ONLY = setOf(
            GitOp.STATUS, GitOp.DIFF, GitOp.LOG, GitOp.HEAD, GitOp.MERGE_BASE, GitOp.DIFF_FROM, GitOp.DIFF_STAT_FROM, GitOp.MERGES_BETWEEN, GitOp.WORKTREE_LIST,
            GitOp.REV_PARSE, GitOp.GREP,
            GitOp.DIFF_FILES, GitOp.API_STATUS, GitOp.API_DIFF, GitOp.API_INDEX_DIFF, GitOp.API_UNTRACKED_DIFF, GitOp.API_TREE_DIFF, GitOp.API_COMMIT_SHAPE,
        )

        /** Пути — как есть, в UTF-8: при `core.quotePath=true` кириллица шла бы «\320\227…» в кавычках. */
        private val UNQUOTED_PATHS = listOf("-c", "core.quotePath=false")
        private val PATH_OUTPUT = setOf(GitOp.STATUS, GitOp.DIFF, GitOp.DIFF_FROM, GitOp.DIFF_STAT_FROM, GitOp.GREP, GitOp.DIFF_FILES, GitOp.API_STATUS)

        /**
         * Хуки проекта при коммите оркестратора не исполняются (`--no-verify`, T4):
         * проверка проекта — отдельный шаг профиля (этап 10), а не побочный эффект коммита.
         */
        private val ARITY: Map<GitOp, IntRange> = mapOf(
            GitOp.INTEGRATION_WORKTREE to 2..2, GitOp.INTEGRATION_MERGE to 1..1,
            GitOp.INTEGRATION_PIN to 2..2, GitOp.INTEGRATION_ADVANCE to 1..1,
            GitOp.API_ADVANCE_BRANCH to 3..3,
            GitOp.DIFF_FILES to 2..51,
            GitOp.API_STATUS to 0..0, GitOp.API_DIFF to 0..0, GitOp.API_INDEX_DIFF to 0..0, GitOp.API_UNTRACKED_DIFF to 1..1, GitOp.API_ADD to 1..500, GitOp.API_WRITE_TREE to 0..0, GitOp.API_TREE_DIFF to 2..2, GitOp.API_COMMIT_TREE to 3..3, GitOp.API_COMMIT_SHAPE to 1..1,
            GitOp.STATUS to 0..0, GitOp.DIFF to 0..50, GitOp.LOG to 0..0, GitOp.HEAD to 0..0, GitOp.MERGE_BASE to 2..2, GitOp.DIFF_FROM to 1..2, GitOp.DIFF_STAT_FROM to 1..2, GitOp.MERGES_BETWEEN to 2..2, GitOp.WORKTREE_LIST to 0..0, GitOp.REV_PARSE to 1..1, GitOp.GREP to 1..51, GitOp.FETCH to 0..2,
            GitOp.ADD to 1..1000, GitOp.COMMIT to 1..1, GitOp.BRANCH_CREATE to 1..2, GitOp.WORKTREE_ADD to 2..3,
            GitOp.WORKTREE_REMOVE to 1..1, GitOp.MERGE to 1..1, GitOp.MERGE_ABORT to 0..0, GitOp.PUSH to 1..2, GitOp.RESET_HARD to 0..1,
            GitOp.CLEAN_FORCE to 0..50, GitOp.PUSH_FORCE to 1..2, GitOp.BRANCH_DELETE_FORCE to 1..1, GitOp.WORKTREE_REMOVE_FORCE to 1..1,
        )
    }
}

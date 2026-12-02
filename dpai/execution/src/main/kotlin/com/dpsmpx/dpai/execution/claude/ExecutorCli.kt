package com.dpsmpx.dpai.execution.claude

import com.dpsmpx.dpai.core.ids.Executor
import com.dpsmpx.dpai.core.ids.ProviderSessionId

/**
 * Команда хода по исполнителю (D-100): только документированные флаги
 * (`docs/research/CLAUDE_CODE_CLI.md`, `CODEX_CLI.md`, `GEMINI_CLI.md`);
 * задание — стандартным вводом.
 */
object ExecutorCli {
    /** Команды исполнителей по умолчанию: имя на `PATH` target. */
    val DEFAULT_COMMANDS: Map<Executor, List<String>> = mapOf(
        Executor.CLAUDE to listOf("claude"),
        Executor.CODEX to listOf("codex"),
        Executor.GEMINI to listOf("gemini"),
    )

    fun argv(command: List<String>, request: ClaudeRequest, session: ProviderSessionId, resume: Boolean): List<String> = when (request.executor) {
        Executor.CLAUDE -> ClaudeCodeCli.argv(command, request, session, resume)
        Executor.CODEX -> CodexCli.argv(command, request, resume)
        Executor.GEMINI -> GeminiCli.argv(command, request, session, resume)
    }
}

/**
 * `codex exec --json` (`docs/research/CODEX_CLI.md`): id сессии Codex
 * назначает сам, поэтому продолжение — `resume --last` в рабочем дереве
 * задачи (§5); ход ревью — `--ephemeral`, он в этот список не попадает.
 * Песочница — `workspace-write`, у ревью — `read-only`.
 */
object CodexCli {
    val DOCUMENTED_FLAGS: Set<String> = setOf("exec", "resume", "--last", "--json", "--skip-git-repo-check", "-c", "-m", "--ephemeral", "-")

    /** Усилие хода (`--effort` Claude) — в `model_reasoning_effort` Codex; `max` у Codex — `xhigh`. */
    private val EFFORT = mapOf("minimal" to "minimal", "low" to "low", "medium" to "medium", "high" to "high", "xhigh" to "xhigh", "max" to "xhigh")

    fun argv(codex: List<String>, request: ClaudeRequest, resume: Boolean): List<String> = buildList {
        addAll(codex)
        add("exec")
        if (resume) {
            add("resume")
            add("--last")
        }
        add("--json")
        add("--skip-git-repo-check")
        add("-c")
        add("sandbox_mode=\"${if (request.readOnly) "read-only" else "workspace-write"}\"")
        if (request.singleModel) {
            add("-c")
            add("features.multi_agent=false")
            add("-c")
            add("features.multi_agent_v2=false")
            add("-c")
            add("features.multi_agent_v2_dynamic_tools=false")
        }
        if (request.readOnly) add("--ephemeral")
        request.model?.let { add("-m"); add(it) }
        request.effort?.let(EFFORT::get)?.let { add("-c"); add("model_reasoning_effort=\"$it\"") }
        add("-")
    }
}

/**
 * `gemini -p --output-format stream-json` (`docs/research/GEMINI_CLI.md`):
 * id сессии назначает оркестратор (`--session-id`), продолжение —
 * `--resume` того же id. `--skip-trust` — рабочее дерево задачи доверено на
 * эту сессию, иначе режим одобрений сбрасывается. Режим — `auto_edit`
 * (правки без вопроса, команды оболочки — нет), у ревью — `plan`.
 */
object GeminiCli {
    val DOCUMENTED_FLAGS: Set<String> = setOf("-p", "--output-format", "--session-id", "--resume", "--skip-trust", "--approval-mode", "--extensions", "-m")

    /** Значение `-p`: задание — stdin, к нему Gemini добавляет `-p` через пустую строку. */
    const val PROMPT_TAIL = " "

    fun argv(gemini: List<String>, request: ClaudeRequest, session: ProviderSessionId, resume: Boolean): List<String> = buildList {
        if (request.singleModel) addAll(listOf("node", "-e", SINGLE_MODEL_LAUNCHER, "--"))
        addAll(gemini)
        add("-p")
        add(PROMPT_TAIL)
        add("--output-format")
        add("stream-json")
        add(if (resume) "--resume" else "--session-id")
        add(session.value)
        add("--skip-trust")
        add("--approval-mode")
        add(if (request.readOnly) "plan" else "auto_edit")
        if (request.singleModel) addAll(listOf("--extensions", "none"))
        request.model?.let { add("-m"); add(it) }
    }

    /**
     * Gemini CLI всегда использует Node. System settings имеют приоритет над
     * проектом и профилем. На Windows npm запускаем через JS entrypoint без cmd.
     * Ввод и вывод остаются у исходной сессии агента вместе с её процессами.
     */
    private val SINGLE_MODEL_LAUNCHER = """
        const fs = require('node:fs');
        const os = require('node:os');
        const path = require('node:path');
        const {spawnSync} = require('node:child_process');
        const [program, ...args] = process.argv.slice(1);
        const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dpai-gemini-'));
        try {
            const settings = path.join(dir, 'settings.json');
            const original = process.env.GEMINI_CLI_SYSTEM_SETTINGS_PATH ?? ({
                darwin: '/Library/Application Support/GeminiCli/settings.json',
                win32: 'C:\\ProgramData\\gemini-cli\\settings.json'
            })[process.platform] ?? '/etc/gemini-cli/settings.json';
            let current = {};
            try {
                current = JSON.parse(fs.readFileSync(original, 'utf8').replace(/^\uFEFF/, ''));
                if (!current || typeof current !== 'object' || Array.isArray(current)) throw new Error('Invalid Gemini system settings');
            } catch (error) {
                if (error.code !== 'ENOENT') throw new Error('Cannot read Gemini system settings');
            }
            current.experimental = {...current.experimental, enableAgents: false, worktrees: false};
            fs.writeFileSync(settings, JSON.stringify(current), {mode: 0o600, flag: 'wx'});
            const env = {...process.env, GEMINI_CLI_SYSTEM_SETTINGS_PATH: settings,
                GEMINI_CLI_SYSTEM_DEFAULTS_PATH: process.env.GEMINI_CLI_SYSTEM_DEFAULTS_PATH ??
                    path.join(path.dirname(original), 'system-defaults.json')};
            let cmd = program;
            let argv = args;
            if (process.platform === 'win32' && program === 'gemini') {
                for (const root of (env.Path || env.PATH || '').split(path.delimiter).filter(Boolean)) {
                    const base = path.join(root, 'node_modules', '@google', 'gemini-cli');
                    const manifest = path.join(base, 'package.json');
                    if (!fs.existsSync(manifest)) continue;
                    const entry = JSON.parse(fs.readFileSync(manifest, 'utf8')).bin;
                    const target = typeof entry === 'string' ? entry : entry?.gemini;
                    if (!target) continue;
                    const file = path.resolve(base, target);
                    if (!file.startsWith(base + path.sep)) continue;
                    cmd = process.execPath;
                    argv = [file, ...args];
                    break;
                }
            }
            const child = spawnSync(cmd, argv, {stdio: 'inherit', env, shell: false});
            if (child.error) throw child.error;
            process.exitCode = child.status ?? 1;
        } finally {
            fs.rmSync(dir, {recursive: true, force: true});
        }
    """.trimIndent()
}

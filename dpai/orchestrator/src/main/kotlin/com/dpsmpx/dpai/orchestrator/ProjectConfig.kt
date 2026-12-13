package com.dpsmpx.dpai.orchestrator

import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.contexts.ContextSource
import com.dpsmpx.dpai.core.ids.ExecutionTargetId
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.git.Repository
import com.dpsmpx.dpai.verification.VerificationProfile
import com.dpsmpx.dpai.verification.VerifyLevel

/** Target контура; [label] — его подпись для человека (в уведомлениях и причинах вместо id). */
data class TargetSlot(val id: ExecutionTargetId, val capabilities: Set<String>, val maxSessions: Int = 4, val label: String? = null)

/**
 * Проект под оркестратором: репозиторий (необязателен), каталог рабочих
 * деревьев, профиль проверки, ветка интеграции — слияние в неё
 * чувствительно и ждёт одобрения (ТЗ, §68).
 */
data class ProjectConfig(
    val project: ProjectId,
    val repository: Repository?,
    val worktreeRoot: String?,
    val profile: VerificationProfile?,
    val level: VerifyLevel = VerifyLevel.NORMAL,
    val integrationBranch: String? = "main",
    val sources: (TaskId) -> List<ContextSource> = { emptyList() },
    /** Деревья — на другом target, чем ход Claude: ход работает с ними по MCP (D-50). `null` — на том же target. */
    val remote: RemoteWorkspace? = null,
    val contextProfile: () -> Outcome<com.dpsmpx.dpai.contexts.ContextProfile> = { Outcome.success(com.dpsmpx.dpai.contexts.ContextProfile()) },
    val contextSources: (com.dpsmpx.dpai.tasks.TaskRecord, String?) -> Outcome<List<ContextSource>> = { _, _ -> Outcome.success(emptyList()) },
    val chatArtifactRevision: ((TaskId, com.dpsmpx.dpai.git.Worktree, ContextProfile) -> String)? = null,
    /** Место файлов API-задачи может работать без CLI-аккаунта. */
    val apiTarget: TargetSlot? = null,
    val economy: com.dpsmpx.dpai.tasks.TaskEconomy = com.dpsmpx.dpai.tasks.TaskEconomy.DEFAULT,
    val chatFileReferences: ((TaskId, com.dpsmpx.dpai.git.Worktree, ContextProfile, com.dpsmpx.dpai.contexts.CliFileBinding) -> Outcome<Unit>)? = null,
)

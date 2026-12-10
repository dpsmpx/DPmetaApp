package com.dpsmpx.dpai.orchestrator.git

import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.diagnostics.Diagnostic
import com.dpsmpx.dpai.core.diagnostics.DiagnosticCollector
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.diagnostics.Redactor
import com.dpsmpx.dpai.core.ids.ApprovalId
import com.dpsmpx.dpai.core.ids.ProjectId
import com.dpsmpx.dpai.core.ids.TaskId
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonNull
import com.dpsmpx.dpai.core.serialization.JsonArray
import com.dpsmpx.dpai.core.serialization.JsonBool
import com.dpsmpx.dpai.core.serialization.JsonNumber
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpai.core.serialization.JsonString
import com.dpsmpx.dpai.core.serialization.JsonFields
import com.dpsmpx.dpai.core.serialization.FormatHeader
import com.dpsmpx.dpai.core.serialization.CanonicalJson
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpai.core.serialization.json
import com.dpsmpx.dpai.git.GitOp
import com.dpsmpx.dpai.git.GitStatus
import com.dpsmpx.dpai.orchestrator.apiVerificationProfileHash
import com.dpsmpx.dpai.orchestrator.TaskCommit
import com.dpsmpx.dpai.verification.VerificationProfile
import com.dpsmpx.dpai.verification.VerificationReport
import com.dpsmpx.dpai.verification.Verifier
import com.dpsmpx.dpai.verification.VerifyLevel
import com.dpsmpx.dpai.verification.Verdict

/** D-228: проверяется точный результат объединения, пока основная ветка ещё не изменена. */
class PlanIntegration(private val git: GitService, private val verifier: Verifier, private val clock: Clock) {
    data class Request(val project: ProjectId, val task: TaskId, val approval: ApprovalId,
        val root: String, val target: String, val sourceBranch: String, val source: String,
        val worktree: String, val reference: String)

    data class Verified(val commit: String, val reference: String, val report: VerificationReport)

    /** persist обязателен до создания дерева и до продвижения refs; authorize повторяется после проверки. */
    fun apply(request: Request, profile: VerificationProfile?, level: VerifyLevel,
        persist: (JsonObject) -> Outcome<Unit>, authorize: () -> Outcome<Unit>): Outcome<Verified> {
        if (!TaskCommit.HASH.matches(request.source) || request.worktree == request.root ||
            !request.reference.matches(Regex("refs/dpai/integration/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+")))
            return denied("некорректная привязка проверки интеграции")
        (authorize() as? Outcome.Failure)?.let { return it }
        val before = when (val r = status(request.root)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
        if (before.branch != request.target || !before.clean) return denied("ветка интеграции не готова: нужны согласованная ветка и чистая копия")
        val base = before.head?.takeIf(TaskCommit.HASH::matches) ?: return denied("исходный HEAD интеграции неизвестен")
        (sourceUnchanged(request) as? Outcome.Failure)?.let { return it }
        if (profile == null || profile.project != request.project) return Outcome.failure(DiagCode.VERIFICATION_PROFILE_MISSING, "для интеграции плана нужен профиль проверки этого проекта")
        val steps = when (val r = verifier.plan(profile, level)) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
        if (steps.none { it.required }) return Outcome.failure(DiagCode.VERIFICATION_PROFILE_MISSING, "для интеграции плана нужны обязательные проверки")
        val planHash = apiVerificationProfileHash(request.project, level, steps)
        var candidate: String? = null
        var report: VerificationReport? = null
        var failure: String? = null
        fun record(state: String): Outcome<Unit> = persist(JsonObject.of(
            "format" to json("dpai.integration-check"), "version" to json(1), "state" to json(state),
            "project" to json(request.project.value), "task" to json(request.task.value), "approval" to json(request.approval.value),
            "root" to json(request.root), "target" to json(request.target), "sourceBranch" to json(request.sourceBranch),
            "source" to json(request.source), "base" to json(base), "candidate" to (candidate?.let(::json) ?: JsonNull),
            "worktree" to json(request.worktree), "reference" to json(request.reference), "level" to json(level.name),
            "planHash" to json(planHash), "timestamp" to json(clock.now().epochMillis),
            "report" to (report?.toJson() ?: JsonNull), "reportHash" to (report?.hash?.hex?.let(::json) ?: JsonNull),
            "failure" to (failure?.let(::json) ?: JsonNull)))
        (record("PREPARING") as? Outcome.Failure)?.let { return it }
        when (val r = git.run(GitOp.INTEGRATION_WORKTREE, request.root, listOf(request.worktree, base))) {
            is Outcome.Failure -> {
                failure = Redactor.STANDARD.redact(r.errors.joinToString("\n") { it.message }).take(8000)
                val saved = record("BLOCKED")
                return Outcome.Failure(r.diagnostics + saved.diagnostics)
            }
            is Outcome.Success -> Unit
        }
        val notes = mutableListOf<Diagnostic>()
        val result: Outcome<Verified>
        try {
            result = check(request, profile, level, base, authorize, { value -> candidate = value; record("CHECKING") }, { value ->
                report = value
                failure = failureDetails(value)
                record(if (value.verdict == Verdict.PASSED) "VERIFIED" else value.verdict.name)
            })
        } finally {
            // Только своё созданное дерево, без --force. Остатки проверки сохраняются для человека.
            when (val r = git.run(GitOp.WORKTREE_REMOVE, request.root, listOf(request.worktree))) {
                is Outcome.Failure -> notes += Diagnostic.warning(DiagCode.GIT_COMMAND_FAILED,
                    "дерево проверки оставлено: ${request.worktree}; принудительная очистка не выполнялась", request.task.value)
                is Outcome.Success -> Unit
            }
        }
        return when (result) {
            is Outcome.Failure -> {
                failure = Redactor.STANDARD.redact(result.errors.joinToString("\n") { it.message }).take(8000)
                // PASSED относится к коду кандидата, но не разрешает продвижение при изменившихся refs.
                val state = report?.verdict?.takeUnless { it == Verdict.PASSED }?.name ?: "BLOCKED"
                val saved = record(state)
                Outcome.Failure(result.diagnostics + notes + saved.diagnostics)
            }
            is Outcome.Success -> Outcome.success(result.value, result.diagnostics + notes)
        }
    }

    private fun check(r: Request, profile: VerificationProfile, level: VerifyLevel, base: String,
        authorize: () -> Outcome<Unit>, candidateReady: (String) -> Outcome<Unit>,
        checked: (VerificationReport) -> Outcome<Unit>): Outcome<Verified> {
        when (val merged = git.run(GitOp.INTEGRATION_MERGE, r.worktree, listOf(r.source))) {
            is Outcome.Failure -> {
                git.run(GitOp.MERGE_ABORT, r.worktree)
                return merged
            }
            is Outcome.Success -> Unit
        }
        val candidate = when (val s = status(r.worktree)) { is Outcome.Failure -> return s; is Outcome.Success -> s.value }
        val head = candidate.head?.takeIf(TaskCommit.HASH::matches) ?: return denied("HEAD кандидата интеграции неизвестен")
        if (!candidate.clean || candidate.branch != null) return denied("временное дерево интеграции изменено или переключено")
        for (ancestor in listOf(base, r.source)) {
            val common = when (val s = git.run(GitOp.MERGE_BASE, r.worktree, listOf(head, ancestor))) {
                is Outcome.Failure -> return s; is Outcome.Success -> s.value.stdout.singleOrNull()?.trim()
            }
            if (common != ancestor) return denied("кандидат не содержит согласованные исходные коммиты")
        }
        (git.run(GitOp.INTEGRATION_PIN, r.root, listOf(r.reference, head)) as? Outcome.Failure)?.let { return it }
        (candidateReady(head) as? Outcome.Failure)?.let { return it }
        val report = verifier.verify(profile, level, r.worktree, head)
        (checked(report) as? Outcome.Failure)?.let { return it }
        if (report.verdict != Verdict.PASSED) return Outcome.failure(DiagCode.VERIFICATION_FAILED,
            "объединённый результат не прошёл проверку (${report.verdict}); ветка не продвигалась. " +
                failureDetails(report).orEmpty().take(1000), r.task.value)
        val after = when (val s = status(r.worktree)) { is Outcome.Failure -> return s; is Outcome.Success -> s.value }
        if (after.head != head || after.branch != null || after.changed.isNotEmpty() || after.conflicted.isNotEmpty())
            return denied("проверка изменила отслеживаемый код, HEAD или ветку кандидата")
        (authorize() as? Outcome.Failure)?.let { return it }
        (sourceUnchanged(r) as? Outcome.Failure)?.let { return it }
        when (val pinned = git.run(GitOp.REV_PARSE, r.root, listOf(r.reference))) {
            is Outcome.Failure -> return pinned
            is Outcome.Success -> if (pinned.value.stdout.singleOrNull()?.trim() != head)
                return denied("ссылка проверенного кандидата изменилась во время проверки")
        }
        val target = when (val s = status(r.root)) { is Outcome.Failure -> return s; is Outcome.Success -> s.value }
        if (target.branch != r.target || target.head != base || !target.clean)
            return denied("ветка интеграции изменилась во время проверки; требуется новый прогон")
        when (val advanced = git.run(GitOp.INTEGRATION_ADVANCE, r.root, listOf(head))) {
            is Outcome.Failure -> return advanced
            is Outcome.Success -> Unit
        }
        val actual = when (val s = status(r.root)) { is Outcome.Failure -> return s; is Outcome.Success -> s.value }
        if (actual.head != head || actual.branch != r.target || !actual.clean)
            return denied("продвижение выполнено, но итоговая копия изменилась; сверьте сохранённый кандидат $head")
        return Outcome.success(Verified(head, r.reference, report))
    }

    private fun failureDetails(report: VerificationReport): String? {
        if (report.verdict == Verdict.PASSED) return null
        val details = (report.diagnostics.flatMap { it.renderWithCauses() } + listOfNotNull(report.failureDigest())).joinToString("\n")
        return details.takeIf { it.isNotBlank() }?.let { Redactor.STANDARD.redact(it).take(8000) }
    }

    private fun sourceUnchanged(r: Request): Outcome<Unit> = when (val s = git.run(GitOp.REV_PARSE, r.root, listOf("refs/heads/${r.sourceBranch}"))) {
        is Outcome.Failure -> s
        is Outcome.Success -> if (s.value.stdout.singleOrNull()?.trim() == r.source) Outcome.success(Unit)
            else denied("исходная ветка задачи изменилась после одобрения")
    }

    private fun status(path: String): Outcome<GitStatus> = when (val r = git.run(GitOp.API_STATUS, path, maxStdoutChars = 256 * 1024)) {
        is Outcome.Failure -> r
        is Outcome.Success -> if (r.value.stdout.count { it.startsWith("# branch.oid ") } != 1 ||
            r.value.stdout.count { it.startsWith("# branch.head ") } != 1) denied("Git не подтвердил HEAD и ветку")
            else GitStatus.parse(r.value.stdout)
    }

    private fun denied(message: String): Outcome.Failure = Outcome.failure(DiagCode.STATE_CONFLICT, message)

    companion object {
        /** Публичные хеши свидетельства сохраняются, произвольные строки команд/диагностики маскируются. */
        fun redactedEvidence(value: JsonObject): Outcome<JsonObject> {
            val text = Redactor.STANDARD.redactLine(CanonicalJson.write(value))
            val safe = JsonParser().parse(text).valueOrNull() as? JsonObject
                ?: return Outcome.failure(DiagCode.STORAGE_CORRUPTED, "не удалось подготовить свидетельство для просмотра")
            val fields = safe.fields.toMutableMap()
            for (key in listOf("base", "source", "candidate", "planHash", "reportHash")) {
                val hash = (value[key] as? JsonString)?.value
                if (hash != null && TaskCommit.HASH.matches(hash)) fields[key] = JsonString(hash)
            }
            val report = value["report"] as? JsonObject
            val safeReport = safe["report"] as? JsonObject
            val commit = (report?.get("commit") as? JsonString)?.value
            if (safeReport != null && commit != null && TaskCommit.HASH.matches(commit) && report["commit"] == value["candidate"])
                fields["report"] = JsonObject(safeReport.fields + ("commit" to JsonString(commit)))
            return Outcome.success(JsonObject(fields))
        }

        /** Только чтение свидетельства для человека; этот документ никогда не разрешает продвижение refs. */
        fun readEvidence(value: JsonObject, project: ProjectId, task: TaskId): Outcome<JsonObject> {
            val diags = DiagnosticCollector()
            val fields = JsonFields(value, "$", diags)
            FormatHeader.read(fields, "dpai.integration-check", 1..1, diags)
            fun invalid(message: String) { diags.error(DiagCode.STORAGE_CORRUPTED, message) }
            if (fields.string("project") != project.value || fields.string("task") != task.value)
                invalid("свидетельство интеграции другого проекта или задачи")
            val state = fields.string("state")
            if (state !in setOf("PREPARING", "CHECKING", "VERIFIED", "FAILED", "INCOMPLETE", "BLOCKED")) invalid("неизвестное состояние проверки интеграции")
            for (name in listOf("approval", "root", "target", "sourceBranch", "worktree", "reference")) {
                if (fields.string(name).isNullOrBlank()) invalid("нет привязки интеграции: $name")
            }
            for (name in listOf("base", "source")) {
                if (fields.string(name)?.let(TaskCommit.HASH::matches) != true) invalid("некорректный коммит интеграции: $name")
            }
            val candidate = fields.optString("candidate")
            if (candidate != null && !TaskCommit.HASH.matches(candidate)) invalid("некорректный кандидат интеграции")
            val level = fields.string("level")
            if (level !in VerifyLevel.entries.map { it.name }) invalid("неизвестный уровень проверки")
            if (fields.string("planHash")?.matches(Regex("[0-9a-f]{64}")) != true) invalid("некорректный хеш профиля интеграции")
            fields.long("timestamp")
            val report = fields.raw("report")
            val reportHash = fields.optString("reportHash")
            fields.optString("failure")
            if (report != JsonNull && report != null) {
                if (report !is JsonObject || reportHash != Hashing.sha256(report).hex ||
                    report["commit"] != candidate?.let(::JsonString) || report["project"] != JsonString(project.value) ||
                    report["level"] != level?.let(::JsonString))
                    invalid("отчёт не соответствует кандидату интеграции")
                else if (!validReport(report)) invalid("состав и итог отчёта интеграции противоречат друг другу")
            } else if (reportHash != null) invalid("хеш отчёта без отчёта")
            if (state == "PREPARING" && candidate != null) invalid("кандидат до начала проверки")
            if (state in setOf("PREPARING", "CHECKING") && report is JsonObject) invalid("отчёт до завершения проверки")
            if (state in setOf("CHECKING", "VERIFIED", "FAILED", "INCOMPLETE") && candidate == null)
                invalid("нет коммита кандидата интеграции")
            if (state in setOf("FAILED", "INCOMPLETE") && (report !is JsonObject || report["verdict"] != state?.let(::JsonString)))
                invalid("состояние интеграции не соответствует отчёту")
            if (state == "VERIFIED" && (candidate == null || report !is JsonObject || report["verdict"] != JsonString("PASSED")))
                invalid("успех интеграции без успешного отчёта кандидата")
            fields.finish()
            return if (diags.hasErrors) Outcome.Failure(diags.all) else Outcome.success(value, diags.all)
        }

        /** При интеграции базовая линия не используется: обязательный отказ не может стать PASS. */
        private fun validReport(report: JsonObject): Boolean {
            if (report["format"] != JsonString(VerificationReport.FORMAT) ||
                report["version"] != JsonNumber.of(VerificationReport.VERSION)) return false
            val steps = (report["steps"] as? JsonArray)?.items ?: return false
            val names = mutableSetOf<String>()
            val required = mutableListOf<String>()
            for (value in steps) {
                val step = value as? JsonObject ?: return false
                val name = (step["name"] as? JsonString)?.value ?: return false
                if (name.isBlank() || !names.add(name)) return false
                val mandatory = (step["required"] as? JsonBool)?.value ?: return false
                val result = (step["result"] as? JsonString)?.value ?: return false
                if (result !in setOf("PASSED", "FAILED", "UNAVAILABLE")) return false
                if (mandatory) required += result
            }
            val verdict = when {
                "FAILED" in required -> Verdict.FAILED
                required.isEmpty() || "UNAVAILABLE" in required -> Verdict.INCOMPLETE
                else -> Verdict.PASSED
            }
            return report["verdict"] == JsonString(verdict.name)
        }
    }
}

package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.hashing.ContentHash
import com.dpsmpx.dpai.core.hashing.Hashing
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.result.map
import com.dpsmpx.dpai.core.result.then
import com.dpsmpx.dpai.orchestrator.commands.TaskPlan

/** Только для открытого редактора. Ни содержимое файлов, ни отпечатки не попадают в план и передачу. */
class AgentAcceptance private constructor(
    private val revision: String,
    private val profileRevision: String,
    private val step: TaskPlan.Step,
    private val rules: String,
    private val result: String,
    private val files: Map<String, ContentHash>,
) {
    companion object {
        /** Проверяем предполагаемый результат до того, как он откроет зависимые шаги. */
        fun check(book: AgentBook, id: String, revision: String, profile: ContextProfile,
                  read: (String, Long) -> Outcome<ByteArray>,
                  stillCurrent: () -> Outcome<Unit> = { Outcome.success(Unit) }): Outcome<AgentAcceptance> =
            book.checked(profile).then { steps ->
                val step = steps.singleOrNull { it.slug == id }
                val rules = book.checks[id]
                val result = book.results[id]
                if (step == null || rules == null || result == null)
                    return@then Outcome.failure(DiagCode.STATE_CONFLICT, "Нет результата или условий шага $id")
                val files = mutableMapOf<String, ContentHash>()
                AgentChecks.verify(rules, step.scope, profile) { path, limit ->
                    stillCurrent().then { read(path, limit) }.map { bytes ->
                        files[path] = Hashing.sha256(bytes)
                        bytes
                    }
                }.then { stillCurrent() }.map { AgentAcceptance(revision, profile.revision, step, rules, result, files) }
            }

        /** Один и тот же файл может участвовать в приёмке нескольких независимых шагов. */
        internal fun confirm(book: AgentBook, steps: List<TaskPlan.Step>, revision: String, profile: ContextProfile,
                             verified: Map<String, AgentAcceptance>, read: (String, Long) -> Outcome<ByteArray>): Outcome<Unit> {
            val current = mutableMapOf<String, ContentHash>()
            val profileRevision = profile.revision
            for ((id, check) in verified) {
                if (check.revision != revision || check.profileRevision != profileRevision ||
                    check.step.slug != id || check.step !in steps || check.rules != book.checks[id] || check.result != book.results[id])
                    return Outcome.failure(DiagCode.STATE_CONFLICT, "Шаг $id, дерево или профиль изменились. Повторите проверку")
                for ((path, expected) in check.files) {
                    val actual = current.getOrPut(path) {
                        when (val bytes = read(path, AgentChecks.MAX_BYTES)) {
                            is Outcome.Failure -> return bytes
                            is Outcome.Success -> Hashing.sha256(bytes.value)
                        }
                    }
                    if (actual != expected)
                        return Outcome.failure(DiagCode.STATE_CONFLICT, "Файл $path изменился после проверки шага $id. Проверьте его заново")
                }
            }
            return Outcome.success(Unit)
        }
    }
}

package com.dpsmpx.dpai.ui

import com.dpsmpx.dpai.contexts.ContextBinding
import com.dpsmpx.dpai.contexts.ContextPacket
import com.dpsmpx.dpai.contexts.ContextProfile
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.result.Outcome

/** Сверка одного хода API. Недоступный Git, пустой репозиторий и известный коммит различаются. */
class ApiContextEvidence(
    private val binding: ContextBinding,
    private val readHead: () -> Outcome<String?>,
    private val hashes: (Collection<String>) -> Outcome<Map<String, String?>>,
) {
    enum class State { CURRENT, CHANGED, UNVERIFIED }

    private data class Head(val commit: String?)
    private var baseline: Head? = null
    private var changed = false
    private val observed = linkedMapOf<String, String?>()
    val commit: String? get() = baseline?.commit
    val known: Boolean get() = baseline != null
    val sources: Map<String, String?> get() = observed.toMap()
    var incomplete = false
        private set

    private fun head(): Outcome<Head?> = when (val r = readHead()) {
        is Outcome.Success -> Outcome.success(Head(r.value))
        is Outcome.Failure -> if (r.errors.all { it.code in unavailable }) {
            incomplete = true
            Outcome.success(null)
        } else r
    }

    /** Смена во время сборки допускает одну повторную сборку до отправки, без вызова модели. */
    fun packet(initial: Boolean, build: (String?) -> Outcome<ContextPacket>): Outcome<ContextPacket> {
        var retryHead: Head? = null
        repeat(2) { attempt ->
            val start = retryHead ?: when (val r = head()) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
            val packet = when (val r = build(start?.commit)) { is Outcome.Failure -> return r; is Outcome.Success -> r }
            val actual = when (val r = hashes(packet.value.stamps.keys)) {
                is Outcome.Failure -> if (attempt == 0 && r.errors.all { it.code == DiagCode.STATE_CONFLICT }) return@repeat else return r
                is Outcome.Success -> r.value
            }
            val end = when (val r = head()) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
            if (end != null && end != start || !packet.value.fresh(binding, actual, start?.commit)) {
                retryHead = end
                return@repeat
            }
            if (initial) {
                baseline = start
                observed.clear()
                changed = false
                observe(packet.value.stamps)
            } else if (start != null && start != baseline) {
                // Дополнительный пакет не делает ранее отправленные данные актуальными.
                changed = true
            }
            return packet
        }
        return Outcome.failure(DiagCode.STATE_CONFLICT, "проект продолжает меняться при сборке контекста. Дождитесь окончания изменений")
    }

    /** Храним только допустимые ссылки документа переписки. Свои записи обновляют прежний хеш. */
    fun observe(stamps: Map<String, String?>, ownChange: Boolean = false) {
        for ((path, hash) in stamps) {
            if (!ContextProfile.path(path) || path !in observed && observed.size >= 128) {
                incomplete = true
                continue
            }
            if (!ownChange && path in observed && observed[path] != hash) changed = true
            observed[path] = hash
        }
    }

    fun check(): Outcome<State> {
        if (changed) return Outcome.success(State.CHANGED)
        val now = when (val r = head()) { is Outcome.Failure -> return r; is Outcome.Success -> r.value }
        if (now != null && now != baseline) return Outcome.success(State.CHANGED)
        return when (val r = hashes(observed.keys)) {
            // Удалённый каталог или недоступный источник требует свежей выборки с проверкой правил.
            is Outcome.Failure -> if (r.errors.all { it.code == DiagCode.STATE_CONFLICT }) Outcome.success(State.CHANGED) else r
            is Outcome.Success -> Outcome.success(when {
                r.value != observed -> State.CHANGED
                now == null -> State.UNVERIFIED
                else -> State.CURRENT
            })
        }
    }

    /** Не запускаем действие модели по старому снимку. Новый раунд получит свежий контекст. */
    fun authorizeAction(): Outcome<Unit> = when (val r = check()) {
        is Outcome.Failure -> r
        is Outcome.Success -> when (r.value) {
            State.CURRENT -> Outcome.success(Unit)
            State.UNVERIFIED -> Outcome.failure(DiagCode.WORKTREE_OWNED, "не удалось сверить Git перед действием. Проверьте проект заново")
            State.CHANGED -> Outcome.failure(DiagCode.STATE_CONFLICT, "проект изменился, действие не начато. Проверьте обновлённый контекст и перечитайте нужные файлы")
        }
    }

    private companion object {
        val unavailable = setOf(DiagCode.WORKTREE_OWNED, DiagCode.PROCESS_TIMEOUT, DiagCode.GIT_COMMAND_FAILED,
            DiagCode.GIT_OUTPUT_INVALID, DiagCode.PROCESS_START_FAILED, DiagCode.SSH_CONNECTION_FAILED, DiagCode.UNSUPPORTED)
    }
}

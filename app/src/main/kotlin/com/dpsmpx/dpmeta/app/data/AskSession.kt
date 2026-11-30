package com.dpsmpx.dpmeta.app.data

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dpsmpx.dpai.core.clock.Clock
import com.dpsmpx.dpai.core.clock.RandomSource
import com.dpsmpx.dpai.core.diagnostics.DiagCode
import com.dpsmpx.dpai.core.ids.IdGenerator
import com.dpsmpx.dpai.core.ids.IdKinds
import com.dpsmpx.dpai.core.ids.OperationId
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpai.core.serialization.JsonObject
import com.dpsmpx.dpmeta.app.screens.AskActions
import java.util.concurrent.Executors

/**
 * Разговор «Спросить Claude» (F-21) — один на процесс: ответ идёт в своём потоке и
 * переживает поворот экрана и уход с экрана; экран только читает состояние. История
 * читается и пишется через [AskStore]; запрос уходит мостом оболочки к подсистеме «AI».
 */
object AskSession {
    /** Ответ, который идёт сейчас: текст до сих пор и что модель читает. */
    data class Running(val id: Long, val model: String, val text: String = "", val step: String? = null)

    /** Мост к «AI»: вопрос с инструментами; его даёт активность (оболочка `:shell`). */
    interface Bridge {
        fun binding(profile: String): String?

        fun ask(
            request: AskActions.Request,
            onCancel: (() -> Unit) -> Unit,
            onText: (String) -> Unit,
            tool: (String, JsonObject) -> Pair<String, Boolean>,
        ): Outcome<AskActions.Answer>
    }

    /**
     * Ответ начат и кончен (F-58; D-161): служба переднего плана на время ответа и событие
     * «ответ готов», если приложение не на экране. [profile] — профиль ответа.
     */
    interface Watcher {
        fun started()
        fun finished(ok: Boolean, profile: String?)
    }

    @Volatile
    private var watcher: Watcher? = null

    /** Поставить [Watcher] — один раз на процесс (оболочка Android). */
    fun watch(w: Watcher) {
        if (watcher == null) watcher = w
    }

    /** История и выбор автора; `null` — ещё не прочитаны. */
    var saved by mutableStateOf<AskActions.Saved?>(null)
        private set
    var running by mutableStateOf<Running?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var queueProblem by mutableStateOf<String?>(null)
        private set

    /** История или очередь не прочитана либо не записана. */
    var problem by mutableStateOf<String?>(null)
        private set

    private enum class Source { DIRECT, QUEUE, POLL }

    private val ids = IdGenerator(Clock.SYSTEM, RandomSource.secure())
    private val main = Handler(Looper.getMainLooper())
    private val disk = Executors.newSingleThreadExecutor { r -> Thread(r, "dpmeta-ask-store").apply { isDaemon = true } }
    private var store: AskStore? = null
    private var loadStarted = false
    private var sequence = 0L
    private var queuedAfter: Long? = null
    private var finishAfterSave: (() -> Unit)? = null
    private var active: Call? = null

    private class Call {
        @Volatile var stopped = false
            private set
        private var cancel: (() -> Unit)? = null
        @Synchronized fun install(action: () -> Unit) {
            cancel = action
            if (stopped) action()
        }
        @Synchronized fun stop() {
            stopped = true
            cancel?.invoke()
        }
    }

    /** Чтение истории — один раз на процесс, с фонового потока. */
    internal fun load(store: AskStore) {
        if (loadStarted) return
        loadStarted = true
        disk.execute {
            val r = store.load()
            main.post {
                when (r) {
                    is Outcome.Success -> {
                        this.store = store
                        saved = r.value
                        if (r.value.queued != null) queueProblem = "Очередь восстановлена. Верните вопрос в черновик перед отправкой."
                    }
                    is Outcome.Failure -> problem = r.errors.first().message.replaceFirstChar { it.uppercase() } + ". Копия сохранена на устройстве."
                }
            }
        }
    }

    private fun persist(next: AskActions.Saved, done: (Outcome<Unit>) -> Unit = {}) {
        val s = store
        if (s == null || saving) {
            done(refused("Подождите сохранения переписки"))
            return
        }
        saving = true
        disk.execute {
            val r = s.save(next)
            main.post {
                saving = false
                if (r is Outcome.Success) saved = next
                problem = (r as? Outcome.Failure)?.errors?.first()?.message?.replaceFirstChar { it.uppercase() }
                val settled = finishAfterSave
                finishAfterSave = null
                done(r)
                settled?.invoke()
            }
        }
    }

    /** Выбор автора: профиль, модель, effort — запоминается вместе с историей. */
    fun choose(profile: String?, model: String?, effort: String?) {
        val s = saved ?: return
        if (running != null || s.queued != null) return
        persist(s.copy(profile = profile, model = model, effort = effort))
    }

    /** «Новый разговор»: история стирается; идущий ответ прерывается. */
    fun clear() {
        val s = saved ?: return
        if (saving) return
        stop()
        persist(s.copy(entries = emptyList(), queued = null)) { result ->
            if (result is Outcome.Success) forgetQueue()
        }
    }

    fun stop() { active?.stop() }

    fun returnToDraft(expected: AskActions.Prompt, done: (Outcome<AskActions.Prompt>) -> Unit) {
        val s = saved
        if (s == null || s.queued !== expected) {
            done(refused("Отложенный вопрос уже изменился"))
            return
        }
        persist(s.copy(queued = null, profile = expected.profile, model = expected.model, effort = expected.effort)) { result ->
            when (result) {
                is Outcome.Success -> {
                    forgetQueue()
                    done(Outcome.success(expected))
                }
                is Outcome.Failure -> done(result)
            }
        }
    }

    /** Поставить вопрос в отсрочку можно только после ответа, который виден в этот момент. */
    fun send(bridge: Bridge, snapshot: () -> AskActions.Snapshot, prompt: AskActions.Prompt, after: Long?, done: (Outcome<Unit>) -> Unit) {
        val current = saved
        val error = when {
            current == null -> "Хранилище переписки недоступно"
            current.queued != null -> "В очереди уже есть вопрос"
            running?.id != after || active?.stopped == true -> "Состояние ответа изменилось. Проверьте кнопку и повторите отправку"
            after != null && prompt.binding == null -> "Профиль и режим ИИ недоступны. Откройте чат снова"
            else -> prompt.refusal()
        }
        if (error != null || current == null) {
            done(refused(error ?: "Переписка недоступна"))
            return
        }
        if (after == null) start(current, bridge, snapshot, prompt, Source.DIRECT, done)
        else persist(current.copy(queued = prompt)) { result ->
            if (result is Outcome.Success) queuedAfter = after
            done(result)
        }
    }

    fun answerPoll(bridge: Bridge, snapshot: () -> AskActions.Snapshot, id: OperationId, option: Int?, text: String,
                   done: (Outcome<Unit>) -> Unit) {
        val current = saved
        if (current == null || running != null || saving) {
            done(refused("Подождите завершения ответа или сохранения переписки"))
            return
        }
        val (answered, prompt) = current.answerPoll(id, option, text) ?: run {
            done(refused("Опрос закрыт или выбран недопустимый ответ"))
            return
        }
        disk.execute {
            val binding = runCatching { bridge.binding(prompt.profile) }.getOrNull()
            main.post {
                when {
                    saved !== current || running != null || saving -> done(refused("Переписка изменилась. Проверьте опрос"))
                    binding == null || binding != prompt.binding -> done(refused("Профиль, ключ или режим ИИ изменились"))
                    else -> start(answered, bridge, snapshot, prompt, Source.POLL, done)
                }
            }
        }
    }

    private fun forgetQueue() {
        queuedAfter = null
        queueProblem = null
    }

    private fun start(current: AskActions.Saved, bridge: Bridge, snapshot: () -> AskActions.Snapshot, prompt: AskActions.Prompt,
                      source: Source, done: (Outcome<Unit>) -> Unit = {}) {
        val asked = AskActions.Entry(true, prompt.question.trim(), Clock.SYSTEM.now().epochMillis, file = prompt.file, fileText = prompt.fileText)
        val next = current.plus(asked).copy(profile = prompt.profile,
            model = prompt.model, effort = prompt.effort, queued = current.queued.takeIf { source == Source.POLL })
        // Реплика и состояние опроса или очереди записываются вместе до сетевого вызова.
        persist(next) { result ->
            if (result is Outcome.Success) {
                if (source != Source.POLL) forgetQueue()
                launch(bridge, snapshot, prompt, asked, next, source)
            } else if (source == Source.QUEUE) queueProblem = result.errors.first().message
            done(result)
        }
    }

    private fun launch(bridge: Bridge, snapshot: () -> AskActions.Snapshot, prompt: AskActions.Prompt, asked: AskActions.Entry,
                       current: AskActions.Saved, source: Source) {
        val id = ++sequence
        val call = Call()
        val snap = snapshot()
        active = call
        running = Running(id, prompt.model)
        watcher?.started()
        Thread {
            val started = Clock.SYSTEM.monotonicNanos()
            var measured = ChatTokens()
            val activity = ChatTools.Recorder(Clock.SYSTEM)
            val request = AskActions.Request(prompt.profile, prompt.model, prompt.effort, AskActions.system(snap, AskActions.attachedDocument(asked)),
                AskActions.turns(current.entries), AskActions.TOOLS, prompt.binding.takeIf { source != Source.DIRECT },
                onToolRoundUsage = { input, output -> measured += ChatTokens.of(input, output) })
            val text = StringBuilder()
            val r = try {
                bridge.ask(
                    request,
                    onCancel = call::install,
                    onText = { piece ->
                        val now = synchronized(text) { text.append(piece).toString() }
                        main.post { if (running?.id == id) running = Running(id, prompt.model, now) }
                    },
                    tool = { name, input ->
                        main.post { if (running?.id == id) running = running?.copy(step = "Читаю данные: " + stepTitle(name)) }
                        val observed = activity.begin(name, AskActions.TOOLS.firstOrNull { it.name == name }?.description)
                        val result = try {
                            AskActions.run(snap, name, input)
                        } catch (failure: RuntimeException) {
                            activity.finish(observed, ChatToolState.FAILED)
                            throw failure
                        }
                        val state = if (result.second) ChatToolState.FAILED else ChatToolState.FINISHED
                        activity.finish(observed, state, result.first.toByteArray(Charsets.UTF_8).size.toLong())
                        result
                    },
                )
            } catch (e: RuntimeException) {
                Outcome.failure(DiagCode.INTERNAL_ERROR, "сбой: ${e.javaClass.simpleName}", "ask")
            }
            val at = Clock.SYSTEM.now().epochMillis
            val entry = when (r) {
                is Outcome.Success -> AskActions.entry(r.value, prompt.model, at)
                is Outcome.Failure -> {
                    val e = r.errors.first()
                    val note = if (e.code == DiagCode.CANCELLED_BY_USER) "прервано" else "ответ не получен: ${e.message}"
                    AskActions.Entry(false, synchronized(text) { text.toString() }, at, prompt.model, note, failed = true)
                }
            }.let { e ->
                val tokens = when {
                    measured.empty -> ChatTokens.of(e.inputTokens, e.outputTokens)
                    r is Outcome.Failure -> measured.copy(incomplete = true)
                    else -> measured
                }
                e.copy(work = ChatWork(tokens, ((Clock.SYSTEM.monotonicNanos() - started) / 1_000_000).coerceAtLeast(0), activity.snapshot()))
            }
            main.post {
                val finish = { finish(id, call, asked, entry, r, bridge, snapshot, prompt) }
                if (saving) finishAfterSave = finish else finish()
            }
        }.start()
    }

    private fun finish(id: Long, call: Call, asked: AskActions.Entry, entry: AskActions.Entry, answer: Outcome<AskActions.Answer>,
                       bridge: Bridge, snapshot: () -> AskActions.Snapshot, prompt: AskActions.Prompt) {
        if (running?.id != id) return
        val latest = saved
        val completed = answer.valueOrNull()
        val recorded = if (completed != null && !call.stopped) AskActions.withPoll(entry, completed, prompt) { ids.next(IdKinds.OPERATION) } else entry
        fun settled(savedAnswer: Boolean) {
            running = null
            active = null
            watcher?.finished(savedAnswer && answer.isSuccess, prompt.profile)
            if (queuedAfter != id) return
            queuedAfter = null
            val queued = saved?.queued ?: return
            val waitingForPoll = recorded.poll != null
            when {
                savedAnswer && AskActions.deliveredAfter(answer, call.stopped, waitingForPoll) ->
                    resumeQueued(bridge, snapshot, queued)
                savedAnswer && waitingForPoll -> queueProblem = "Модель задала вопрос. Отложенное сообщение сохранено."
                else -> queueProblem = "Предыдущий ответ прерван или не сохранён. Верните вопрос в черновик."
            }
        }
        if (latest == null || latest.entries.lastOrNull() != asked) {
            settled(false)
            return
        }
        persist(latest.plus(recorded)) { settled(it.isSuccess) }
    }

    private fun resumeQueued(bridge: Bridge, snapshot: () -> AskActions.Snapshot, prompt: AskActions.Prompt) {
        disk.execute {
            val binding = runCatching { bridge.binding(prompt.profile) }.getOrNull()
            main.post {
                val current = saved ?: return@post
                if (current.queued !== prompt || running != null) return@post
                if (binding == null || binding != prompt.binding || saving) {
                    queueProblem = "Профиль или режим ИИ нужно проверить. Верните вопрос в черновик."
                } else start(current, bridge, snapshot, prompt, Source.QUEUE)
            }
        }
    }

    private fun refused(message: String) = Outcome.failure(DiagCode.STATE_CONFLICT, message)

    private fun stepTitle(tool: String): String = when (tool) {
        "ecosystem_summary" -> "сводка и проекты"
        "project_card" -> "карточка проекта"
        "pull_requests" -> "PR"
        "questions_to_author" -> "вопросы автору (архив)"
        "recent_events" -> "лента событий"
        "metric_history" -> "история числа"
        else -> tool
    }
}

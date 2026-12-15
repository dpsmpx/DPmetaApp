package com.dpsmpx.dpmeta.shell

import com.dpsmpx.dpai.chatui.StudioAppearance
import com.dpsmpx.dpai.chatui.StudioTheme
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dpsmpx.dpai.core.clock.ManualClock
import com.dpsmpx.dpai.core.clock.Timestamp
import com.dpsmpx.dpai.core.measure.ChatToolCall
import com.dpsmpx.dpai.core.measure.ChatToolState
import com.dpsmpx.dpai.core.measure.ChatTools
import com.dpsmpx.dpai.core.measure.ChatTokens
import com.dpsmpx.dpai.core.measure.ChatWork
import com.dpsmpx.dpai.core.measure.Measure
import com.dpsmpx.dpai.core.result.Outcome
import com.dpsmpx.dpmeta.app.screens.Screens
import com.dpsmpx.dpmeta.app.ui.Loader
import com.dpsmpx.dpmeta.app.ui.PultApp
import com.dpsmpx.dpmeta.app.ui.PultView
import com.dpsmpx.dpmeta.model.ProjectList
import com.dpsmpx.dpai.core.serialization.JsonParser
import com.dpsmpx.dpmeta.metrics.EcosystemState
import com.dpsmpx.dpmeta.sync.DirectoryReader
import com.dpsmpx.dpmeta.sync.Sync
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "ru-rRU-w360dp-h800dp-xhdpi", application = android.app.Application::class)
class ScreenshotsTest {
    private val dir = File(System.getProperty("screenshots.dir") ?: error("нет screenshots.dir")).apply { mkdirs() }
    private val corpus = Path.of(System.getProperty("corpus.ecosystem") ?: error("нет corpus.ecosystem"))
    private val now = Timestamp(Instant.parse("2026-11-13T09:00:00Z").toEpochMilli())

    private fun state(): EcosystemState {
        val reg = ProjectList.parse(JsonParser().parse(Files.readString(corpus.resolve("projects.json"))).valueOrNull()!!).valueOrNull()!!.forSync()
        val r = Sync.run(Sync.plan(reg), DirectoryReader(corpus), ManualClock(now))
        return EcosystemState.derive(reg, r.observations, r.failures, null, now)
    }

    private val loader = object : Loader {
        override fun directory(project: String, dir: String, done: (Outcome<List<com.dpsmpx.dpmeta.github.GitHub.Entry>>) -> Unit) = done(Outcome.success(emptyList()))
        override fun document(project: String, path: String, done: (Outcome<String>) -> Unit) = done(Outcome.success(""))
    }

    /** Снимок: имя PNG и экран. */
    private class Shot(val name: String, val prepare: () -> Unit = {}, val content: @Composable () -> Unit)

    private fun pult(goTo: com.dpsmpx.dpai.ui.AppSection?, name: String): Shot {
        val repository = checkNotNull(com.dpsmpx.dpai.core.git.RepoRef.parse("example/Alpha").valueOrNull())
        val projects = name == "pult-projects"
        val view = PultView(
            state(), "", hasToken = true, busy = false,
            ai = Screens.AiCounts(true, Measure.observed(2L), Measure.observed(1L), Measure.observed(0L)),
            projectRepositories = if (projects) mapOf("Alpha" to repository) else emptyMap(),
            local = if (projects) listOf(
                Screens.LocalProject("alpha", "Alpha", "телефон", "/root/projects/example/Alpha", true, inApp = true, repo = repository),
                Screens.LocalProject("local", "Local tools", "ПК", "C:/code/local-tools", false),
            ) else null,
        )
        return Shot(name) {
            StudioTheme {
                PultApp(
                    view, loader, onSync = {}, onSaveToken = {}, onForgetToken = {}, onAi = {}, onIde = {}, goTo = goTo,
                    onNewProject = if (projects) ({}) else null,
                    settingsDocument = { query, projects, about -> com.dpsmpx.dpai.android.SettingsDocument(projects, query, about = about) {} },
                )
            }
        }
    }

    private fun ai(tab: com.dpsmpx.dpai.ui.AiTab, name: String): Shot {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val model = com.dpsmpx.dpai.android.DemoModel.get(app)
        val controller = com.dpsmpx.dpai.android.Controller.get(app.filesDir)
        return Shot(name) {
            StudioTheme {
                com.dpsmpx.dpai.android.DpaiApp(model, controller, com.dpsmpx.dpai.android.Incoming(tab = tab.name))
            }
        }
    }

    /** Локальное синтетическое дерево: без установки Linux, SSH и исполнения команд. */
    private fun workspace(full: Boolean): Shot {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val model = com.dpsmpx.dpai.android.DemoModel.get(app)
        val controller = com.dpsmpx.dpai.android.Controller.get(app.filesDir)
        return Shot(if (full) "workspace-full" else "workspace-simple", prepare = {
            // В приложении это делает MainActivity; тест использует безопасную ComponentActivity без служб.
            val editorState = Class.forName("com.dpsmpx.dpai.android.IdeState")
            editorState.getMethod("install", android.content.Context::class.java).invoke(editorState.getField("INSTANCE").get(null), app)
            if (controller.project() == null) {
                val target = controller.addInApp(com.dpsmpx.dpai.core.ids.IdKinds.TARGET.trusted("tgt_" + "0".repeat(26))).valueOrNull()!!
                val project = com.dpsmpx.dpai.ui.ProjectEntry(
                    com.dpsmpx.dpai.core.ids.IdKinds.PROJECT.trusted("prj_" + "0".repeat(26)), com.dpsmpx.dpai.core.ids.IdKinds.REPOSITORY.trusted("rep_" + "0".repeat(26)),
                    target.id, "/root/projects/sample", "/root/worktrees/sample", "feature/sample", emptyList())
                check(controller.putProject(project) is Outcome.Success)
                File(com.dpsmpx.dpai.android.GuestPaths.home(app), "projects/sample").apply { mkdirs() }
                    .resolve("README.md").writeText("# Sample project\n")
            }
            val look = StudioAppearance.read(app)
            StudioAppearance.write(app, look.copy(presentation = if (full) com.dpsmpx.dpai.ui.UiLook.Presentation.FULL else com.dpsmpx.dpai.ui.UiLook.Presentation.SIMPLE))
        }) {
            StudioTheme {
                com.dpsmpx.dpai.android.DpaiApp(model, controller, com.dpsmpx.dpai.android.Incoming(tab = "FILES", workspace = true))
            }
        }
    }

    private var selectionCopied = false

    /** Состояния общего интерфейса: обычный вопрос, очередь CLI и поток ответа. */
    private fun chat(name: String, queued: Boolean = false, streaming: Boolean = false): Shot = Shot(name) {
        StudioTheme {
            if (name == "chat-api") com.dpsmpx.dpai.chatui.Clipboard.Sensitive {
                val clipboard = androidx.compose.ui.platform.LocalClipboard.current
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText("selection", "sample")))
                    selectionCopied = true
                }
            }
            androidx.compose.material3.Surface {
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize()) {
                    com.dpsmpx.dpai.chatui.ChatHeader(name, subtitle = "Sample project", onBack = {}, controls = { close ->
                        androidx.compose.material3.TextButton(onClick = close) { androidx.compose.material3.Text("Модели") }
                    })
                    com.dpsmpx.dpai.chatui.ChatMessageView(com.dpsmpx.dpai.chatui.ChatMessage("Проверь проект", "", mine = true))
                    val tools = ChatTools(1, 1, listOf(
                        ChatToolCall("read_file", "Чтение файла", false, ChatToolState.FINISHED, 100, 450),
                        ChatToolCall("run_automation", "Выполнение команды", true, ChatToolState.FINISHED, 3200, 280, 0),
                    ), 3300, 3300)
                    val usage = ChatWork(ChatTokens(8200), 38_000, tools)
                    com.dpsmpx.dpai.chatui.ChatMessageView(
                        com.dpsmpx.dpai.chatui.ChatMessage("## Проверка\n```kotlin\nval result = 42\n```\nГотово", "", work = usage.takeUnless { streaming }),
                        streaming = streaming,
                    )
                    com.dpsmpx.dpai.chatui.ChatTotalUsage(ChatTokens(1_220_000, incomplete = true))
                    com.dpsmpx.dpai.chatui.ChatComposer(if (queued) (1..30).joinToString("\n") { "Строка $it длинного черновика" } else "Следующий вопрос", {}, {}, canSend = !streaming,
                        voiceKey = name, queued = queued, onStop = if (queued || streaming) ({}) else null)
                }
            }
        }
    }

    /**
     * Все экраны — одним тестом в одном окне: диспетчер Compose запоминает Choreographer
     * первого теста песочницы Robolectric, и в следующих тестах эффекты (переход пульта,
     * вкладка «AI», загрузка данных) не идут. Каждый экран — своя композиция (`key`):
     * состояние прежнего снимка не переносится.
     */
    @Test
    fun screens() {
        val shots = listOf(
            pult(null, "pult-summary"),
            pult(com.dpsmpx.dpai.ui.AppSection.PROJECTS, "pult-projects"),
            pult(com.dpsmpx.dpai.ui.AppSection.SETTINGS, "settings"),
            pult(com.dpsmpx.dpai.ui.AppSection.HELP, "help"),
            ai(com.dpsmpx.dpai.ui.AiTab.SUMMARY, "ai-summary"),
            ai(com.dpsmpx.dpai.ui.AiTab.TASKS, "ai-tasks"),
            workspace(false),
            workspace(true),
            chat("chat-api"),
            chat("chat-cli", queued = true),
            chat("chat-pult", streaming = true),
            // Редактор с открытым файлом и IME проверяется отдельно на телефоне (docs/SCREENSHOTS.md).
        )
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var current by mutableStateOf(shots.first())
        var rendered: String? = null
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        activity.setContent {
            val shot = current
            key(shot.name) { androidx.compose.runtime.SideEffect { rendered = shot.name }; shot.content() }
        }
        val hashes = mutableSetOf<String>()
        for (shot in shots) {
            shot.prepare()
            current = shot
            settle()
            kotlin.test.assertEquals(shot.name, rendered, "должна выполниться композиция выбранного экрана")
            save(activity, shot.name)
            val bytes = File(dir, "${shot.name}.png").readBytes()
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            kotlin.test.assertTrue(hashes.add(hash), "${shot.name}: вместо нового экрана повторён прежний кадр")
        }
        // Выделение текста использует другой путь Compose, но должно защищать превью буфера так же, как кнопка.
        kotlin.test.assertTrue(selectionCopied, "путь копирования выделения должен действительно выполниться")
        val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
        kotlin.test.assertTrue(clipboard.primaryClipDescription?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
        com.dpsmpx.dpai.chatui.Clipboard.copy(activity, "copy", "sample", sensitive = true)
        kotlin.test.assertTrue(clipboard.primaryClipDescription?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
    }

    /**
     * Дать экрану устояться: эффекты Compose идут по главному циклу (его часы — фиктивные),
     * данные «AI» грузятся в фоновых потоках по настоящему времени. Главный цикл
     * прокручивается шагами, между ними — настоящее ожидание (без системных часов и сна).
     */
    private fun settle(seconds: Int = 4) {
        val looper = shadowOf(Looper.getMainLooper())
        val tick = java.util.concurrent.Semaphore(0)
        repeat(seconds * 20) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            looper.idleFor(java.time.Duration.ofMillis(50))
            tick.tryAcquire(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        looper.idleFor(java.time.Duration.ofMillis(16))
    }

    private fun save(activity: ComponentActivity, name: String) {
        val v = activity.window.decorView
        v.requestLayout()
        v.measure(android.view.View.MeasureSpec.makeMeasureSpec(v.width, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(v.height, android.view.View.MeasureSpec.EXACTLY))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

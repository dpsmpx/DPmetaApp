// Приложение DPmetaApp — своя оболочка (D-35), один APK (D-53, D-54): пульт :app первым экраном, оболочка «AI»
// (dpai/android, библиотека — DP_AI_Orcestrator:D-103) вкладкой. Личность пакета прежняя —
// com.dpsmpx.dpai (D-49): APK ставится поверх отдельной сборки «AI», данные и ключи Keystore
// сохраняются. Плагины, ключ выпуска и упаковка — convention-плагин dpai/build-logic, общий с
// отдельной сборкой «AI» (DP_AI_Orcestrator:D-102, D-103).
// Подключается только при Android SDK (settings.gradle.kts).
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins {
    id("dpai.android-application")
}

/**
 * Снимки экранов на JVM (docs/SCREENSHOTS.md): Robolectric с нативной графикой — только по
 * свойству dpmeta.screenshots (`tools/screenshots.sh`). Обычная сборка и проверки его не тянут:
 * «Android целиком» — 213 МБ. Образ — через Gradle, с проверкой суммы в verification-metadata.xml,
 * а не загрузкой из теста (как у тестов экранов DPpass, DPpass:D-86).
 */
val screenshots = providers.gradleProperty("dpmeta.screenshots").isPresent
// Один проверенный образ на запуск; стандартные снимки сохраняют API 36.
val testSdk = providers.gradleProperty("dpmeta.test.sdk").orElse("36").get()
require(testSdk in setOf("30", "36")) { "dpmeta.test.sdk: поддерживаются закреплённые образы 30 и 36" }
// Локальная IDE — основной APK (D-189): targetSdk 28 разрешает запуск исполняемых
// файлов из приватного Linux. Режим 36 остаётся явным выбором для диагностики.
// Ни minSdk, ни applicationId не меняются. execmem/JVM проверяются на самом телефоне.
// Старое свойство dpmeta.onDeviceBuild принимается для совместимости со скриптами.
val legacyOnDevice = providers.gradleProperty("dpmeta.onDeviceBuild").orNull
require(legacyOnDevice == null || legacyOnDevice in setOf("true", "false")) {
    "dpmeta.onDeviceBuild: true или false"
}
val targetSdkValue = providers.gradleProperty("dpmeta.targetSdk").orNull
val apkTargetSdk = (targetSdkValue ?: if (legacyOnDevice == "false") "36" else "28").let {
    require(it in setOf("28", "36")) { "dpmeta.targetSdk: поддерживаются 28 и 36" }
    it.toInt()
}
require(legacyOnDevice == null || targetSdkValue == null ||
    (legacyOnDevice == "true") == (apkTargetSdk == 28)) {
    "dpmeta.onDeviceBuild противоречит dpmeta.targetSdk"
}
val robolectricImage: Configuration = configurations.create("robolectricAndroid") {
    isCanBeConsumed = false
    isTransitive = false
}

/**
 * `versionCode` из версии DPmetaApp (D-54): `0.N.P-dev.M` → N·10000 + P·100 + M, выпуск `0.N.P` →
 * N·10000 + P·100 + 99. Растёт с этапами и сборками и всегда больше, чем у отдельной сборки «AI».
 */
fun versionCodeOf(version: String): Int {
    val m = Regex("""0\.(\d+)\.(\d+)(?:-dev\.(\d+))?""").matchEntire(version)
        ?: throw GradleException("версия $version — не 0.N.P или 0.N.P-dev.M (D-54)")
    val (stage, patch, dev) = m.destructured
    val build = if (dev.isEmpty()) 99 else dev.toInt().also { require(it in 1..98) { "dev.$it: номер сборки этапа — 1…98 (D-54)" } }
    return stage.toInt() * 10_000 + patch.toInt() * 100 + build
}

/** Короткий хеш HEAD для «О программе» (F-50): git недоступен или не репозиторий — «неизвестен». */
val buildCommit: Provider<String> = providers.exec {
    commandLine("git", "-C", rootProject.layout.projectDirectory.asFile.path, "rev-parse", "--short=12", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim().takeIf { h -> h.matches(Regex("^[0-9a-f]{7,40}$")) } ?: "неизвестен" }

android {
    namespace = "com.dpsmpx.dpmeta.shell"
    compileSdk = 37

    // Снимки экранов: ресурсы и манифест приложения — тестам; исходники снимков — только по свойству.
    if (screenshots) {
        testOptions.unitTests.isIncludeAndroidResources = true
        sourceSets["test"].kotlin.directories += listOf("src/screenshots/kotlin")
    }

    // Коммит сборки — строковым ресурсом (resValue): «О программе» в :app читает его по R (F-50).
    buildFeatures {
        resValues = true
    }

    defaultConfig {
        applicationId = "com.dpsmpx.dpai"
        minSdk = 30
        targetSdk = apkTargetSdk
        versionName = project.version.toString()
        versionCode = versionCodeOf(versionName!!)
        // Коммит сборки для «О программе» (F-50); без git (архив исходников) — «неизвестен».
        resValue("string", "dpmeta_build_commit", buildCommit.get())
    }

    // R8 (D-156): release — сжатие кода и ресурсов и оптимизация, без обфускации
    // (proguard-rules.pro); debug для apk_debug — без R8, как был.
    if (!providers.environmentVariable("DPAI_ARM64_SYSROOT").orNull.isNullOrBlank()) {
        // На телефоне JNI уже собран локальным clang; NDK для упаковки не нужен.
        packaging.jniLibs.keepDebugSymbols.add("**/*.so")
        buildTypes.configureEach { ndk.debugSymbolLevel = "NONE" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Предупреждения Lint — ошибки (CLAUDE.md, «Правила кода»). Код библиотек проверяет Lint своих
    // модулей по правилам их подсистем (пульт — :app, «AI» — dpai/android); здесь — модуль и
    // слитый манифест.
    lint {
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = false
        // Подавления — с причиной в самом файле (JGit, D-65): байт-код библиотек в APK Lint смотрит и так.
        lintConfig = file("lint.xml")
        // Основная сборка — targetSdk 28, чтобы Linux приложения мог запускать файлы.
        // Режим 36 задаётся явно: -Pdpmeta.targetSdk=36; minSdk остаётся 30.
        disable += "OldTargetApi"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

// Перечень внешних модулей именно runtime-конфигурации варианта, включая транзитивные.
// Используется уже разрешаемый Gradle граф, без дополнительных запросов POM или новых зависимостей.
abstract class RuntimeComponentAssets : DefaultTask() {
    @get:Input
    abstract val coordinates: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val archives: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val file = output.get().file("about/runtime-components.txt").asFile
        file.parentFile.mkdirs()
        file.writeText(coordinates.get().joinToString("\n", postfix = "\n"))
        // Только уже разрешённые внешние JAR/AAR. Пути архивов не распаковываются на диск.
        val notices = file.parentFile.resolve("notices")
        notices.deleteRecursively()
        notices.mkdirs()
        val index = sortedSetOf<String>()
        fun notice(name: String): Boolean {
            val base = name.substringAfterLast('/').uppercase()
            return Regex("(LICENSE|LICENCE|NOTICE|COPYRIGHT|COPYING|DEPENDENCIES)([._-].*)?|ABOUT\\.HTML").matches(base)
        }
        fun copy(origin: String, data: ByteArray) {
            require(data.size <= 512 * 1024) { "Oversized license notice: $origin" }
            if (data.isEmpty()) return
            val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            val name = "$hash.txt"
            val target = notices.resolve(name)
            if (!target.exists()) target.writeBytes(data)
            index += "$name\t" + origin.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
        }
        for (archive in archives.files.sortedBy { it.name }) {
            if (archive.extension.lowercase() !in setOf("jar", "aar")) continue
            ZipFile(archive).use { zip ->
                for (entry in zip.entries().asSequence().filterNot { it.isDirectory }) {
                    val origin = "${archive.name}!/${entry.name}"
                    if (notice(entry.name)) zip.getInputStream(entry).use { copy(origin, it.readNBytes(512 * 1024 + 1)) }
                    else if (archive.extension.equals("aar", true) &&
                        (entry.name == "classes.jar" || entry.name.startsWith("libs/") && entry.name.endsWith(".jar"))) {
                        ZipInputStream(zip.getInputStream(entry)).use { nested ->
                            while (true) {
                                val item = nested.nextEntry ?: break
                                if (!item.isDirectory && notice(item.name))
                                    copy("$origin!/${item.name}", nested.readNBytes(512 * 1024 + 1))
                                nested.closeEntry()
                            }
                        }
                    }
                }
            }
        }
        notices.resolve("index.tsv").writeText(index.joinToString("\n", postfix = if (index.isEmpty()) "" else "\n"))
    }
}
androidComponents.onVariants { variant ->
    val runtime = configurations.getByName("${variant.name}RuntimeClasspath")
    val inventory = tasks.register<RuntimeComponentAssets>("${variant.name}RuntimeComponentAssets") {
        coordinates.set(runtime.incoming.resolutionResult.rootComponent.map { root ->
            val visited = mutableSetOf<org.gradle.api.artifacts.component.ComponentIdentifier>()
            val names = sortedSetOf<String>()
            val queue = ArrayDeque<org.gradle.api.artifacts.result.ResolvedComponentResult>()
            queue.add(root)
            while (queue.isNotEmpty()) {
                val component = queue.removeFirst()
                if (!visited.add(component.id)) continue
                val id = component.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier
                if (id != null) names += "${id.group}:${id.module}:${id.version}"
                for (dependency in component.dependencies) {
                    if (dependency is org.gradle.api.artifacts.result.ResolvedDependencyResult) queue.add(dependency.selected)
                }
            }
            names.toList()
        })
        archives.from(runtime.incoming.artifactView {
            componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
        }.files)
        output.set(layout.buildDirectory.dir("generated/runtime-components/${variant.name}"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(inventory, RuntimeComponentAssets::output)
}

// Один исходник контроллера: APK получает его при сборке, копия кода вручную не ведётся.
abstract class SharedVerifyAssets : DefaultTask() {
    @get:InputFile
    abstract val controller: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val target = output.get().file("shared-verify/runtime.py").asFile
        target.parentFile.mkdirs()
        controller.get().asFile.copyTo(target, overwrite = true)
    }
}
val sharedVerifyAssets = tasks.register<SharedVerifyAssets>("sharedVerifyAssets") {
    controller.set(rootProject.layout.projectDirectory.file("tools/shared_verify/runtime.py"))
    output.set(layout.buildDirectory.dir("generated/shared-verify-assets"))
}
androidComponents.onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(sharedVerifyAssets, SharedVerifyAssets::output)
}
// AGP 9: модель Lint читает generated assets через preBuild, без зависимости от mergeAssets.
tasks.named("preBuild") { dependsOn(sharedVerifyAssets) }

dependencies {
    implementation(project(":app"))
    implementation("com.dpsmpx.dpai:android")
    // Числа строки «AI» сводки (D-76) — `Measure` ядра: передаются из «AI» в пульт через этот модуль.
    implementation("com.dpsmpx.dpai:core")
    // Разделы приложения для левой панели окна «AI» (D-112) — `AppSection` модели экранов.
    implementation("com.dpsmpx.dpai:ui")
    // DpmetaActivity наследует пульт — ComponentActivity нужна и на classpath компиляции.
    implementation(libs.activity.compose)
    // Слот документа настроек (D-112): оболочка передаёт блок пульта в документ «AI» — Compose на classpath.
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    if (screenshots) {
        testImplementation(libs.robolectric)
        testImplementation(libs.junit4)
        testImplementation(kotlin("test"))
        testImplementation(platform(libs.junit.bom))
        testRuntimeOnly(libs.junit.vintage.engine)
        testRuntimeOnly(libs.junit.platform.launcher)
        // Синтетическая экосистема корпуса — модели экранов пульта, как у ScreenSnapshotTest (:app).
        testImplementation(project(":core:sync"))
        testImplementation(project(":core:formats"))
        testImplementation(project(":core:metrics"))
        testImplementation(project(":core:notify"))
        robolectricImage(if (testSdk == "30") libs.robolectric.android30 else libs.robolectric.android.all)
    }
}

if (screenshots) {
    // Отдельная подготовка позволяет повторить сетевую загрузку до запуска тестов.
    // Sync получает только артефакт, уже сверенный Gradle; Robolectric остаётся offline.
    val imageDirectory = layout.buildDirectory.dir("robolectric-image")
    val prepareImage = tasks.register<Sync>("prepareRobolectricImage") {
        from(robolectricImage)
        into(imageDirectory)
    }
    // Prepare the actual debug unit-test build, not just its declared external
    // libraries: compiler plugins, generated resources and transformed runtime
    // artifacts also need repository metadata before the offline test invocation.
    // AGP creates these configurations/tasks during variant finalization.
    tasks.register("prepareScreenshotDependencies") {
        dependsOn(
            prepareImage,
            "compileDebugUnitTestKotlin",
            "compileDebugUnitTestJavaWithJavac",
            "processDebugUnitTestJavaRes",
            "generateDebugUnitTestConfig",
        )
        val libraries = objects.fileCollection()
        for (name in listOf("debugUnitTestCompileClasspath", "debugUnitTestRuntimeClasspath")) {
            val configuration = configurations.getByName(name)
            libraries.from(configuration.incoming.artifactView {
                componentFilter { it is org.gradle.api.artifacts.component.ModuleComponentIdentifier }
            }.files)
        }
        // Read the file collections, not a Provider derived from the Test task:
        // the latter would introduce an implicit dependency on executing tests.
        val uiTest = tasks.named<Test>("testDebugUnitTest").get()
        val runtime = objects.fileCollection().from(uiTest.classpath, uiTest.testClassesDirs)
        inputs.files(libraries, runtime)
        doLast {
            val count = libraries.files.size
            val runtimeCount = runtime.files.size
            check(count > 0 && runtimeCount > 0) { "Screenshot dependency classpath is empty" }
            println("Screenshot compile and runtime dependencies verified: $count external, $runtimeCount runtime files")
        }
    }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        inputs.files(prepareImage)
        // Robolectric ничего не скачивает сам: образ уже сверен Gradle.
        systemProperty("robolectric.offline", "true")
        systemProperty("robolectric.enabledSdks", testSdk)
        // Образ Android 16 заводит общую память через внутренности FileDescriptor JDK — только в JVM тестов.
        jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED")
        systemProperty("robolectric.dependency.dir", imageDirectory.get().asFile.absolutePath)
        val corpus = rootProject.layout.projectDirectory.dir("tests/corpus/ecosystem")
        inputs.dir(corpus).withPropertyName("corpus")
        systemProperty("corpus.ecosystem", corpus.asFile.absolutePath)
        // Куда класть PNG: по умолчанию — build/, docs/screenshots/ — свойством (tools/screenshots.sh).
        val out = providers.gradleProperty("dpmeta.screenshots.dir").orElse(layout.buildDirectory.dir("screenshots").get().asFile.path)
        systemProperty("screenshots.dir", out.get())
        outputs.upToDateWhen { false }
    }
}

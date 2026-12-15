// Пульт DPmetaApp (этап 3; ТЗ, §6.2, §9): Android-библиотека — экраны на Compose,
// модели экранов на чистом Kotlin (снимки — тестами на JVM), хранилище с Keystore,
// блокировка (F-45). Приложение одно (D-27, D-49): APK собирает модуль корня :shell
// (D-53); своего applicationId у пульта нет. Плагины — convention-плагин dpai/build-logic.
plugins {
    id("dpai.android-library")
}

android {
    namespace = "com.dpsmpx.dpmeta.app"
    compileSdk = 37

    defaultConfig {
        minSdk = 30
    }

    buildFeatures {
        compose = true
    }

    testOptions.unitTests.all {
        it.useJUnitPlatform()
        // Снимки экранов на JVM: состояние — синхронизацией синтетической экосистемы корпуса.
        val corpus = rootProject.layout.projectDirectory.dir("tests/corpus/ecosystem")
        it.inputs.dir(corpus).withPropertyName("corpus")
        it.systemProperty("corpus.ecosystem", corpus.asFile.absolutePath)
        it.systemProperty("snapshots.dir", layout.projectDirectory.dir("src/test/snapshots").asFile.absolutePath)
        it.inputs.dir(layout.projectDirectory.dir("src/test/snapshots")).withPropertyName("snapshots")
        // Регрессия шаблонов уведомлений проверяет именно данные, включаемые в APK.
        it.systemProperty("corpus.repo", rootProject.layout.projectDirectory.asFile.absolutePath)
        for (name in listOf("events", "alerts")) {
            it.inputs.file(rootProject.layout.projectDirectory.file("config/$name.toml")).withPropertyName("config:$name")
        }
    }

    // Предупреждения Lint — ошибки (CLAUDE.md, «Правила кода»).
    lint {
        warningsAsErrors = true
        abortOnError = true
        // Подавления — с причиной в самом файле (JGit, D-65).
        lintConfig = file("lint.xml")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Шаблоны поручений (F-23), команды (F-40), события и правила тревог (D-85)
// из config/ — в assets APK. Панели проектов автора сняты D-176.
// Документы происхождения — в assets/about/ («О программе», F-50).
val pultAssets = tasks.register<Sync>("pultAssets") {
    from(rootProject.layout.projectDirectory.dir("config/briefs")) {
        include("*.md")
        into("briefs")
    }
    from(rootProject.layout.projectDirectory.file("config/commands.toml"))
    from(rootProject.layout.projectDirectory.file("config/events.toml"))
    from(rootProject.layout.projectDirectory.file("config/alerts.toml"))
    // «О программе» (F-50, A-12): лицензии компонентов — документы происхождения как есть.
    from(rootProject.layout.projectDirectory.file("docs/PROVENANCE.md")) { into("about") }
    from(rootProject.layout.projectDirectory.file("docs/THIRD_PARTY.md")) { into("about") }
    from(rootProject.layout.projectDirectory.file("docs/THIRD_PARTY_RUNTIME.tsv")) { into("about") }
    from(rootProject.layout.projectDirectory.file("dpai/docs/PROVENANCE.md")) {
        into("about")
        rename { "PROVENANCE-ai.md" }
    }
    into(layout.buildDirectory.dir("generated/pult-assets"))
}
androidComponents {
    onVariants { v ->
        v.sources.assets?.addStaticSourceDirectory(layout.buildDirectory.dir("generated/pult-assets").get().asFile.path)
    }
}
// Каталог читают слияние ресурсов и lint — зависят от задачи явно (как linuxFiles в dpai/android).
tasks.matching {
    it.name != pultAssets.name && ((it.name.startsWith("merge") || it.name.startsWith("package")) && it.name.endsWith("Assets") || it.name.contains("lint", ignoreCase = true))
}.configureEach { dependsOn(pultAssets) }

kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(project(":core:sync"))
    implementation(project(":core:metrics"))
    implementation(project(":core:actions"))
    implementation(project(":core:notify"))
    implementation("com.dpsmpx.dpai:ui")
    implementation("com.dpsmpx.dpai:chatui")
    implementation("com.dpsmpx.dpai:notifications")
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    // FileProvider — «Поделиться» экспортом (D-67).
    implementation(libs.androidx.core)
    testImplementation(kotlin("test-junit5"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

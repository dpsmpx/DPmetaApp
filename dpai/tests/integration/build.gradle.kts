// Межмодульные сценарии (docs/TESTING.md, «Слои»).
import java.nio.file.Files

plugins {
    id("dpai.test-suite")
}

dependencies {
    testImplementation(project(":orchestrator"))
    testImplementation(project(":testkit"))
    testImplementation(project(":ui"))
    testImplementation(project(":providers"))
}

// mustRunAfter внутри подсистемы не упорядочивает задачи включающей сборки
// DPmetaApp. Замеры — отдельным вызовом Gradle после сборки (D-121).
tasks.named<Test>("test") {
    exclude("**/PerformanceTest*.class")
    // Обычные межмодульные сценарии сохраняют прежний порядок.
    mustRunAfter(rootProject.subprojects.filter { it.path != project.path && it.path != ":tests" }.map { "${it.path}:test" })
    if (rootProject.findProject(":android") != null) mustRunAfter(":android:assemble", ":android:lint")
}

tasks.register<Test>("performanceTest") {
    // Локальное значение: doFirst хранит Provider, а не объект скрипта
    // Gradle, который запрещён в кеше конфигурации.
    val performanceReports = layout.buildDirectory.dir("perf")
    description = "Бюджеты хоста и нагрузка после сборки (D-121)"
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { includeTestsMatching("com.dpsmpx.dpai.tests.integration.PerformanceTest") }
    maxParallelForks = 1
    // Короткий последовательный замер на малом хосте: компилятор C2 и фоновые
    // потоки сборщика не должны расходовать квоту CPU во время такта.
    jvmArgs("-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC")
    // Замер относится к этому прогону и хосту: кеш не заменяет измерение.
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Замеры выполняются заново на текущем хосте") { true }
    doFirst {
        val reports = performanceReports.get()
        Files.deleteIfExists(reports.file("results.txt").asFile.toPath())
        Files.deleteIfExists(reports.file("storage-write-pairs.tsv").asFile.toPath())
        for (section in listOf(93, 94)) Files.deleteIfExists(reports.file("session-ticks-$section.tsv").asFile.toPath())
    }
}


// Короткий контроль восстановления или явный длительный прогон. Не заменяет
// performanceTest и не использует результат предыдущей JVM.
tasks.register<Test>("enduranceTest") {
    description = "Выносливость и восстановление после отказов"
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { includeTestsMatching("com.dpsmpx.dpai.tests.integration.EnduranceTest") }
    maxParallelForks = 1
    val minutes = providers.systemProperty("dpai.endurance.minutes").orElse("1").get()
    systemProperty("dpai.endurance.minutes", minutes)
    outputs.upToDateWhen { false }
    outputs.doNotCacheIf("Выносливость измеряется заново") { true }
}

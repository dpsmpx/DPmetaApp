// Сборка convention-плагинов DP_AI_Orcestrator: общие правила модулей в одном месте.
pluginManagement {
    repositories {
        // Маркер kotlin-dsl — в Plugin Portal, его транзитивные Kotlin 2.4.x
        // публикуются в Maven Central. Plugin Portal не всегда отдаёт их
        // на чистом runner; порядок оставляет версии и SHA-256 неизменными.
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        // Google Maven — только для групп Android (как в settings.gradle.kts): AGP (D-102).
        google {
            content {
                includeGroupByRegex("""com\.android(\..*)?""")
                includeGroupByRegex("""androidx\..*""")
                includeGroupByRegex("""com\.google\.(android|testing)\..*""")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"

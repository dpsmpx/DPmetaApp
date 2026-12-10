// Сборка convention-плагинов DP_AI_Orcestrator: общие правила модулей в одном месте.
pluginManagement {
    resolutionStrategy {
        eachPlugin {
            // Gradle 9.8 запрашивает 6.7.6. Маркер периодически недоступен
            // на hosted runner (CI #278), но реализация уже закреплена
            // в обоих verification-metadata.xml. Не меняем версию,
            // не отключаем проверку и не подменяем другие плагины.
            if (requested.id.id == "org.gradle.kotlin.kotlin-dsl" && requested.version == "6.7.6") {
                useModule("org.gradle.kotlin:gradle-kotlin-dsl-plugins:${requested.version}")
            }
        }
    }
    repositories {
        // Реализация kotlin-dsl — в Plugin Portal, транзитивные Kotlin
        // 2.4.x — в Maven Central; используются прежние официальные репозитории.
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

// Общие компоненты оболочек, D-226: без провайдеров и состояния исполнения.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins { id("dpai.android-library") }

android {
    namespace = "com.dpsmpx.dpai.chatui"
    compileSdk = 37
    defaultConfig {
        minSdk = 30
        consumerProguardFiles("consumer-rules.txt")
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { warningsAsErrors = true; abortOnError = true }
}
kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17); allWarningsAsErrors.set(true) }
}
dependencies {
    api(project(":ui"))
    implementation(project(":storage"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    // Тот же стек Lifecycle/SavedState, что у обеих оболочек, без второго набора версий.
    implementation(libs.activity.compose)
    implementation(libs.androidx.core)
    implementation(libs.vosk.android)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test>().configureEach { useJUnitPlatform() }

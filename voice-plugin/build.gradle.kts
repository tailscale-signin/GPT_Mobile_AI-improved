plugins {
    alias(libs.plugins.android.application)
}

apply(from = rootProject.file("gradle/companion-constraints.gradle.kts"))

android {
    namespace = "dev.melo.gptmobile.plugin.voice"
    compileSdk = 37
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "dev.melo.gptmobile.plugin.voice"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        ndk {
            abiFilters += if (providers.gradleProperty("geniexRuntime").orNull == "true") listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64")
        }
    }
    sourceSets.getByName("main").kotlin.directories.add("../plugin-api/src/main/kotlin")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    testImplementation(libs.junit)
    implementation(libs.moonshine.voice) { isTransitive = false }
    implementation(project(":local-kokoro-runtime"))
}

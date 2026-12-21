plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.melo.gptmobile.mapsplugin"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.melo.gptmobile.mapsplugin"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
    }

    sourceSets.getByName("main").kotlin.directories.add("../plugin-api/src/main/kotlin")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(libs.maplibre) {
        // MapView is used directly. The SDK's optional Fragment wrappers are unused.
        exclude(group = "androidx.fragment", module = "fragment")
    }
    implementation(libs.androidx.core.ktx)
    constraints {
        implementation(libs.androidx.annotation)
        // Keep MapLibre's transitive lifecycle dependencies aligned with the verified app version.
        implementation("androidx.lifecycle:lifecycle-common:${libs.versions.lifecycleRuntime.get()}")
        implementation("androidx.lifecycle:lifecycle-runtime:${libs.versions.lifecycleRuntime.get()}")
        implementation(libs.gson)
        implementation(libs.kotlinx.coroutines.core)
        implementation(libs.okhttp)
        implementation(libs.okio)
        implementation(libs.kotlinx.serialization.core)
    }
    testImplementation(libs.junit)
}

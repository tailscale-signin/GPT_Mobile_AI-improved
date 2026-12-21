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
    implementation(libs.maplibre)
    constraints {
        implementation(libs.androidx.annotation)
        implementation(libs.androidx.activity.base)
        implementation(libs.androidx.core.ktx)
        implementation(libs.androidx.lifecycle.runtime.ktx)
        implementation(libs.gson)
        implementation(libs.kotlinx.coroutines.core)
        implementation(libs.okhttp)
    }
    testImplementation(libs.junit)
}

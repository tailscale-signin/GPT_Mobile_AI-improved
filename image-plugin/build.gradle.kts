plugins {
    alias(libs.plugins.android.application)
}

apply(from = rootProject.file("gradle/companion-constraints.gradle.kts"))

android {
    namespace = "dev.melo.gptmobile.imageplugin"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.melo.gptmobile.imageplugin"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    sourceSets.getByName("main").kotlin.directories.add("../plugin-api/src/main/kotlin")
    externalNativeBuild {
        cmake {
            path = file("../app/src/modular/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    ndkVersion = "29.0.14206865"
    packaging {
        jniLibs.useLegacyPackaging = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildTypes.getByName("release") {
        isMinifyEnabled = false
    }
}

dependencies {
    testImplementation(libs.junit)
}

plugins {
    alias(libs.plugins.android.dynamic.feature)
}

android {
    namespace = "dev.melo.gptmobile.play.compute"
    compileSdk = 37
    defaultConfig { minSdk = 31 }
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
}

dependencies {
    implementation(project(":app"))
}

extra["playPayloadModule"] = "compute"
apply(from = rootProject.file("gradle/play-native-payload.gradle.kts"))

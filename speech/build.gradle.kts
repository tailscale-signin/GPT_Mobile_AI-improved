plugins {
    alias(libs.plugins.android.dynamic.feature)
}

android {
    namespace = "dev.melo.gptmobile.play.speech"
    compileSdk = 37
    defaultConfig { minSdk = 31 }
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
}

dependencies {
    implementation(project(":app"))
}

extra["playPayloadModule"] = "speech"
apply(from = rootProject.file("gradle/play-native-payload.gradle.kts"))

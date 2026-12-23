plugins {
    alias(libs.plugins.android.dynamic.feature)
}

android {
    namespace = "dev.melo.gptmobile.play.voice"
    compileSdk = 37
    defaultConfig { minSdk = 31 }
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
}

dependencies {
    implementation(project(":app"))
}

extra["playPayloadModule"] = "voice"
apply(from = rootProject.file("gradle/play-native-payload.gradle"))

val voiceAssets = tasks.register<Sync>("preparePlayVoiceAssets") {
    from(rootProject.file("app/src/main/assets/voice")) { into("voice") }
    from(rootProject.file("app/src/main/assets/voice-benchmark")) { into("voice-benchmark") }
    from(rootProject.file("app/build/generated/pocketCompiledAssets"))
    into(layout.buildDirectory.dir("generated/playAssets").get().asFile)
    dependsOn(":app:preparePocketCompiledNpu")
}
android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/playAssets").get().asFile)
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(voiceAssets) }

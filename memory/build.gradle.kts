plugins {
    alias(libs.plugins.android.dynamic.feature)
}

android {
    namespace = "dev.melo.gptmobile.play.memory"
    compileSdk = 37
    defaultConfig { minSdk = 31 }
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
}

dependencies {
    implementation(project(":app"))
}

val memoryAssets = tasks.register<Sync>("preparePlayMemoryAssets") {
    from(rootProject.file("app/build/generated/memoryAssets"))
    into(layout.buildDirectory.dir("generated/playAssets").get().asFile)
    dependsOn(":app:prepareMemoryModel")
}
android.sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/playAssets").get().asFile)
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(memoryAssets) }

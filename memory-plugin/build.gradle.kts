import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
}

apply(from = rootProject.file("gradle/companion-constraints.gradle.kts"))

apply(from = rootProject.file("gradle/private-memory.gradle.kts"))

val artifact = (groovy.json.JsonSlurper().parseText(providers.fileContents(rootProject.layout.projectDirectory.file("gradle/model-artifacts.json")).asText.get()) as Map<*, *>)["memory"] as Map<*, *>
val digest = artifact["sha256"] as String
val modelName = artifact["filename"] as String
val model = providers.gradleProperty("memoryModelFile").orNull?.let { file(it) }
    ?: gradle.gradleUserHomeDir.resolve("caches/gptmobile-models/$digest/$modelName")
val prepareModel = tasks.register<Sync>("prepareModel") {
    inputs.file(model)
    inputs.property("modelDigest", digest)
    from(model) { rename { modelName } }
    into(layout.buildDirectory.dir("embeddingAssets/memory"))
    doFirst {
        val actual = MessageDigest.getInstance("SHA-256").digest(model.readBytes()).joinToString("") { "%02x".format(it) }
        check(actual == digest) { "Run scripts/provision_memory_model.py to restore the pinned model" }
    }
}

android {
    namespace = "dev.melo.gptmobile.plugin.memory"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.melo.gptmobile.plugin.memory"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    sourceSets.getByName("main").kotlin.directories.add("../plugin-api/src/main/kotlin")
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("embeddingAssets").get().asFile)
    androidResources.noCompress += "tflite"
    packaging.jniLibs.excludes += "**/libmediapipe_tasks_textgenai_jni.so"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

tasks.named("preBuild").configure { dependsOn(prepareModel) }

dependencies {
    implementation(libs.mediapipe.text)
    testImplementation(libs.junit)
}

plugins {
    alias(libs.plugins.android.application)
}

apply(from = rootProject.file("gradle/companion-constraints.gradle.kts"))

val workerContracts = tasks.register<Sync>("prepareLocalWorkerContracts") {
    from("../app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/localruntime") {
        include("QualcommSocSupport.kt", "ipc/RuntimeWireEnvelope.kt", "Utf8GenerationDecoder.kt")
    }
    into(layout.buildDirectory.dir("generated/workerContracts"))
}
val qnnDispatch = tasks.register<Sync>("prepareLocalDispatch") {
    from("../app/src/main/jniLibs") { include("arm64-v8a/libLiteRtDispatch_Qualcomm.so") }
    into(layout.buildDirectory.dir("generated/localDispatch"))
}
val auditAssets = tasks.register<Sync>("prepareLocalAuditAssets") {
    from(rootProject.file("docs/audits/local-runtime-native-libraries.json"))
    into(layout.buildDirectory.dir("generated/localAuditAssets"))
}

android {
    namespace = "dev.melo.gptmobile.plugin.local"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.melo.gptmobile.plugin.local"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets.getByName("main").apply {
        kotlin.directories.add("../plugin-api/src/main/kotlin")
        kotlin.directories.add(layout.buildDirectory.dir("generated/workerContracts").get().asFile.path)
        jniLibs.srcDir(layout.buildDirectory.dir("generated/localDispatch").get().asFile)
        assets.srcDir(layout.buildDirectory.dir("generated/localAuditAssets").get().asFile)
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += setOf("**/libQnn*.so", "**/libLiteRt*.so", "**/liblitert*.so")
            excludes += "**/libQnnDsp*.so"
        }
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildTypes.getByName("release") {
        isMinifyEnabled = false
    }
}

tasks.named("preBuild").configure { dependsOn(workerContracts, auditAssets, qnnDispatch) }

dependencies {
    implementation(project(":local-gguf-runtime"))
    implementation(libs.litertlm)
    implementation(libs.litert.compiled.core)
    implementation(libs.litert.compiled.gpu)
    implementation(libs.qnn.runtime)
    testImplementation(libs.junit)
}

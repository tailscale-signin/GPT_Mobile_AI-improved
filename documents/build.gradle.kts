plugins {
    alias(libs.plugins.android.dynamic.feature)
}

android {
    namespace = "dev.melo.gptmobile.play.documents"
    compileSdk = 37
    defaultConfig { minSdk = 31 }
    packaging.jniLibs.keepDebugSymbols += "**/*.so"
}

dependencies {
    implementation(project(":app"))
}

// Compile the same reviewed parser as the GitHub distribution under a feature-local
// package. The host exposes only the bounded result contract.
val documentSources = tasks.register<Sync>("preparePlayDocumentSources") {
    from(rootProject.file("document-engine/src/main/kotlin")) {
        into("engine")
        include("**/*.kt")
        filter { line: String ->
            line.replace("package dev.chungjungsoo.gptmobile.util", "package dev.chungjungsoo.gptmobile.documents.engine")
                .replace("DocumentTextExtractor", "DocumentTextEngine")
        }
    }
    into(layout.buildDirectory.dir("generated/playDocumentSources"))
}
android.sourceSets.getByName("main").kotlin.directories.add(layout.buildDirectory.dir("generated/playDocumentSources").get().asFile.absolutePath)
tasks.matching { it.name == "preBuild" || (it.name.startsWith("compile") && it.name.endsWith("Kotlin")) }
    .configureEach { dependsOn(documentSources) }

dependencies {
    implementation(libs.pdfbox)
    implementation(libs.poi)
    implementation(libs.poi.scratchpad)
    constraints {
        implementation(libs.error.prone.annotations)
        implementation(libs.commons.codec)
        implementation(libs.commons.io)
        implementation(libs.secure.commons.lang)
        implementation(libs.secure.log4j.api)
    }
}

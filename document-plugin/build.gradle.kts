plugins {
    alias(libs.plugins.android.application)
}

apply(from = rootProject.file("gradle/companion-constraints.gradle.kts"))

android {
    namespace = "dev.melo.gptmobile.documentplugin"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.melo.gptmobile.documentplugin"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
    }

    sourceSets.getByName("main").kotlin.directories.add("../plugin-api/src/main/kotlin")
    sourceSets.getByName("main").kotlin.directories.add("../document-engine/src/main/kotlin")
    packaging.resources.merges += setOf("META-INF/LICENSE", "META-INF/NOTICE", "META-INF/LICENSE.txt", "META-INF/NOTICE.txt")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    testImplementation(libs.junit)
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

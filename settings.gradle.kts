pluginManagement {
    repositories {
        google()
        // On a qualified retry, resolve the entire plugin classpath from Central's
        // mirror. Plugin marker POMs also need their parents and transitive modules.
        if (providers.environmentVariable("GPTMOBILE_PLUGIN_RESOLUTION_RECOVERY").orNull == "1" ||
            providers.environmentVariable("GITHUB_ACTIONS").orNull == "true"
        ) {
            maven {
                name = "PublishedPluginRecovery"
                url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
            }
        }
        mavenCentral()
        val pluginPortal = gradlePluginPortal()
        // Both AboutLibraries build-plugin coordinates are published on the Plugin Portal.
        exclusiveContent {
            forRepositories(pluginPortal)
            filter {
                includeGroup("com.mikepenz.aboutlibraries.plugin.android")
                includeGroup("com.mikepenz.aboutlibraries.plugin")
            }
        }
    }
    resolutionStrategy {
        eachPlugin {
            // Resolve the published implementation directly, without a second
            // plugin-marker lookup. Its JAR/module hashes remain verified.
            if (requested.id.id == "org.jetbrains.kotlin.multiplatform" && requested.version != null) {
                useModule("org.jetbrains.kotlin:kotlin-gradle-plugin:${requested.version}")
            }
            if (requested.id.id == "io.objectbox" && requested.version != null) {
                useModule("io.objectbox:objectbox-gradle-plugin:${requested.version}")
            }
            if (requested.id.id == "com.google.dagger.hilt.android" && requested.version != null) {
                useModule("com.google.dagger:hilt-android-gradle-plugin:${requested.version}")
            }
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (providers.environmentVariable("GPTMOBILE_PLUGIN_RESOLUTION_RECOVERY").orNull == "1" ||
            providers.environmentVariable("GITHUB_ACTIONS").orNull == "true"
        ) {
            maven {
                name = "PublishedDependencyRecovery"
                url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
            }
        }
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "GPTMobile"
include(":app")
include(":macrobenchmark")

include(":local-gguf-runtime")
include(":local-kokoro-runtime")

include(":core-domain")
include(":caption-core")

include(":image-plugin")

include(":document-plugin")
include(":local-plugin")
include(":voice-plugin")
include(":memory-plugin")
include(":maps-plugin")

// Play builds opt in with -PplayFeatureDelivery=true. GitHub APK builds stay unchanged.
if (providers.gradleProperty("playFeatureDelivery").orNull == "true") {
    include(":images", ":local", ":compute", ":voice", ":speech", ":memory", ":documents", ":maps")
}

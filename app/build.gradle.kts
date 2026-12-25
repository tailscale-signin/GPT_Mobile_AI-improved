@file:Suppress("UnstableApiUsage")

import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.gradle.api.artifacts.transform.CacheableTransform
import org.gradle.api.artifacts.transform.InputArtifact
import org.gradle.api.artifacts.transform.TransformAction
import org.gradle.api.artifacts.transform.TransformOutputs
import org.gradle.api.artifacts.transform.TransformParameters
import org.gradle.api.artifacts.type.ArtifactTypeDefinition
import org.gradle.api.attributes.Attribute
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.aboutLibraries
import org.gradle.kotlin.dsl.configure
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.android.hilt)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.kotlin.kapt)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.auto.license)
    jacoco
    kotlin(libs.plugins.kotlin.serialization.get().pluginId).version(libs.versions.kotlin)
    alias(libs.plugins.objectbox)
}

val issueReportOrigin = providers.gradleProperty("ISSUE_REPORT_ORIGIN")
    .orElse(providers.environmentVariable("ISSUE_REPORT_ORIGIN"))
    .getOrElse("")
    .trimEnd('/')
val issueReportGitHubEnabled = providers.gradleProperty("ISSUE_REPORT_GITHUB_ENABLED")
    .orElse(providers.environmentVariable("ISSUE_REPORT_GITHUB_ENABLED")).getOrElse("true").let { value ->
        require(value in setOf("true", "false")) { "ISSUE_REPORT_GITHUB_ENABLED must be true or false." }
        value.toBoolean()
    }
val allowUnconfiguredIssueReporting = providers.gradleProperty("allowUnconfiguredIssueReporting").orNull == "true"
require(!allowUnconfiguredIssueReporting || providers.environmentVariable("CI").orNull != "true") { "CI artifacts cannot disable every issue-reporting route." }
val productionReleaseTasks = setOf("assembleRelease", "bundleRelease", "packageRelease", "packageReleaseBundle", "signReleaseBundle")
val distributedPackagingTasks = productionReleaseTasks + setOf("assembleDebug", "bundleDebug", "packageDebug", "packageDebugBundle", "signDebugBundle")
val issueReportOriginValid = runCatching { URI(issueReportOrigin) }.getOrNull()?.let { uri ->
    uri.scheme == "https" &&
        !uri.host.isNullOrBlank() &&
        uri.host.lowercase() != "localhost" &&
        listOf(".invalid", ".test", ".example").none { uri.host.lowercase().endsWith(it) } &&
        listOf("example.com", "example.net", "example.org").none { uri.host.lowercase() == it || uri.host.lowercase().endsWith(".$it") } &&
        uri.userInfo == null &&
        uri.port in setOf(-1, 443) &&
        uri.path.isNullOrEmpty() &&
        uri.query == null &&
        uri.fragment == null
} == true
val reportingAvailable = issueReportOriginValid || issueReportGitHubEnabled
val missingReportingRoute = "Distributed APKs require native GitHub issue reporting (ISSUE_REPORT_GITHUB_ENABLED=true) or the valid HTTPS ISSUE_REPORT_ORIGIN of a deployed reporter. Local debug developers may explicitly opt out with -PallowUnconfiguredIssueReporting=true."

// All user-installable variants share this guard, including review/debug APKs.
val packagingRequested = gradle.startParameter.taskNames.any { task ->
    val taskProject = task.substringBeforeLast(':', "").removePrefix(":")
    task.substringAfterLast(':') in distributedPackagingTasks && (taskProject.isEmpty() || taskProject == project.path.removePrefix(":"))
}
val releasePackagingRequested = gradle.startParameter.taskNames.any { it.substringAfterLast(':') in productionReleaseTasks }
if (packagingRequested && !reportingAvailable && (!allowUnconfiguredIssueReporting || releasePackagingRequested)) throw GradleException(missingReportingRoute)

val playFeatureDelivery = providers.gradleProperty("playFeatureDelivery").orNull == "true"
require(!playFeatureDelivery || providers.gradleProperty("modularStaging").orNull != "true") {
    "Play delivery cannot use the custom GitHub APK partitioner."
}

// Separate preview APK: the two QAIRT distributions must never be merged with pickFirst.
val geniexRuntime = providers.gradleProperty("geniexRuntime").orNull == "true"
require(!playFeatureDelivery || !geniexRuntime) { "Play delivery is unavailable for GenieX previews." }
// Standard and GenieX releases ship different native runtimes.
dependencyLocking {
    lockFile.set(
        layout.projectDirectory.file(
            if (geniexRuntime) {
                "geniex-release.lockfile"
            } else if (playFeatureDelivery) {
                "play-release.lockfile"
            } else {
                "release.lockfile"
            }
        )
    )
}
configurations.matching { it.name in setOf("releaseRuntimeClasspath", "kspReleaseKotlinProcessorClasspath") }.configureEach {
    resolutionStrategy.activateDependencyLocking()
}

val geniexSeparateSigning = providers.gradleProperty("geniexSeparateSigning").orNull == "true"
require(!geniexSeparateSigning || geniexRuntime) {
    "Separate preview signing requires a GenieX build."
}

/** Keep on-device embeddings while removing the SDK's remote statistics implementation. */
@CacheableTransform
abstract class PrivateMemoryRuntime : TransformAction<TransformParameters.None> {
    @get:InputArtifact
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val inputArtifact: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val source = inputArtifact.get().asFile
        if (!source.name.contains("tasks-core")) {
            outputs.file(source)
            return
        }
        val destination = outputs.file(source.name)
        ZipInputStream(source.inputStream()).use { input ->
            ZipOutputStream(destination.outputStream()).use { output ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    val content = input.readBytes()
                    output.putNextEntry(ZipEntry(entry.name).apply { time = 0 })
                    output.write(if (entry.name == "classes.jar") withoutTelemetry(content) else content)
                    output.closeEntry()
                }
            }
        }
    }

    private fun withoutTelemetry(content: ByteArray): ByteArray {
        val result = ByteArrayOutputStream()
        var factoryPatched = false
        ZipInputStream(ByteArrayInputStream(content)).use { input ->
            ZipOutputStream(result).use { output ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    var bytes = input.readBytes()
                    if (entry.name in REMOTE_LOGGERS) continue
                    if (entry.name == "com/google/mediapipe/tasks/core/logging/TasksStatsLoggerFactory.class") {
                        // The two class names have equal UTF-8 length. Only these constant-pool
                        // references change; method descriptors and bytecode offsets stay valid.
                        val original = bytes.toString(Charsets.ISO_8859_1)
                        check(original.contains("TasksStatsProtoLogger")) { "Embedding SDK logger changed; review its privacy integration." }
                        bytes = original.replace("TasksStatsProtoLogger", "TasksStatsDummyLogger").toByteArray(Charsets.ISO_8859_1)
                        check(bytes.size == original.length)
                        factoryPatched = true
                    }
                    output.putNextEntry(ZipEntry(entry.name).apply { time = 0 })
                    output.write(bytes)
                    output.closeEntry()
                }
            }
        }
        check(factoryPatched) { "Embedding SDK privacy transform did not replace its statistics factory." }
        return result.toByteArray()
    }

    companion object {
        private val REMOTE_LOGGERS = setOf(
            "com/google/mediapipe/tasks/core/logging/TasksStatsProtoLogger.class",
            "com/google/mediapipe/tasks/core/logging/RemoteLoggingClient.class",
            "com/google/mediapipe/tasks/core/logging/LoggingClient.class"
        )
    }
}

val privateMemoryAttribute = Attribute.of("dev.chungjungsoo.gptmobile.private-memory", Boolean::class.javaObjectType)
configurations.configureEach {
    if (name.endsWith("CompileClasspath") || name.endsWith("RuntimeClasspath")) attributes.attribute(privateMemoryAttribute, true)
    exclude(group = "com.google.android.datatransport")
}

dependencies {
    if (playFeatureDelivery) implementation(libs.play.feature.delivery)
    implementation(project(":local-gguf-runtime"))
    implementation(project(":core-domain"))
    implementation(project(":caption-core"))
    // Heap dumps are an explicit developer session; never included in release builds.
    if (providers.gradleProperty("leakDetection").orNull == "true") debugImplementation(libs.leakcanary.android)
    implementation(libs.slf4j.api)
    artifactTypes.maybeCreate("aar").attributes.attribute(privateMemoryAttribute, false)
    registerTransform(PrivateMemoryRuntime::class) {
        from.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar").attribute(privateMemoryAttribute, false)
        to.attribute(ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE, "aar").attribute(privateMemoryAttribute, true)
    }
}

val gatewayControlTestKeystore = layout.buildDirectory.file("test-fixtures/gateway-control.p12")
val prepareGatewayControlTestKeystore by tasks.registering {
    doLast {
        val keystore = gatewayControlTestKeystore.get().asFile
        keystore.parentFile.mkdirs()
        keystore.delete()
        val executableName = if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) "keytool.exe" else "keytool"
        val javaHome = file(System.getProperty("java.home"))
        val keytool = sequenceOf(javaHome.resolve("bin/$executableName"), javaHome.parentFile.resolve("bin/$executableName"))
            .firstOrNull { it.isFile }
            ?: error("JDK keytool is required to create the Gateway transport test certificate.")
        val exitCode = ProcessBuilder(
            keytool.absolutePath,
            "-genkeypair",
            "-alias", "gateway",
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "2",
            "-dname", "CN=localhost",
            "-ext", "SAN=dns:localhost,ip:127.0.0.1",
            "-storetype", "PKCS12",
            "-keystore", keystore.absolutePath,
            "-storepass", "gateway-host-fixture",
            "-keypass", "gateway-host-fixture",
            "-noprompt"
        ).inheritIO().start().waitFor()
        check(exitCode == 0) { "JDK keytool could not create the Gateway transport test certificate." }
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(prepareGatewayControlTestKeystore)
    systemProperty("gateway.connection.keystore", gatewayControlTestKeystore.get().asFile.absolutePath)
}

extensions.configure<ApplicationExtension> {
    namespace = "dev.chungjungsoo.gptmobile"
    if (!playFeatureDelivery) sourceSets.getByName("main").kotlin.directories.add("../document-engine/src/main/kotlin")
    sourceSets.getByName("main").kotlin.directories.add("../plugin-api/src/main/kotlin")
    sourceSets.getByName("main").kotlin.directories.add(
        if (playFeatureDelivery) "src/playDelivery/kotlin" else "src/noPlayDelivery/kotlin"
    )
    if (playFeatureDelivery) {
        dynamicFeatures += setOf(":images", ":local", ":compute", ":voice", ":speech", ":memory", ":documents", ":maps")
        sourceSets.getByName("main").assets.setSrcDirs(listOf(layout.buildDirectory.dir("generated/playBaseAssets")))
        sourceSets.getByName("release").manifest.srcFile("src/playDelivery/AndroidManifest.xml")
        sourceSets.getByName("debug").manifest.srcFile("src/playDelivery/AndroidManifest.xml")
    }
    compileSdk = 37
    ndkVersion = "29.0.14206865"
    buildToolsVersion = "37.0.0"

    if (providers.gradleProperty("modularStaging").orNull == "true") {
        sourceSets.getByName("main").assets.srcDir("src/modular/assets")
        externalNativeBuild {
            cmake {
                path = file("src/modular/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
        defaultConfig {
            externalNativeBuild {
                cmake {
                    arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON", "-DCMAKE_BUILD_TYPE=Release")
                }
            }
        }
    }

    // AGP's built-in Kotlin compiler does not consume Kotlin files added to Java source roots.
    sourceSets.getByName("main").kotlin.directories += if (geniexRuntime) "src/geniex/kotlin" else "src/litertOnly/kotlin"
    sourceSets.getByName("test").resources.srcDir(rootProject.file("gateway/contracts"))
    defaultConfig {
        val proofCohort = providers.gradleProperty("githubReadProofCohortPercent").getOrElse("0").toInt()
        require(proofCohort in 0..100) { "githubReadProofCohortPercent must be between 0 and 100." }
        buildConfigField("int", "GITHUB_READ_PROOF_COHORT_PERCENT", proofCohort.toString())
        buildConfigField("boolean", "LOCAL_INFERENCE_PROCESS", (providers.gradleProperty("localInferenceProcess").orNull != "false").toString())
        buildConfigField("boolean", "PLAY_FEATURE_DELIVERY", playFeatureDelivery.toString())
        applicationId = if (geniexRuntime) "dev.melo.gptmobile.improved.geniex" else "dev.melo.gptmobile.improved"
        buildConfigField("boolean", "GENIEX_ENABLED", geniexRuntime.toString())
        buildConfigField("boolean", "GGUF_ENABLED", (providers.gradleProperty("ggufRuntime").orNull != "false").toString())
        val ggufVulkan = providers.gradleProperty("ggufVulkan").map { it != "false" }.getOrElse(true)
        buildConfigField("boolean", "GGUF_VULKAN_ENABLED", ggufVulkan.toString())
        buildConfigField("boolean", "GGUF_OPENCL_ENABLED", providers.gradleProperty("ggufOpencl").map { it != "false" }.getOrElse(true).toString())
        buildConfigField("String", "GENIEX_VERSION", "\"${libs.versions.geniex.get()}\"")
        // Independent rollback controls. Mandatory parser/admission hard caps remain enabled.
        buildConfigField("boolean", "COMBINED_SECTION_RECOVERY", providers.gradleProperty("combinedSectionRecovery").map { (it != "false").toString() }.getOrElse("true"))
        // Available as an explicit per-conversation choice; existing and new chats stay strict by default.
        buildConfigField("boolean", "COMBINED_APPEND_CONTINUATIONS", providers.gradleProperty("combinedAppendContinuations").map { (it != "false").toString() }.getOrElse("true"))
        // Compare schedules by default. Activating the candidate changes only the order of ready, independent reads.
        buildConfigField("boolean", "ENGINE21_SCHEDULING", providers.gradleProperty("engine21Scheduling").map { (it == "true").toString() }.getOrElse("false"))
        buildConfigField("boolean", "GITHUB_ADAPTIVE_REVIEW", providers.gradleProperty("githubAdaptiveReview").map { (it == "true").toString() }.getOrElse("true"))
        buildConfigField("boolean", "MCP_ROUTE_RECOVERY", providers.gradleProperty("mcpRouteRecovery").map { (it != "false").toString() }.getOrElse("true"))
        buildConfigField("boolean", "TOOL_STORM_FINALIZATION", providers.gradleProperty("toolStormFinalization").map { (it != "false").toString() }.getOrElse("true"))
        minSdk = 31
        targetSdk = 37
        // Interim release: Play-ready artifact gates remain mandatory while full
        // Unified Reliability v2 milestone acceptance is still in progress.
        versionCode = 154
        versionName = "0.9.66.20"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        // Public OAuth client configuration; never put client secrets in an APK.
        val hfClientId = providers.gradleProperty("HF_OAUTH_CLIENT_ID").orElse(providers.environmentVariable("HF_OAUTH_CLIENT_ID")).getOrElse("")
        val hfRedirect = providers.gradleProperty("HF_OAUTH_REDIRECT_URI").orElse(providers.environmentVariable("HF_OAUTH_REDIRECT_URI")).getOrElse("")
        require(hfClientId.all { it.isLetterOrDigit() || it in "-_" }) { "Invalid HF OAuth client ID" }
        require(hfRedirect.isEmpty() || Regex("[a-z][a-z0-9+.-]*://[A-Za-z0-9/_.-]+").matches(hfRedirect)) { "Invalid HF OAuth redirect URI" }
        manifestPlaceholders["appAuthRedirectScheme"] = hfRedirect.substringBefore(":").ifEmpty { "gptmobile-hf-unconfigured" }
        val sourceRepository = providers.environmentVariable("GITHUB_REPOSITORY").orNull?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) }.orEmpty()
        buildConfigField("String", "APP_SOURCE_REPOSITORY", "\"$sourceRepository\"")
        // Only CI names the branch. A pull request build carries a merge commit, so its commit alone matches no branch.
        val sourceBranch = providers.environmentVariable("GITHUB_HEAD_REF").orNull?.takeIf(String::isNotBlank)
            ?: providers.environmentVariable("GITHUB_REF_NAME").orNull?.takeIf { providers.environmentVariable("GITHUB_REF_TYPE").orNull == "branch" }
        buildConfigField("String", "APP_SOURCE_BRANCH", "\"${sourceBranch?.takeIf { it.matches(Regex("[A-Za-z0-9_./#+@-]{1,244}")) }.orEmpty()}\"")
        buildConfigField("String", "APP_COMMIT", "\"${providers.environmentVariable("GITHUB_SHA").orElse(providers.exec { commandLine("git", "rev-parse", "HEAD") }.standardOutput.asText.map { it.trim() }).getOrElse("unknown")}\"")
        buildConfigField("String", "LITERT_LM_VERSION", "\"${libs.versions.litertlm.get()}\"")
        buildConfigField("String", "QAIRT_VERSION", "\"${if (geniexRuntime) "bundled-geniex-${libs.versions.geniex.get()}" else libs.versions.qnn.get()}\"")
        buildConfigField("String", "HF_OAUTH_CLIENT_ID", "\"$hfClientId\"")
        buildConfigField("String", "HF_OAUTH_REDIRECT_URI", "\"$hfRedirect\"")
        val registeredGitHubClientId = "Iv23liZ80mi4wzhJIrWM"
        val githubClientId = providers.gradleProperty("GITHUB_OAUTH_CLIENT_ID").orElse(providers.environmentVariable("GITHUB_OAUTH_CLIENT_ID")).getOrElse(registeredGitHubClientId)
        require(githubClientId.all { it.isLetterOrDigit() || it in "-_." }) { "Invalid GitHub OAuth client ID" }
        buildConfigField("String", "GITHUB_OAUTH_CLIENT_ID", "\"$githubClientId\"")
        val githubAppSlug = providers.gradleProperty("GITHUB_APP_SLUG").orElse(providers.environmentVariable("GITHUB_APP_SLUG")).getOrElse(if (githubClientId == registeredGitHubClientId) "gpt-mobile-ai-workspace" else "")
        require(githubAppSlug.isEmpty() || githubAppSlug.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,98}[a-z0-9])?"))) { "Invalid GitHub App slug" }
        buildConfigField("String", "GITHUB_APP_SLUG", "\"$githubAppSlug\"")
        val githubBroker = providers.gradleProperty("GITHUB_AUTH_BROKER_ORIGIN").orElse(providers.environmentVariable("GITHUB_AUTH_BROKER_ORIGIN")).getOrElse("").trimEnd('/')
        val githubBrokerUri = githubBroker.takeIf(String::isNotEmpty)?.let(::URI)
        require(githubBrokerUri == null || (githubBrokerUri.scheme == "https" && githubBrokerUri.host != null && githubBrokerUri.userInfo == null && githubBrokerUri.port in setOf(-1, 443) && githubBrokerUri.path.isNullOrEmpty() && githubBrokerUri.query == null && githubBrokerUri.fragment == null && githubClientId.isNotEmpty())) { "GitHub public sign-in requires the registered client ID and a fixed HTTPS broker origin." }
        val githubCallbackHost = providers.gradleProperty("GITHUB_AUTH_CALLBACK_HOST").orElse(providers.environmentVariable("GITHUB_AUTH_CALLBACK_HOST")).getOrElse(githubBrokerUri?.host ?: "github-auth.invalid")
        require(githubCallbackHost.length <= 253 && githubCallbackHost.split('.').all { it.matches(Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) }) { "Invalid GitHub verified callback host." }
        require(githubBrokerUri == null || !githubCallbackHost.endsWith(".invalid")) { "Configure a project-owned verified HTTPS callback host before enabling public sign-in." }
        buildConfigField("String", "GITHUB_AUTH_BROKER_ORIGIN", "\"$githubBroker\"")
        buildConfigField("String", "GITHUB_AUTH_CALLBACK_URI", "\"https://$githubCallbackHost/oauth/github/complete\"")
        require(issueReportOrigin.isEmpty() || issueReportOriginValid) { "Issue reporting requires a fixed HTTPS origin." }
        buildConfigField("String", "ISSUE_REPORT_ORIGIN", "\"$issueReportOrigin\"")
        buildConfigField("boolean", "ISSUE_REPORT_GITHUB_ENABLED", issueReportGitHubEnabled.toString())
        manifestPlaceholders["githubAuthCallbackHost"] = githubCallbackHost
        manifestPlaceholders["githubPublicAuthEnabled"] = githubBroker.isNotBlank().toString()
        // App owner confirmed LLM7 integration approval on 2026-09-26.
        // A build can explicitly disable the integration if approval changes.
        buildConfigField("boolean", "FREE_LLM7_APPROVED", providers.gradleProperty("freeLlm7Approved").map { (it == "true").toString() }.getOrElse("true"))

        ndk {
            // Target 64-bit modern high-performance ABIs (eliminates 32-bit legacy overhead)
            abiFilters += if (geniexRuntime) listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64")
        }
    }

    splits {
        abi {
            isEnable = !playFeatureDelivery && providers.gradleProperty("enableAbiSplits").orNull != "false"
            reset()
            include(*(if (geniexRuntime) arrayOf("arm64-v8a") else arrayOf("arm64-v8a", "x86_64")))
            isUniversalApk = true
        }
    }

    androidResources {
        generateLocaleConfig = true
        // Libraries ship strings for about 80 languages. Keep the ones this app is translated into.
        localeFilters += listOf(
            "en", "ar", "ars", "de", "es", "fa", "fr", "in", "iw", "ja", "ko-rKR",
            "pl", "pt", "pt-rBR", "ru", "ta", "tr", "zh-rCN"
        )
        noCompress += "tflite"
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        // Existing lint debt is recorded after review; new errors fail this gate.
        warning += "MissingTranslation"
    }

    buildTypes {
        debug {
            if (geniexSeparateSigning) signingConfig = null
            enableUnitTestCoverage = true
        }
        release {
            isMinifyEnabled = true
            if (providers.gradleProperty("modularStaging").orNull == "true") proguardFiles("modular.pro")
            if (playFeatureDelivery) proguardFiles("play-delivery.pro")
            isShrinkResources = true
            vcsInfo.include = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    buildTypes.create("benchmark") {
        initWith(buildTypes.getByName("release"))
        signingConfig = signingConfigs.getByName("debug")
        matchingFallbacks += listOf("release")
        isDebuggable = false
        isMinifyEnabled = false
        isShrinkResources = false
    }
    // Profile collection stays unminified; performance measurements use release R8/resource settings.
    buildTypes.create("benchmarkOptimized") {
        initWith(buildTypes.getByName("release"))
        signingConfig = signingConfigs.getByName("debug")
        matchingFallbacks += listOf("release")
        isDebuggable = false
    }
    sourceSets.getByName("benchmarkOptimized").apply {
        kotlin.directories += "src/benchmark/kotlin"
        manifest.srcFile("src/benchmark/AndroidManifest.xml")
    }
    // Exercise the production R8/native boundary without release signing keys
    // or touching an installed app's data. Normal device tests remain debug.
    if (providers.gradleProperty("nativeMemorySmoke").orNull == "true") {
        buildTypes.create("nativeSmoke") {
            initWith(buildTypes.getByName("release"))
            // CI signs and verifies this opt-in preview in a separate process,
            // avoiding ApkFlinger's shared compression/signing executor deadlock.
            signingConfig = if (geniexSeparateSigning) null else signingConfigs.getByName("debug")
            applicationIdSuffix = ".nativesmoke"
            matchingFallbacks += listOf("release")
            // The runner/test APK also uses shared APIs that the app alone can
            // remove (for example kotlin.LazyKt). These roots are test-only.
            proguardFiles("app-native-smoke-rules.pro")
            // The runner selects tests by their source class name. R8 also
            // shrinks the test APK, so keep its reflection/discovery entry point.
            testProguardFiles("native-smoke-test-rules.pro")
        }
        testBuildType = "nativeSmoke"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures {
        compose = true
        viewBinding = true
        buildConfig = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // Thousands of Robolectric tests retain SDK class loaders. Keep
                // normal-suite garbage from triggering production heap admission
                // in later reader tests; the separate 256 MiB gate stays explicit.
                it.maxHeapSize = "1024m"
                it.maxParallelForks = 1
                it.forkEvery = 64
                // Robolectric's real-descriptor interceptor needs these JDK 21 test-only APIs.
                it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
                it.systemProperty("room.schemas", file("schemas").absolutePath)
                it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
                it.testLogging {
                    events("passed", "skipped", "failed", "standardError")
                }
            }
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
        }
        jniLibs {
            // Extract native libraries to nativeLibraryDir on installation so Qualcomm FastRPC cDSP can load libQnnHtpV79Skel.so directly from the filesystem
            useLegacyPackaging = true
            // Keep pre-stripped native libraries without triggering stripping warnings
            keepDebugSymbols += setOf(
                "**/libLiteRt.so",
                "**/libLiteRtClGlAccelerator.so",
                "**/libLiteRtDispatch_Qualcomm.so",
                "**/libLiteRtCompilerPlugin_Qualcomm.so",
                "**/liblitert_jni.so",
                "**/liblitertlm_jni.so",
                "**/liblitertlm_apple_framework.so",
                "**/libYnnpack*.so",
                "**/libdatastore_shared_counter.so",
                "**/libandroidx.graphics.path.so",
                "**/libQnn*.so"
            )
            // Both native-library audit manifests pin vendor ELF bytes exactly.
            // Keep these bytes unchanged when the app's NDK strips other libraries.
            keepDebugSymbols += setOf(
                "**/libkokoro_qnn_gpu_fp32.so",
                "**/libonnxruntime_providers_qnn.so",
                "**/libCalculator_skel.so",
                "**/libPlatformValidatorShared.so",
                "**/libcalculator.so",
                "**/libgeniex-proc-vision.so",
                "**/libgeniex-proc.so",
                "**/libgeniex.so",
                "**/libgeniex_core.so",
                "**/libgeniex_plugin_llama_cpp.so",
                "**/libgeniex_plugin_qairt.so",
                "**/libgeniex_vlm.so",
                "**/libggml-base.so",
                "**/libggml-cpu.so",
                "**/libggml-hexagon.so",
                "**/libggml-htp-v73.so",
                "**/libggml-htp-v75.so",
                "**/libggml-htp-v79.so",
                "**/libggml-htp-v81.so",
                "**/libggml-opencl.so",
                "**/libggml.so",
                "**/libhta_hexagon_runtime_qnn.so",
                "**/libhta_hexagon_runtime_snpe.so",
                "**/libllama-common.so",
                "**/libllama.so",
                "**/libmtmd.so",
                "**/libnpu_jni.so",
                "**/libomp.so"
            )
            // LLM packages are AOT compiled. Keep one QAIRT version from qnn-runtime;
            // do not mix it with checked-in HTP stubs/skeletons via pickFirsts.
            // libQnnHtpPrepare is part of Qualcomm's documented LiteRT dispatch
            // runtime, including for precompiled contexts, and must be packaged.
            if (playFeatureDelivery) {
                val ownership = groovy.json.JsonSlurper().parseText(
                    rootProject.file("gradle/play-native-ownership.json").readText()
                ) as Map<*, *>
                ownership.values.forEach { patterns ->
                    excludes += (patterns as List<*>).map { "**/$it" }
                }
            }
            excludes += "**/libQnnDsp*.so"
            // TextEmbedder loads mediapipe_tasks_jni. Only the unused TextProofreader
            // and TextSummarizer APIs load the separate text-generation binary.
            excludes += "**/libmediapipe_tasks_textgenai_jni.so"
            // The opt-in Kokoro GPU prototype uses the matching QAIRT GPU backend.
            if (geniexRuntime) excludes += setOf("**/libLiteRtDispatch_Qualcomm.so", "**/libkokoro_qnn_gpu_fp32.so")
        }
    }
}

@CacheableTask
abstract class PrepareMemoryModel : DefaultTask() {
    @get:Input abstract val expectedSha256: Property<String>

    @get:Input abstract val expectedSize: Property<Long>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val localModel: RegularFileProperty

    @get:OutputDirectory abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        val target = outputDirectory.file("memory/universal_sentence_encoder.tflite").get().asFile
        fun checksum(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        if (target.isFile && checksum(target) == expectedSha256.get()) return
        target.parentFile.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.part")
        try {
            val supplied = localModel.get().asFile
            check(supplied.length() == expectedSize.get()) { "Provision the pinned model with python3 scripts/provision_memory_model.py or supply -PmemoryModelFile." }
            val input = supplied.inputStream()
            input.use { source ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= expectedSize.get()) { "Unexpected memory model size." }
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(checksum(temporary) == expectedSha256.get()) { "Memory model checksum mismatch; refusing to package it." }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}

val memoryArtifact = (groovy.json.JsonSlurper().parseText(providers.fileContents(rootProject.layout.projectDirectory.file("gradle/model-artifacts.json")).asText.get()) as Map<*, *>)["memory"] as Map<*, *>
val memoryModelSha256 = memoryArtifact["sha256"] as String
val memoryModelBytes = (memoryArtifact["bytes"] as Number).toLong()
val memoryModelName = memoryArtifact["filename"] as String
val provisionedMemoryModel = File(gradle.gradleUserHomeDir, "caches/gptmobile-models/$memoryModelSha256/$memoryModelName")
val prepareMemoryModel = tasks.register<PrepareMemoryModel>("prepareMemoryModel") {
    description = "Package pre-provisioned weights; run python3 scripts/provision_memory_model.py before the first build."
    expectedSha256.set(memoryModelSha256)
    expectedSize.set(memoryModelBytes)
    localModel.set(providers.gradleProperty("memoryModelFile").orNull?.let { file(it) } ?: provisionedMemoryModel)
    outputDirectory.set(layout.buildDirectory.dir("generated/memoryAssets"))
}

extensions.configure<ApplicationAndroidComponentsExtension> {
    onVariants { variant ->
        if (!playFeatureDelivery) variant.sources.assets?.addGeneratedSourceDirectory(prepareMemoryModel, PrepareMemoryModel::outputDirectory)
        variant.androidTest?.sources?.assets?.addStaticSourceDirectory("$projectDir/schemas")
        if (variant.buildType in setOf("debug", "release", "benchmark", "benchmarkOptimized", "nativeSmoke")) {
            // Compress DEX in directly distributed APKs to keep the existing download
            // budgets without dropping a runtime or ABI, including coverage-instrumented
            // debug builds. App-bundle packaging is separate.
            variant.packaging.dex.useLegacyPackaging.set(true)
        }
        if (variant.buildType in setOf("release", "benchmarkOptimized")) {
            // AGP consumes both baseline-prof.txt and startup-prof.txt from this source root.
            // The preceding capture/stage job supplies rules from this exact clean source/runtime.
            requireNotNull(variant.sources.baselineProfiles).addStaticSourceDirectory("$projectDir/src/${variant.name}/generated/baselineProfiles")
            requireNotNull(variant.sources.assets).addStaticSourceDirectory("$projectDir/build/generated/profileDelivery/${variant.name}/assets")
        }
    }
}

listOf("release", "benchmarkOptimized").forEach { variant ->
    val capitalized = variant.replaceFirstChar(Char::uppercase)
    val verifyProfiles = tasks.register<Exec>("verify${capitalized}BaselineProfiles") {
        group = "verification"
        description = "Require captured Baseline/Startup Profiles for the exact source and runtime."
        workingDir(rootDir)
        commandLine("python3", "scripts/baseline_profiles.py", "verify-staged", "--variant", variant, "--runtime", if (geniexRuntime) "geniex" else "legacy")
    }
    tasks.configureEach {
        if (name in setOf("merge${capitalized}ArtProfile", "merge${capitalized}StartupProfile", "compile${capitalized}ArtProfile", "minify${capitalized}WithR8", "package$capitalized", "package${capitalized}Bundle")) {
            dependsOn(verifyProfiles)
        }
    }
}

val verifyIssueReportingConfiguration = tasks.register("verifyIssueReportingConfiguration") {
    group = "verification"
    description = "Require a usable native GitHub or hosted issue-reporting route in distributed APKs."
    val available = reportingAvailable
    val localException = allowUnconfiguredIssueReporting
    val invalidConfigurationMessage = missingReportingRoute
    doLast {
        if (!available && !localException) throw GradleException(invalidConfigurationMessage)
    }
}

val verifyReleaseIssueReportOrigin = tasks.register("verifyReleaseIssueReportOrigin") {
    group = "verification"
    description = "Require an issue-reporting route for production, without a local-development exception."
    val available = reportingAvailable
    val invalidConfigurationMessage = missingReportingRoute
    doLast { if (!available) throw GradleException(invalidConfigurationMessage) }
}

tasks.configureEach {
    if (name in distributedPackagingTasks) dependsOn(verifyIssueReportingConfiguration)
    if (name in productionReleaseTasks) {
        dependsOn(verifyReleaseIssueReportOrigin)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// ObjectBox 5.4.2 retains Project in its preparation task. Keep incremental/build
// caches enabled, but tell Gradle honestly that this task cannot be serialized.
tasks.matching { it.name == "objectboxPrepareBuild" }.configureEach {
    notCompatibleWithConfigurationCache("ObjectBox preparation currently retains Gradle Project")
}

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest")
    reports {
        xml.required.set(true)
        html.required.set(true)
    }

    val fileFilter = setOf(
        "**/R.class",
        "**/R$*.class",
        "**/BuildConfig.*",
        "**/Manifest*.*",
        "**/*Test*.*",
        "android/**/*.*",
        "**/*_Hilt*.class",
        "**/Hilt_*.class",
        "**/*_Factory.class",
        "**/*_MembersInjector.class"
    )

    // AGP 9's built-in Kotlin compiler no longer writes tmp/kotlin-classes/debug.
    // Follow the compiler outputs so a toolchain/output-directory change cannot
    // silently produce a report with execution sessions but no application classes.
    val kotlinClasses = tasks.named<KotlinCompile>("compileDebugKotlin").flatMap { it.destinationDirectory }
    val javaClasses = tasks.named<JavaCompile>("compileDebugJavaWithJavac").flatMap { it.destinationDirectory }
    val mainSources = files(
        "$projectDir/src/main/java",
        "$projectDir/src/main/kotlin"
    )

    sourceDirectories.setFrom(mainSources)
    classDirectories.setFrom(
        listOf(kotlinClasses, javaClasses).map { directory ->
            directory.map { it.asFileTree.matching { exclude(fileFilter) } }
        }
    )
    executionData.setFrom(
        fileTree(buildDir) {
            include(
                "outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec",
                "jacoco/testDebugUnitTest.exec"
            )
        }
    )
}

// Use the same compiler outputs as the build, including Android's built-in Kotlin compiler.
tasks.register<Exec>("writeJvmCallIndex") {
    val kotlinTasks = listOf("compileDebugKotlin", "compileDebugUnitTestKotlin").map { tasks.named<KotlinCompile>(it) }
    val javaTasks = listOf("compileDebugJavaWithJavac", "compileDebugUnitTestJavaWithJavac").map { tasks.named<JavaCompile>(it) }
    dependsOn(kotlinTasks, javaTasks)
    val outputFile = layout.buildDirectory.file("reports/jvm-call-index.json")
    workingDir(rootProject.projectDir)
    doFirst {
        val asm = requireNotNull(gradle.gradleHomeDir).resolve("lib").listFiles().orEmpty().single { it.name.matches(Regex("""asm-[0-9][0-9.]*\.jar""")) }
        val dirs = kotlinTasks.map { it.get().destinationDirectory.get().asFile } + javaTasks.map { it.get().destinationDirectory.get().asFile }
        val repository = rootProject.projectDir.toPath()
        fun relativePaths(files: Set<File>): List<String> = files.mapNotNull { file ->
            val path = file.toPath().toAbsolutePath().normalize()
            if (path.startsWith(repository)) repository.relativize(path).toString().replace('\\', '/') else null
        }.distinct().sorted()
        val generators = tasks.filter { task ->
            task.state.executed &&
                task.state.failure == null &&
                (task.name.startsWith("ksp") || task.name.startsWith("kapt") || task.name.startsWith("generate"))
        }.map { task ->
            mapOf(
                "task" to task.path,
                "task_type" to task.javaClass.name,
                "inputs" to relativePaths(task.inputs.files.files),
                "outputs" to relativePaths(task.outputs.files.files)
            )
        }
        val origins = layout.buildDirectory.file("reports/jvm-generated-origins.json").get().asFile
        origins.parentFile.mkdirs()
        origins.writeText(groovy.json.JsonOutput.toJson(mapOf("schema" to 1, "tasks" to generators)))
        commandLine(listOf("python3", "scripts/build_jvm_call_index.py", "--asm", asm.absolutePath, "--head", System.getenv("JVM_CALL_INDEX_HEAD").orEmpty(), "--generation-manifest", origins.absolutePath, "--output", outputFile.get().asFile.absolutePath, "--classes") + dirs.map { it.absolutePath })
    }
}

dependencies {
    // Embedded recognition only; model downloads and microphone ownership are app-controlled.
    // The existing app supplies AndroidX/OkHttp. Do not select the SDK's older transitive stack.
    implementation(libs.moonshine.voice) { isTransitive = false }
    implementation(project(":local-kokoro-runtime"))
    implementation(libs.commons.compress)
    implementation(libs.androidx.window)
    // Local memory only: no model provider, hosted vector store or remote embedding SDK.
    implementation(libs.langchain4j.memory) {
        exclude(group = "org.apache.opennlp", module = "opennlp-tools")
        exclude(group = "io.smallrye.reactive", module = "mutiny-zero")
    }
    implementation(libs.mediapipe.text)
    implementation(libs.mediapipe.audio)
    // Android
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.health.connect)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.viewmodel)
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.material.views)

    // Location
    implementation(libs.maplibre)

    // SplashScreen
    implementation(libs.splashscreen)

    // DataStore
    implementation(libs.androidx.datastore)

    // Dependency Injection
    implementation(libs.hilt)
    implementation(libs.androidx.lifecycle.runtime.compose.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.androidx.work.runtime.ktx)

    // Ktor
    implementation(libs.ktor.content.negotiation)
    implementation(libs.ktor.core)
    implementation(libs.ktor.client.encoding)
    implementation(libs.jsoup)
    implementation(libs.ktor.client.cio)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.logging)
    implementation(libs.ktor.serialization)
    implementation(libs.mcp.kotlin.sdk.client)

    // OAuth browser flow
    implementation(libs.androidx.browser)
    implementation(libs.openid.appauth)

    // Document text extraction for cloud and on-device models
    implementation(libs.pdfbox)
    implementation(libs.poi)
    implementation(libs.poi.scratchpad)

    // JSON parsing
    implementation(libs.gson)

    // On-device LiteRT-LM serving
    // AndroidX Compose, Activity, Collection and tracing are already supplied by this app.
    // Avoid parallel JetBrains Compose wrappers selecting a second platform dependency graph.
    implementation(libs.haze) { isTransitive = false }
    implementation(libs.litertlm)
    implementation(libs.litert.compiled.core)
    implementation(libs.litert.compiled.gpu)

    // QAIRT host libraries and matching HTP stubs/skeletons for LiteRT-LM NPU dispatch.
    if (geniexRuntime) {
        implementation(libs.geniex.android)
    } else {
        implementation(libs.qnn.runtime)
        implementation(libs.qnn.speech)
    }

    // License page UI
    implementation(libs.auto.license.core)
    implementation(libs.auto.license.ui)

    // Markdown
    implementation(libs.markdown.renderer)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.markdown.renderer.code)

    // Navigation
    implementation(libs.hilt.navigation)
    implementation(libs.androidx.navigation)

    // Room
    implementation(libs.room)
    constraints {
        implementation(libs.secure.jackson.core)
        implementation(libs.secure.jackson.databind)
        implementation(libs.secure.guava)
        add("ksp", libs.secure.guava)
        implementation(libs.secure.protobuf.lite)
        implementation(libs.commons.codec)
        implementation(libs.commons.io)
        implementation(libs.secure.commons.lang)
        implementation(libs.secure.log4j.api)
        implementation(libs.secure.bcprov)
        implementation(libs.secure.bcpkix)
    }
    implementation(libs.sqlcipher)
    ksp(libs.room.compiler)
    implementation(libs.room.ktx)

    // Serialization
    implementation(libs.kotlin.serialization)

    // Test
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.mockito.core)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    androidTestImplementation(libs.room.testing)
    androidTestImplementation(libs.ktor.client.mock)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

aboutLibraries {
    // Remove the "generated" timestamp to allow for reproducible builds
    export {
        excludeFields.add("generated")
    }
}

// Ship the same reviewed hash manifest used by APK CI, without duplicating pinned identities.
val qnnAuditAssets = tasks.register<Copy>("prepareQnnAuditAssets") {
    from(rootProject.file("docs/audits/local-runtime-native-libraries.json"))
    into(layout.buildDirectory.dir("generated/qnnAuditAssets"))
}
extensions.configure<ApplicationExtension> {
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/qnnAuditAssets").get().asFile)
}
tasks.named("preBuild").configure { dependsOn(qnnAuditAssets) }

// Pocket CompiledModel has its own matching compiler and dispatch. Package them as verified
// private assets, preserving LiteRT-LM's separately audited dispatch in the normal JNI directory.
val pocketCompiledQualcomm = configurations.create("pocketCompiledQualcomm") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    add(pocketCompiledQualcomm.name, libs.litert.compiled.qualcomm)
}

@CacheableTask
abstract class PreparePocketCompiledNpu : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val libraries: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val archive = libraries.singleFile
        check(digest(archive.readBytes()) == "bcdb085afef54baea3624fa6effc98c0535a06aad97e969f7e87b25303e8599d") {
            "The Pocket Qualcomm runtime differs from the reviewed Google Maven artifact."
        }
        val hashes = mapOf(
            "libLiteRtCompilerPlugin_Qualcomm.so" to "745fe1a13e173950ad2520980728d138085b3c1cc945c7d729f527fc1e7abfab",
            "libLiteRtDispatch_Qualcomm.so" to "a5cdbc8da207eae2f9822fe6b19c61a8d26a584dbc71bb7a986b82195887a74e"
        )
        val destination = outputDirectory.dir("pocket-compiled-npu-2.4.1").get().asFile
        destination.mkdirs()
        ZipFile(archive).use { zip ->
            hashes.forEach { (name, expected) ->
                val entry = requireNotNull(zip.getEntry("jni/arm64-v8a/$name"))
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                check(digest(bytes) == expected) { "The Pocket Qualcomm library has changed: $name" }
                File(destination, name).writeBytes(bytes)
            }
        }
    }
}

val preparePocketCompiledNpu = tasks.register<PreparePocketCompiledNpu>("preparePocketCompiledNpu") {
    libraries.from(pocketCompiledQualcomm)
    outputDirectory.set(layout.buildDirectory.dir("generated/pocketCompiledAssets"))
}
extensions.configure<ApplicationAndroidComponentsExtension> {
    onVariants { variant ->
        if (!geniexRuntime && !playFeatureDelivery) variant.sources.assets?.addGeneratedSourceDirectory(preparePocketCompiledNpu, PreparePocketCompiledNpu::outputDirectory)
    }
}

// Keep the original assets for GitHub builds. Play copies the optional payloads
// into their feature modules and retains the remaining assets in the base.
if (playFeatureDelivery) {
    val baseAssets = tasks.register<Sync>("preparePlayBaseAssets") {
        from("src/main/assets") {
            exclude("voice/**", "voice-benchmark/**", "memory/**")
        }
        into(layout.buildDirectory.dir("generated/playBaseAssets"))
    }
    tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(baseAssets) }
}

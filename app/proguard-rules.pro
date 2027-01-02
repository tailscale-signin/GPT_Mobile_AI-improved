# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.

# Keep normal R8 optimization enabled. Native and reflective entry points have
# explicit keep rules below and are exercised by the minified device gates.
-dontwarn **
-ignorewarnings

# -------------------------------------------------------------
# Aggressive Code & Logging Stripping for Performance
# -------------------------------------------------------------
# Strip Android Log calls completely in release builds to eliminate string allocation & CPU cycles
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}

# -------------------------------------------------------------
# Reactive Streams & Netty
# -------------------------------------------------------------
-keep class reactor.** { *; }
-keep interface reactor.** { *; }
-keep class io.micrometer.** { *; }
-keep interface io.micrometer.** { *; }
-dontwarn io.micrometer.**
-dontwarn reactor.**

# AppAuth (Hugging Face OAuth redirect / token exchange)
-keep class net.openid.appauth.** { *; }
-keep interface net.openid.appauth.** { *; }
-dontwarn net.openid.appauth.**

# Ignore missing optional logging dependencies used by Netty
-dontwarn org.apache.log4j.**
-dontwarn org.apache.logging.log4j.**

# -------------------------------------------------------------
# Ktor & Coroutines
# -------------------------------------------------------------
-dontwarn io.ktor.**
# Preserve names and bodies for the HTTP client code we ship. Engines and
# serializers discovered through ServiceLoader also need their constructors.
-keep,allowshrinking class io.ktor.** { *; }
-keep,allowshrinking interface io.ktor.** { *; }
-keep class * implements io.ktor.client.HttpClientEngineContainer { *; }
-keep class * implements io.ktor.client.plugins.json.JsonSerializer { *; }
-keep class * implements io.ktor.serialization.kotlinx.KotlinxSerializationExtensionProvider { *; }
# Ktor uses AtomicFU updaters that look these fields up by name.
-keepclassmembers class io.ktor.** {
    volatile <fields>;
}
-keep class kotlinx.coroutines.** { *; }
-keep interface kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**

# -------------------------------------------------------------
# Model Context Protocol (MCP) Kotlin SDK
# -------------------------------------------------------------
-dontwarn io.modelcontextprotocol.**
-keep class io.modelcontextprotocol.** { *; }
-keep interface io.modelcontextprotocol.** { *; }

# -------------------------------------------------------------
# LiteRT-LM runtime & TensorFlow Lite / Edge
# -------------------------------------------------------------
-dontwarn com.google.ai.edge.**
-keep class com.google.ai.edge.** { *; }
-keep interface com.google.ai.edge.** { *; }
-keep class com.google.android.gms.tflite.** { *; }
-keep interface com.google.android.gms.tflite.** { *; }
-dontwarn com.google.android.gms.tflite.**
# MediaPipe's AAR does not include consumer rules. Its native code also calls
# Java callbacks, Packet.create/getNativeHandle/release, exception constructors
# and SerializedMessage fields by name. Keeping native methods alone lets R8
# rename/remove these Java entry points and causes an ART abort on first input.
# Keep the complete SDK boundary, including callback implementations. The
# privacy transform removes remote loggers before R8 sees these classes.
-keep class !com.google.mediapipe.tasks.text.textproofreader.**,!com.google.mediapipe.tasks.text.textsummarizer.**,com.google.mediapipe.** { *; }
-keep interface !com.google.mediapipe.tasks.text.textproofreader.**,!com.google.mediapipe.tasks.text.textsummarizer.**,com.google.mediapipe.** { *; }
# These two SDK APIs require an unused native library. Fail release shrinking
# if new app code makes either API reachable without restoring that library.
-checkdiscard class com.google.mediapipe.tasks.text.textproofreader.TextProofreader
-checkdiscard class com.google.mediapipe.tasks.text.textsummarizer.TextSummarizer
# Flogger discovers the enclosing logger class by inspecting the live stack.
# R8 inlining/class merging breaks that contract during MediaPipe Graph init.
# Keep only the stack-sensitive logging SDK, in both release and nativeSmoke.
-keep class com.google.common.flogger.** { *; }
# MediaPipe's model options use protobuf-lite reflection (including fileContent_).
# Preserve generated message fields in minified APKs, as required by protobuf-lite.
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
# Don't optimize LiteRT-LM native binding JNI classes
-keepclasseswithmembernames,includedescriptorclasses class com.google.ai.edge.** {
    native <methods>;
}

# ObjectBox 5.4.2 creates scored vector-query results through JNI. Its consumer
# rules preserve native methods but omit these Java-only result constructors.
# Keep the classes and members that nativeFindWithScores/nativeFindIdsWithScores
# look up by name, even though Java never directly constructs the wrappers.
-keep class io.objectbox.query.ObjectWithScore { *; }
-keep class io.objectbox.query.IdWithScore { *; }

# Moonshine 0.1.6 has no consumer rules. Its JNI bridge looks up transcript,
# option and timing classes, constructors and fields by name. Native methods
# alone do not retain these Java-only entry points in a minified release.
-keep,includedescriptorclasses class ai.moonshine.voice.JNI { *; }
-keep class ai.moonshine.voice.Transcript { *; }
-keep class ai.moonshine.voice.TranscriptLine { *; }
-keep class ai.moonshine.voice.TranscriberOption { *; }
-keep class ai.moonshine.voice.SpeakerSpan { *; }
-keep class ai.moonshine.voice.WordTiming { *; }

# -------------------------------------------------------------
# Hilt / Dagger & WorkManager
# -------------------------------------------------------------
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.Worker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.hilt.work.HiltWorkerFactory { *; }
-dontwarn androidx.hilt.work.**
-keep class dagger.hilt.** { *; }
-keep interface dagger.hilt.** { *; }
-dontwarn dagger.hilt.**

# -------------------------------------------------------------
# Kotlinx Serialization
# -------------------------------------------------------------
-keepattributes *Annotation*, InnerClasses, EnclosingMethod
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
# Keep the reflected Companion field on live owners and their original names.
# An otherwise unreachable type must not enter the APK just for declaring one.
-keepclasseswithmembers,allowshrinking class * {
    public static *** Companion;
}
-keepclassmembers class * {
    public static *** Companion;
}
-keepclassmembers class * implements kotlinx.serialization.KSerializer {
    public static *** INSTANCE;
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# -------------------------------------------------------------
# Kotlin Metadata & Reflection Safeguards
# -------------------------------------------------------------
-keepattributes Signature, Exceptions
-keepclassmembers class kotlin.Metadata { *; }

# SharedPreferences JSON uses these field names across app upgrades. Gson accesses
# them reflectively, so release shrinking must preserve the fields and constructor.
-keep class dev.chungjungsoo.gptmobile.llama.AdvancedSettings { *; }

# The image reader uses a named JNI entry point in both the full and Lite APKs.
-keep class dev.chungjungsoo.gptmobile.util.OfflinePhotoOcr {
    private static native java.lang.String[] recognize(int[], int, int, byte[], byte[]);
}

# Preserve line numbers and source files for release stack traces
-keepattributes SourceFile,LineNumberTable

# GenieX preview uses pinned JNI bindings with native method/class lookup.
-keep class com.geniex.sdk.** { *; }

# Keep the app-owned coroutine/native session boundary stable in minified builds.
# JNI SDK classes are retained above; do not synthesize fields named after suspend functions.
-keep class dev.chungjungsoo.gptmobile.data.agent.provider.LiteRtLmAdapter { *; }
-keep class dev.chungjungsoo.gptmobile.data.agent.provider.LiteRtLmAdapter$* { *; }

# Keep only the extracted suspend admission phases as separate optimization boundaries.
# The locked entry point must not grow back into one pathological ART method.
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.github.GatewayEngineeringRepository {
    *** prepareSubmissionModel(...);
    *** validateSubmissionPolicy(...);
    *** completeSubmissionAdmission(...);
}

# Keep the integration checklist and publication helpers separate from the repository workflow state machine.
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.github.GitHubVerifiedSession {
    *** renderPublicationStatus(...);
    *** retainAndRenderPublication(...);
    *** renderPublicationCoverage(...);
    *** buildRetainedPublicationReport(...);
    *** runIntegrationChecklist(...);
    *** completeReservedEvidenceRound(...);
    *** selectEvidenceRoute(...);
    *** resumeBeforePublication(...);
}

# Boundaries extracted from minified coroutine methods that exceeded the ART limit.
# Keep these specific member bodies separate while preserving ordinary optimization elsewhere.
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.agent.CombinedDeliverySession {
    *** collectCandidate(...);
    *** assessCandidate(...);
    *** buildCandidateReport(...);
    *** publishFinalCandidate(...);
}
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.agent.GitHubOutputContinuationSession {
    *** prepareContinuationRound(...);
    *** deliverPrivateSavedPage(...);
    *** outputContinuationBudgetFailure(...);
    *** classifyReopenFailure(...);
    *** classifySegmentBoundary(...);
}
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.research.feature.ArticleExaminationCoordinator {
    *** retrieveExaminationArticle(...);
    *** buildExaminationSource(...);
}

# Keep benchmark execution and failure handling in separate coroutine methods after R8.
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkBatchRunner {
    *** executeProfileCase(...);
    *** retainProfileFailure(...);
}

# Keep the writer, review and page acquisition phases out of their callers' coroutine state machines.
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliverySession {
    *** validateAndPublishReport(...);
    *** receipt(...);
    *** publish(...);
}
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.agent.IntelligenceWorkflowSession {
    *** reviewPrimaryAnswer(...);
}
-keepclassmembers,allowobfuscation class dev.chungjungsoo.gptmobile.data.repository.AppAssistedSearch {
    *** dispatchInitialSearch(...);
    *** planPageReads(...);
}

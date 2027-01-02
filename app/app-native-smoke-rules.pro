# The test APK is built after app shrinking. Its runner/tests can call shared
# Kotlin facades and app APIs that production code does not reference directly.
# Keep these extra roots only in nativeSmoke; release uses its original rules.
-keep class kotlin.** { *; }
-keep interface kotlin.** { *; }
-keep class dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemory { *; }
-keep class dev.chungjungsoo.gptmobile.data.memory.SemanticMemoryStatus { *; }
-keep class dev.chungjungsoo.gptmobile.data.rag.VaultFact { *; }
-keep class dev.chungjungsoo.gptmobile.data.rag.KnowledgeFact { *; }
-keep class dev.chungjungsoo.gptmobile.data.rag.KnowledgeEntity { *; }
-keep class dev.chungjungsoo.gptmobile.data.rag.KnowledgeRelation { *; }
# The separate instrumentation APK exercises these actual app adapters and their
# state/cue contracts. These roots apply only to nativeSmoke, never to release.
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechCatalog { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechEngine { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechModel { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechTaskConfiguration { *; }
-keep interface dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechTask { *; }
-keep interface dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechStream { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.AndroidMediaPipeSpeechTask { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeVoicePhraseEngine { *; }
-keep interface dev.chungjungsoo.gptmobile.data.voice.VoicePhraseEngine { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.VoicePcmChunk { *; }
# The packet-publication assertion reads the raw cue across the app/test APK boundary.
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceWordCue { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceStreamFrames { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceStreamCue { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceWordCueProvenance { *; }
# The separate test APK reflects and calls these caption-verification types.
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionWordCoverage { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceCaptionWordCoverageResult { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBackend { *; }
# The minified test APK opens the real streaming output and observes its Android playback clock.
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechModelStore { *; }
-keepclassmembers class dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStore {
    java.lang.Object install(kotlin.coroutines.Continuation);
}
-keep class dev.chungjungsoo.gptmobile.data.voice.SpeechVoiceEvidenceKt {
    public static java.lang.String speechAcceleratorEnvironment(android.content.Context);
}
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechNpuKt {
    public static void prepareMediaPipeSpeechNpu(android.content.Context);
    public static boolean isSm8750SpeechDevice();
}
-keep class dev.chungjungsoo.gptmobile.data.voice.VoicePcmSignalMeasurement { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.VoicePcmSignal { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeVoicePhraseEngineFactory { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.KokoroVoiceOutput { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.KokoroModelPack { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.KokoroVoice { *; }
-keep interface dev.chungjungsoo.gptmobile.data.voice.VoiceReplyPlayback { *; }
-keep interface dev.chungjungsoo.gptmobile.data.voice.VoicePlaybackMeasurementObserver { *; }
-keep interface dev.chungjungsoo.gptmobile.data.voice.LocalVoiceAssetSource { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.LocalVoiceAssetStream { *; }

# The separately compiled runner still calls AndroidX tracing after app R8.
-keep class androidx.tracing.Trace { *; }

# Native memory tests call constructors, copy/default bridges and generated
# ObjectBox APIs that whole-program app optimization can otherwise erase.
-keep class dev.chungjungsoo.gptmobile.data.database.entity.ToolConnection { *; }
-keep class dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext { *; }
-keep class dev.chungjungsoo.gptmobile.data.github.GitHubTaskContextPreparation$Companion { *; }
-keepclassmembers class dev.chungjungsoo.gptmobile.data.github.GitHubTaskContextPreparation {
    public static final dev.chungjungsoo.gptmobile.data.github.GitHubTaskContextPreparation$Companion Companion;
}
-keep class dev.chungjungsoo.gptmobile.data.knowledge.KnowledgeDocument { *; }
-keep class dev.chungjungsoo.gptmobile.data.knowledge.KnowledgeChunk { *; }
-keep class dev.chungjungsoo.gptmobile.data.memory.MyObjectBox { *; }
-keep class io.objectbox.Box { *; }
-keep class io.objectbox.BoxStore { *; }
-keep class io.objectbox.BoxStoreBuilder { *; }

# Speech JNI tests select real routes/voices through these app APIs. Keep the
# enum entries, getters and object instance dispatch used by the separate APK.
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechEngineBenchmarkResultKt { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.VoiceSpeechBenchmarkEngine { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechVoices { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.SpeechLanguage { *; }

# The separately compiled Sopro instrumentation calls these app-side boundaries.
# Test-variant roots only; production release shrinking is unchanged.
-keep class dev.chungjungsoo.gptmobile.data.voice.Sopro** { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStore { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelState { *; }

# The Sopro audition reads the production asset descriptors from the separate
# test APK. Retain only the three getters it calls; production rules are unchanged.
-keepclassmembers class dev.chungjungsoo.gptmobile.data.voice.LocalVoiceAsset {
    java.util.List getUrls();
    java.lang.String getName();
    long getBytes();
}

# The separate test APK reads production agent records after R8.
-keep class dev.chungjungsoo.gptmobile.data.github.GitHubAgentRole { *; }
-keep class dev.chungjungsoo.gptmobile.data.github.GitHubAgentNotebook** { *; }
-keep class dev.chungjungsoo.gptmobile.data.github.AgentRecord { *; }

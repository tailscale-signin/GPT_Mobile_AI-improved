# AndroidJUnitRunner discovers this test by class name and @Test annotations.
# This applies only to the test APK; production code still uses release R8 rules.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemoryInstrumentedTest { *; }
-keep class dev.chungjungsoo.gptmobile.data.localruntime.GgufNativeInstrumentedTest { *; }
-keep class dev.chungjungsoo.gptmobile.data.voice.MediaPipeSpeechNativeSmokeTest { *; }

# Exact Sopro audition entry point in the disposable emulator.
-keep class dev.chungjungsoo.gptmobile.data.voice.SoproAndroidAuditionSmokeTest { *; }
-keep class dev.chungjungsoo.gptmobile.data.github.UltraAgentLiveTest { *; }

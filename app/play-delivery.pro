# JNI resolves the native method using this exact class and method name.
-keep class dev.chungjungsoo.gptmobile.studio.ImageDiffusion { *; }
-keep class dev.melo.gptmobile.documents.DocumentBackend { public <init>(); }
-keepclassmembers class * implements dev.chungjungsoo.gptmobile.util.PlayDocumentBackend { *; }

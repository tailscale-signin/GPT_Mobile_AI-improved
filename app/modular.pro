# Class descriptors are the partition boundary. Prevent cross-split inlining.
-keep,allowshrinking class org.apache.poi.** { *; }
-keep,allowshrinking class com.tom_roush.** { *; }
-keep,allowshrinking class org.maplibre.** { *; }
-keep class dev.chungjungsoo.gptmobile.studio.** { *; }

-keep class dev.chungjungsoo.gptmobile.studio.ImageDiffusion { *; }

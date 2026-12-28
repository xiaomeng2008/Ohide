# Xposed entrypoints & module classes (never shrink or obfuscate hook targets/callbacks)
-keep class dev.probe.normsg.** { *; }
-keep interface dev.probe.normsg.** { *; }
-dontwarn de.robv.android.xposed.**
-keep class de.robv.android.xposed.** { *; }

# DexKit runtime lookup & JNI
-keep class org.luckypray.dexkit.** { *; }
-keepclassmembers class org.luckypray.dexkit.** { native <methods>; }

# Comma liquid glass widgets & AGSL shader classes
-keep class surf.comma.** { *; }

# Preserve annotations & line numbers for readable stack traces
-keepattributes *Annotation*,Signature,SourceFile,LineNumberTable

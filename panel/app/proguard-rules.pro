# Xposed API and entry point
-keep class dev.probe.normsg.ProbeHook { *; }
-keep class * implements de.robv.android.xposed.IXposedHookLoadPackage { *; }
-dontwarn de.robv.android.xposed.**

# DexKit
-keep class org.luckypray.dexkit.** { *; }
-dontwarn org.luckypray.dexkit.**
-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions,*Annotation*
-keep class dev.probe.normsg.PanelController { public *; }

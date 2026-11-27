# WinTerm Compose — ProGuard Release Rules (Pure JNI, Zero JNA)
-dontobfuscate
-dontwarn kotlin.**
-dontwarn kotlinx.**
-dontwarn org.jetbrains.skia.**
-dontwarn org.jetbrains.skiko.**

# 保留所有 JNI native 方法及被 C 层回调的方法签名
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.winterm.core.ghostty.GhosttyTerminalEngine {
    public void onNativeResponse(byte[]);
    public void onNativeTitleChanged(byte[]);
}
-keep class com.winterm.nativebridge.** { *; }

# 保留 Skiko 原生绑定
-keep class org.jetbrains.skia.** { *; }
-keep class org.jetbrains.skiko.** { *; }

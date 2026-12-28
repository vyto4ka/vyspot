# Aggressive R8 full-mode optimizations
-allowaccessmodification
-repackageclasses 'o'

# Strip verbose and debug Android logging in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static boolean isLoggable(java.lang.String, int);
}

# Keep JNI entry points for Rust userspace dataplane and CPU affinity helper
-keep class com.vyto4ka.vyspot.service.DataplaneJni {
    *;
}
-keep class com.vyto4ka.vyspot.NativeHelper {
    *;
}

# Keep Flutter embedding and AndroidX Core reflection entry points under R8 fullMode
-keep class io.flutter.app.** { *; }
-keep class io.flutter.plugin.** { *; }
-keep class io.flutter.util.** { *; }
-keep class io.flutter.view.** { *; }
-keep class io.flutter.embedding.** { *; }
-keep class io.flutter.plugins.** { *; }
-dontwarn io.flutter.embedding.**
-keep class androidx.core.app.CoreComponentFactory { *; }
-keepclassmembers class * extends androidx.core.app.JobIntentService { *; }

# Keep Shizuku API & Binder IPC stubs/proxies
-keep class rikka.shizuku.** { *; }
-keep class moe.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-dontwarn moe.shizuku.**

# Keep libadb-android & Conscrypt/TLS reflection (Class.forName in SslUtils & PairingConnectionCtx)
-keep class io.github.muntashirakon.adb.** { *; }
-dontwarn io.github.muntashirakon.adb.**
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**

# Keep BouncyCastle ASN.1 / JCA providers
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**
